using System.Net;
using System.Text.Json;
using Amazon;
using Amazon.Lambda.Core;
using Amazon.S3;
using Amazon.S3.Model;
using Amazon.SQS;
using Amazon.SQS.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.PrivateCloud.OperatorFunctions;

namespace ForeignLanguageLearner.PrivateCloud;

internal static class BookFunctions
{
    private static readonly IAmazonSQS Queue = new AmazonSQSClient(RegionEndpoint.EUNorth1);

    public static async Task<GatewayResponse> BookApi(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var cancellation = deadline.Token;
        var request = new CloudRequest(source);
        try
        {
            // Anonymous: a guest sees what the catalog has before signing in.
            if (CatalogApi.IsPublic(request.Route))
            {
                RequireAlignment();
                return Respond(200, await Catalog(Repository(), context).HandlePublic(request, cancellation));
            }
            // Any signed-in user may add books of the catalog within the limits of their plan; aligning own files needs Premium.
            var account = await AuthenticateAccount(request, cancellation);
            // Served here because only this Lambda reaches the person's files; it works while alignment is switched off.
            var allowances = Allowances();
            var files = new BookFiles(S3, Required("BOOK_ALIGNMENT_BUCKET"));
            if (request.Route == "DELETE /v1/me")
            {
                await new AccountDeletion(Repository(), allowances, new FeedbackRepository(Dynamo, Required("FEEDBACK_TABLE")), files)
                    .Delete(account, () => Identity().DeleteUser(request, cancellation), cancellation);
                return Respond(200, new AccountDeleted());
            }
            var access = new CatalogBookAccess(account, allowances, PopularBooks(), context.Logger.LogLine);
            RequireAlignment();
            var repository = Repository();
            var route = request.Route ?? "";
            if (route.StartsWith("GET /v1/catalog/", StringComparison.Ordinal) || route.StartsWith("POST /v1/catalog/", StringComparison.Ordinal))
                return Respond(200, await Catalog(repository, context).Handle(request, access, cancellation));

            var bucket = Required("BOOK_ALIGNMENT_BUCKET");
            var personal = new PersonalAlignments(repository, allowances, account, AlignmentLimits(), files, Clock);
            var queue = new BookQueue(repository, WorkerLimit());
            if (route == "GET /v1/book-alignments")
            {
                var page = await personal.Page(request.Query("cursor"), cancellation);
                return Respond(200, new BookJobPage(await queue.Views(page.Jobs, cancellation), page.Cursor));
            }
            if (route == "POST /v1/book-alignments")
                return Respond(200, BookJobView.From(await personal.Create(request.Header("Idempotency-Key"), request.Body(16384), cancellation)));
            if (route == "GET /v1/book-alignments/usage") return Respond(200, await personal.View(cancellation));
            var id = request.Path("id") ?? "";
            if (!BookRepository.IsHash(id)) throw new CloudException("NOT_FOUND", 404);
            // Deleting is repeatable, so it does not need the job to be there still.
            if (route == "DELETE /v1/book-alignments/{id}")
            {
                await personal.Delete(id, cancellation);
                return Respond(200, new BookJobDeleted());
            }
            var row = await personal.Find(id, cancellation);
            if (row is null)
            {
                // Catalog imports are shared jobs outside the person's partition; accounts may only read them.
                if (!route.StartsWith("GET ", StringComparison.Ordinal)) throw new CloudException("NOT_FOUND", 404);
                row = await repository.Get(id, cancellation);
                await AuthorizeJob(access, row, download: route == "GET /v1/book-alignments/{id}/result", cancellation);
            }
            return route switch
            {
                "GET /v1/book-alignments/{id}" => Respond(200, await queue.View(row, cancellation)),
                "POST /v1/book-alignments/{id}/upload" => Respond(200, await Upload(S3, bucket, row, Clock)),
                "POST /v1/book-alignments/{id}/complete" => Respond(200, BookJobView.From(await Complete(repository, bucket, row, cancellation))),
                "POST /v1/book-alignments/{id}/start" => Respond(200, await queue.View(await personal.Start(await Complete(repository, bucket, row, cancellation), cancellation), cancellation)),
                // The operator's downloads are not counted; everyone else has a daily budget of bytes.
                "GET /v1/book-alignments/{id}/result" => Respond(200, await Result(bucket, row,
                    bytes => account.IsOperator ? Task.CompletedTask : allowances.CountDownload(account.TrialKey, bytes, cancellation), cancellation)),
                _ => throw new CloudException("NOT_FOUND", 404),
            };
        }
        catch (CloudException error) { return Error(error.Code, error.Status); }
        catch (Exception error)
        {
            context.Logger.LogLine(PrivateCloudJson.Serialize(ApiErrorLog.Of("book_alignment_api_error", request.Route, error)));
            return Error("INFRASTRUCTURE_FAILURE", 500);
        }
    }

