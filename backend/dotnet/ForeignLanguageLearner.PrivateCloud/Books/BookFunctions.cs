using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.Lambda.Core;
using Amazon.S3;
using Amazon.S3.Model;
using Amazon.SQS;
using Amazon.SQS.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;
using static ForeignLanguageLearner.PrivateCloud.OperatorFunctions;

namespace ForeignLanguageLearner.PrivateCloud;

internal static class BookFunctions
{
    private static readonly IAmazonSQS Queue = new AmazonSQSClient(RegionEndpoint.EUNorth1);

    public static async Task<JsonObject> BookApi(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var cancellation = deadline.Token;
        var request = new CloudRequest(source);
        try
        {
            await Authenticate(request, new OperatorRepository(Dynamo, Required("OPERATOR_TABLE")), cancellation);
            if ((Environment.GetEnvironmentVariable("OPERATOR_ALIGNMENT") ?? "true") != "true")
                throw new CloudException("ALIGNMENT_DISABLED", 503);
            var repository = Repository();
            var route = request.Route ?? "";
            if (route.StartsWith("GET /v1/catalog/", StringComparison.Ordinal) || route.StartsWith("POST /v1/catalog/", StringComparison.Ordinal))
                return Respond(200, await new CatalogApi(Dynamo, Required("BOOK_CATALOG_TABLE"), repository, S3, Required("BOOK_LIBRARY_BUCKET"))
                    .Handle(request, cancellation));

            var bucket = Required("BOOK_ALIGNMENT_BUCKET");
            if (route == "GET /v1/book-alignments") return Respond(200, await repository.Page(request.Query("cursor"), cancellation));
            if (route == "POST /v1/book-alignments")
                return Respond(200, BookRepository.Public(await repository.Create(request.Header("Idempotency-Key"), request.Body(16384), cancellation)));
            var id = request.Path("id") ?? "";
            if (!BookRepository.IsHash(id)) throw new CloudException("NOT_FOUND", 404);
            var row = await repository.Get(id, cancellation);
            return Respond(200, route switch
            {
                "GET /v1/book-alignments/{id}" => BookRepository.Public(row),
                "POST /v1/book-alignments/{id}/upload" => await Upload(S3, bucket, row, Clock),
                "POST /v1/book-alignments/{id}/complete" => await Complete(repository, bucket, row, start: false, cancellation),
                "POST /v1/book-alignments/{id}/start" => await Complete(repository, bucket, row, start: true, cancellation),
                "GET /v1/book-alignments/{id}/result" => await Result(bucket, row, cancellation),
                _ => throw new CloudException("NOT_FOUND", 404),
            });
        }
        catch (CloudException error) { return Error(error.Code, error.Status); }
        catch (Exception)
        {
            context.Logger.LogLine("""{"event":"book_alignment_api_error"}""");
            return Error("INFRASTRUCTURE_FAILURE", 500);
        }
    }