    private static CatalogApi Catalog(BookRepository repository, ILambdaContext context) =>
        new(Dynamo, Required("BOOK_CATALOG_TABLE"), repository, S3, Required("BOOK_LIBRARY_BUCKET"), new CatalogSettings(CatalogPlan(), PopularBooks()),
            WorkerLimit(), context.Logger.LogLine);

    /// <summary>The ids of the popular catalog books in their order (<c>popularBooks</c> in the CDK context).</summary>
    private static string[] PopularBooks() => (Environment.GetEnvironmentVariable("POPULAR_BOOKS") ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries);

    private static void RequireAlignment()
    {
        if ((Environment.GetEnvironmentVariable("OPERATOR_ALIGNMENT") ?? "true") != "true")
            throw new CloudException("ALIGNMENT_DISABLED", 503);
    }

    /// <summary>The limits on aligning own files (<c>premiumAlignmentHours</c>, <c>alignmentDailyLimit</c> and
    /// <c>premiumStorageGigabytes</c> in the CDK context).</summary>
    internal static AlignmentLimits AlignmentLimits() => new(Limit("PREMIUM_ALIGNMENT_HOURS", 20), Limit("ALIGNMENT_DAILY_LIMIT", 10),
        Limit("PREMIUM_STORAGE_GIGABYTES", 10) * 1_000_000_000L);

    /// <summary>Most book worker tasks at once (<c>bookWorkerLimit</c> in the CDK context): the controller's cap and the queue estimate's slots.</summary>
    internal static int WorkerLimit() => Limit("BOOK_WORKER_LIMIT", 1);

    /// <summary>Of the shared jobs an account may read only catalog imports, and download only the books it has added.</summary>
    internal static async Task AuthorizeJob(CatalogBookAccess access, BookJob row, bool download, CancellationToken cancellation)
    {
        if (access.IsOperator) return;
        if (row.Kind != BookJobKind.CatalogImport || row.CatalogId is not { } book) throw new CloudException("NOT_FOUND", 404);
        if (download) await access.RequireDownload(book, cancellation);
    }

    internal static async Task<BookUploadResponse> Upload(IAmazonS3 s3, string bucket, BookJob row, TimeProvider clock)
    {
        if (row.Status != BookJobStatus.AwaitingUpload) throw new CloudException("INVALID_STATE", 409);
        var headers = new BookUploadHeaders { ChecksumSha256 = Checksum(row) };
        var sign = new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = BookRepository.InputKey(row), Verb = HttpVerb.PUT,
            Expires = clock.GetUtcNow().UtcDateTime.AddMinutes(15), ContentType = headers.ContentType,
        };
        sign.Headers.ContentLength = SizeBytes(row);
        sign.Headers["x-amz-checksum-sha256"] = headers.ChecksumSha256;
        sign.Headers["x-amz-sdk-checksum-algorithm"] = headers.ChecksumAlgorithm;
        sign.Headers["x-amz-server-side-encryption"] = headers.ServerSideEncryption;
        return new BookUploadResponse(await s3.GetPreSignedURLAsync(sign), headers);
    }

    private static async Task<BookJob> Complete(BookRepository repository, string bucket, BookJob row, CancellationToken cancellation)
    {
        if (row.Status == BookJobStatus.AwaitingUpload)
        {
            GetObjectMetadataResponse head;
            try
            {
                head = await S3.GetObjectMetadataAsync(new GetObjectMetadataRequest
                {
                    BucketName = bucket, Key = BookRepository.InputKey(row), ChecksumMode = ChecksumMode.ENABLED,
                }, cancellation);
            }
            catch (AmazonS3Exception error) when (error.StatusCode == HttpStatusCode.NotFound) { throw new CloudException("UPLOAD_NOT_FOUND", 409); }
            if (head.ContentLength is <= 0 or > BookRepository.ArchiveLimit) throw new CloudException("INPUT_TOO_LARGE", 413);
            if (head.ContentLength != SizeBytes(row) || head.ChecksumSHA256 != Checksum(row))
                throw new CloudException("CHECKSUM_MISMATCH", 409);
            if (string.IsNullOrEmpty(head.VersionId) || head.VersionId == "null") throw new CloudException("INFRASTRUCTURE_FAILURE", 503);
            row = await repository.MarkUploaded(row, head.VersionId, cancellation);
        }
        return row;
    }

    /// <summary>Signs the address of a finished book for 15 minutes. A result has no age limit: it is <c>RESULT_EXPIRED</c> only when
    /// its file is gone. <paramref name="admit"/> gets the archive's size once the archive is known to exist, and refuses the download
    /// by throwing.</summary>
    private static async Task<BookResultResponse> Result(string bucket, BookJob row, Func<long, Task> admit, CancellationToken cancellation)
    {
        if (!row.Status.IsSuccess()) throw new CloudException("RESULT_NOT_READY", 409);
        var artifact = row.Result ?? throw new InvalidDataException("Missing DynamoDB record field result");
        var catalogImport = row.Kind == BookJobKind.CatalogImport;
        var resultBucket = catalogImport ? Required("BOOK_LIBRARY_BUCKET") : bucket;
        var key = artifact.Key ?? throw new InvalidDataException("Missing DynamoDB record field key");
        var version = artifact.VersionId ?? throw new InvalidDataException("Missing DynamoDB record field version_id");
        GetObjectMetadataResponse stored;
        try { stored = await S3.GetObjectMetadataAsync(new GetObjectMetadataRequest { BucketName = resultBucket, Key = key, VersionId = version }, cancellation); }
        catch (AmazonS3Exception error) when (error.StatusCode == HttpStatusCode.NotFound) { throw new CloudException("RESULT_EXPIRED", 410); }
        await admit(stored.ContentLength);
        var address = await DownloadAddress.Sign(S3, resultBucket, key, version, Clock);
        return new BookResultResponse
        {
            Key = key, VersionId = version, Bytes = artifact.Bytes, Sha256 = artifact.Sha256, Url = address.Url, Headers = address.Headers,
        };
    }

    public static async Task<BatchResponse> BookDispatch(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var cancellation = deadline.Token;
        var input = BookDispatchEvent.Read(source);
        if (input.Action == "catalog_refresh")
        {
            // Weekly schedule: keeps provider media URLs and new books current without an operator request.
            var job = await CatalogApi.AdmitRefresh(Repository(), cancellation);
            context.Logger.LogLine(BookJson.Serialize(new CatalogRefreshScheduledLog(job.Status)));
            return new BatchResponse();
        }
        var repository = Repository();
        var queue = Required("BOOK_ALIGNMENT_QUEUE");
        var bucket = Required("BOOK_ALIGNMENT_BUCKET");
        if (input.Source == "aws.events")
        {
            await foreach (var ready in repository.Ready(cancellation))
                await Dispatch(repository, Queue, queue, bucket, ready.Owner, ready.JobId, cancellation);
            return new BatchResponse();
        }
        var failures = new List<BatchItemFailure>();
        foreach (var record in input.Records ?? [])
        {
            var data = record?.Change;
            var item = data?.NewImage;
            if (item?.Status?.S != "queued" || data?.OldImage?.Status?.S == "queued") continue;
            try { await Dispatch(repository, Queue, queue, bucket, item.Owner?.S, item.JobId?.S, cancellation); }
            catch (Exception error) when (error is not OperationCanceledException) { failures.Add(new BatchItemFailure(data?.SequenceNumber)); }
        }
        return new BatchResponse { Failures = failures };
    }

    private static readonly Amazon.ECS.IAmazonECS Containers = new Amazon.ECS.AmazonECSClient(RegionEndpoint.EUNorth1);
    private static readonly Amazon.CloudWatch.IAmazonCloudWatch Metrics = new Amazon.CloudWatch.AmazonCloudWatchClient(RegionEndpoint.EUNorth1);

    /// <summary>
    /// Scale-to-zero controller. Runs with reserved concurrency 1, so decisions are serialized; it is invoked by queued-job stream
    /// records (wake) and by the once-per-minute recovery schedule (fallback wake, idle scale-in and stale-pointer sweep).
    /// </summary>
    public static async Task<BatchResponse> BookScale(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var report = await new BookCapacityController(Dynamo, Containers, Metrics, Queue, Required("BOOK_ALIGNMENT_TABLE"),
            Required("BOOK_ALIGNMENT_QUEUE"), Required("BOOK_WORKER_CLUSTER"), Required("BOOK_WORKER_SERVICE"), WorkerLimit(), Clock).Reconcile(deadline.Token);
        context.Logger.LogLine(BookJson.Serialize(report));
        return new BatchResponse { Failures = [] };
    }

    /// <summary>
    /// Sends one queue pointer to a job owed one. The stream outbox and the recovery replay both land here; the conditional dispatch
    /// reservation lets exactly one of them send, and keeps recovery from re-sending a pointer that is still waiting in the queue.
    /// A failed send gives the reservation back, so a stream retry or the next replay sends again. Returns whether it sent.
    /// </summary>
    internal static async Task<bool> Dispatch(BookRepository repository, IAmazonSQS sqs, string queue, string bucket, string? owner,
        string? jobId, CancellationToken cancellation)
    {
        if (owner is null) throw new InvalidDataException("Missing DynamoDB record field owner");
        if (jobId is null) throw new InvalidDataException("Missing DynamoDB record field job_id");
        var job = await repository.ReserveDispatch(owner, jobId, cancellation);
        if (job is null) return false;
        try
        {
            await sqs.SendMessageAsync(new SendMessageRequest
            {
                QueueUrl = queue,
                MessageBody = BookJson.Serialize(new BookQueueMessage
                {
                    Owner = job.Owner, JobId = job.JobId, Bucket = bucket, Key = BookRepository.InputKey(job), VersionId = job.InputVersion,
                    Kind = BookJson.Name(job.EffectiveKind),
                }),
            }, cancellation);
            return true;
        }
        catch (Exception)
        {
            // Best effort: a release that fails too leaves recovery to send after the reservation window.
            try { await repository.ReleaseDispatch(job, CancellationToken.None); }
            catch (Exception) { }
            throw;
        }
    }

    private static string Checksum(BookJob row) =>
        Convert.ToBase64String(Convert.FromHexString(row.Sha256 ?? throw new InvalidDataException("Missing DynamoDB record field sha256")));

    private static long SizeBytes(BookJob row) => row.SizeBytes ?? throw new InvalidDataException("Missing DynamoDB record field size_bytes");

    private static BookRepository Repository() => new(Dynamo, Required("BOOK_ALIGNMENT_TABLE"), Clock);
    private static CancellationTokenSource Deadline(ILambdaContext context) => new(context.RemainingTime > TimeSpan.FromMilliseconds(300)
        ? context.RemainingTime - TimeSpan.FromMilliseconds(300) : TimeSpan.Zero);
}