    internal static async Task<JsonObject> Upload(IAmazonS3 s3, string bucket, JsonObject row, TimeProvider clock)
    {
        if (row.Text("status") != "awaiting_upload") throw new CloudException("INVALID_STATE", 409);
        var headers = new JsonObject
        {
            ["content-type"] = "application/zip", ["x-amz-checksum-sha256"] = Checksum(row),
            ["x-amz-sdk-checksum-algorithm"] = "SHA256", ["x-amz-server-side-encryption"] = "AES256",
        };
        var sign = new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = BookRepository.InputKey(row), Verb = HttpVerb.PUT,
            Expires = clock.GetUtcNow().UtcDateTime.AddMinutes(15), ContentType = "application/zip",
        };
        sign.Headers.ContentLength = row.Number("size_bytes");
        foreach (var (key, value) in headers)
            if (key != "content-type") sign.Headers[key] = value!.GetValue<string>();
        return new JsonObject { ["url"] = await s3.GetPreSignedURLAsync(sign), ["headers"] = headers };
    }

    private static async Task<JsonObject> Complete(BookRepository repository, string bucket, JsonObject row, bool start, CancellationToken cancellation)
    {
        if (row.Text("status") == "awaiting_upload")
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
            if (head.ContentLength != row.Number("size_bytes") || head.ChecksumSHA256 != Checksum(row))
                throw new CloudException("CHECKSUM_MISMATCH", 409);
            if (string.IsNullOrEmpty(head.VersionId) || head.VersionId == "null") throw new CloudException("INFRASTRUCTURE_FAILURE", 503);
            row = await repository.Change(row, "uploaded", 0, new JsonObject { ["input_version"] = head.VersionId }, cancellation);
        }
        if (start && row.Text("status") == "uploaded")
            row = await repository.Change(row, "queued", 5, null, cancellation);
        return BookRepository.Public(row);
    }

    private static async Task<JsonObject> Result(string bucket, JsonObject row, CancellationToken cancellation)
    {
        if (row.Text("status") is not ("succeeded" or "succeeded_with_review")) throw new CloudException("RESULT_NOT_READY", 409);
        var artifact = (JsonObject)row["result"]!.DeepClone();
        var catalogImport = row["kind"]?.ToString() == "catalog_import";
        var now = Clock.GetUtcNow();
        var remaining = catalogImport ? 900 : row.Number("updated_at") + 30 * 86400 - now.ToUnixTimeSeconds();
        if (remaining <= 0) throw new CloudException("RESULT_EXPIRED", 410);
        var resultBucket = catalogImport ? Required("BOOK_LIBRARY_BUCKET") : bucket;
        var key = artifact.Text("key");
        var version = artifact.Text("version_id");
        try { await S3.GetObjectMetadataAsync(new GetObjectMetadataRequest { BucketName = resultBucket, Key = key, VersionId = version }, cancellation); }
        catch (AmazonS3Exception error) when (error.StatusCode == HttpStatusCode.NotFound) { throw new CloudException("RESULT_EXPIRED", 410); }
        artifact["url"] = await S3.GetPreSignedURLAsync(new GetPreSignedUrlRequest
        {
            BucketName = resultBucket, Key = key, VersionId = version, Expires = now.UtcDateTime.AddSeconds(Math.Min(remaining, 900)),
        });
        return artifact;
    }

    public static async Task<JsonObject> BookDispatch(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var cancellation = deadline.Token;
        if (source.Text("action") == "catalog_refresh")
        {
            // Weekly schedule: keeps provider media URLs and new books current without an operator request.
            var job = await CatalogApi.AdmitRefresh(Repository(), cancellation);
            context.Logger.LogLine(new JsonObject { ["event"] = "catalog_refresh_scheduled", ["status"] = job.Copy("status") }.ToJsonString());
            return new JsonObject();
        }
        if (source.Text("source") == "aws.events")
        {
            await foreach (var ready in Repository().Ready(cancellation)) await Send(ready, cancellation);
            return new JsonObject();
        }
        var failures = new JsonArray();
        foreach (var record in source.Array("Records"))
        {
            var data = record.Child("dynamodb");
            var item = data.Child("NewImage");
            if (item.Child("status").Text("S") != "queued" || data.Child("OldImage").Child("status").Text("S") == "queued") continue;
            try
            {
                var row = new JsonObject();
                foreach (var name in new[] { "owner", "job_id", "input_version", "kind" }) row[name] = item.Child(name).Text("S");
                await Send(row, cancellation);
            }
            catch (Exception error) when (error is not OperationCanceledException)
            {
                failures.Add(new JsonObject { ["itemIdentifier"] = data.Text("SequenceNumber") });
            }
        }
        return new JsonObject { ["batchItemFailures"] = failures };
    }

    private static readonly Amazon.ECS.IAmazonECS Containers = new Amazon.ECS.AmazonECSClient(RegionEndpoint.EUNorth1);
    private static readonly Amazon.CloudWatch.IAmazonCloudWatch Metrics = new Amazon.CloudWatch.AmazonCloudWatchClient(RegionEndpoint.EUNorth1);

    /// <summary>
    /// Scale-to-zero controller. Runs with reserved concurrency 1, so decisions are serialized; it is invoked by queued-job stream
    /// records (wake) and by the once-per-minute recovery schedule (fallback wake and idle scale-in).
    /// </summary>
    public static async Task<JsonObject> BookScale(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var report = await new BookCapacityController(Dynamo, Containers, Metrics, Required("BOOK_ALIGNMENT_TABLE"), Required("BOOK_WORKER_CLUSTER"),
            Required("BOOK_WORKER_SERVICE"), Clock).Reconcile(deadline.Token);
        context.Logger.LogLine(report.ToJsonString());
        return new JsonObject { ["batchItemFailures"] = new JsonArray() };
    }

    private static Task Send(JsonObject row, CancellationToken cancellation) => Queue.SendMessageAsync(new SendMessageRequest
    {
        QueueUrl = Required("BOOK_ALIGNMENT_QUEUE"),
        MessageBody = new JsonObject
        {
            ["owner"] = row.Text("owner"), ["job_id"] = row.Text("job_id"), ["bucket"] = Required("BOOK_ALIGNMENT_BUCKET"),
            ["key"] = BookRepository.InputKey(row), ["version_id"] = row.Copy("input_version"), ["kind"] = row.Copy("kind") ?? JsonValue.Create("upload"),
        }.ToJsonString(),
    }, cancellation);

    private static string Checksum(JsonObject row) => Convert.ToBase64String(Convert.FromHexString(row.Text("sha256")));
    private static BookRepository Repository() => new(Dynamo, Required("BOOK_ALIGNMENT_TABLE"), Clock);
    private static CancellationTokenSource Deadline(ILambdaContext context) => new(context.RemainingTime > TimeSpan.FromMilliseconds(300)
        ? context.RemainingTime - TimeSpan.FromMilliseconds(300) : TimeSpan.Zero);
}
