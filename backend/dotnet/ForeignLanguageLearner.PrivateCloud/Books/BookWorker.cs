using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.S3;
using Amazon.S3.Model;
using Amazon.SQS;
using Amazon.SQS.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;
using static ForeignLanguageLearner.PrivateCloud.OperatorFunctions;

namespace ForeignLanguageLearner.PrivateCloud;

internal sealed class BookWorker
{
    private static readonly HashSet<string> TerminalErrors = new(StringComparer.Ordinal)
    {
        "INPUT_TOO_LARGE", "CHECKSUM_MISMATCH", "INVALID_TEXT", "INVALID_AUDIO", "INVALID_ARCHIVE", "INVALID_TIMINGS",
        "ALIGNMENT_FAILED", "TRACK_LIMIT_EXCEEDED", "SOURCE_UNAVAILABLE", "SOURCE_CHANGED", "INVALID_SOURCE",
    };

    private readonly string jobsTable = Required("BOOK_ALIGNMENT_TABLE");
    private readonly string bucket = Required("BOOK_ALIGNMENT_BUCKET");
    private readonly string queue = Required("BOOK_ALIGNMENT_QUEUE");
    private readonly string library = Required("BOOK_LIBRARY_BUCKET");
    private readonly string modelDirectory = Required("MODEL_DIR");

    public async Task<int> Run()
    {
        using var stopped = new CancellationTokenSource();
        using var terminate = PosixSignalRegistration.Create(PosixSignal.SIGTERM, context =>
        {
            context.Cancel = true;
            stopped.Cancel();
        });
        using var interrupt = PosixSignalRegistration.Create(PosixSignal.SIGINT, context =>
        {
            context.Cancel = true;
            stopped.Cancel();
        });
        using var sqs = new AmazonSQSClient(RegionEndpoint.EUNorth1);
        using var http = CloudHttp.CreateClient();
        var catalog = new CatalogWorker(new WolneLekturySource(http), Dynamo, Required("BOOK_CATALOG_TABLE"), S3, bucket, Clock);
        var repository = new BookRepository(Dynamo, jobsTable, Clock);
        var protection = TaskProtection.FromEnvironment(http);
        try
        {
            while (!stopped.IsCancellationRequested)
            {
                if (await Paused(stopped.Token))
                {
                    Console.WriteLine("""{"event":"book_worker_paused"}""");
                    await Task.Delay(TimeSpan.FromSeconds(20), stopped.Token);
                    continue;
                }
                // Protect the task before it can receive work: the controller may set desired count to zero at any moment.
                try { await protection.Enable(stopped.Token); }
                catch (Exception) when (!stopped.IsCancellationRequested)
                {
                    Console.WriteLine("""{"event":"book_worker_protection_unavailable"}""");
                    await Task.Delay(TimeSpan.FromSeconds(20), stopped.Token);
                    continue;
                }
                try
                {
                    var response = await sqs.ReceiveMessageAsync(new ReceiveMessageRequest
                    {
                        QueueUrl = queue, MaxNumberOfMessages = 1, WaitTimeSeconds = 20, VisibilityTimeout = 120,
                    }, stopped.Token);
                    foreach (var message in response.Messages ?? [])
                    {
                        try { await Handle(repository, catalog, sqs, protection, message, stopped.Token); }
                        catch (Exception error) when (!stopped.IsCancellationRequested)
                        {
                            // The type only: messages can carry provider URLs or request details.
                            Console.WriteLine(new System.Text.Json.Nodes.JsonObject
                            {
                                ["event"] = "book_worker_retry", ["error"] = error.GetType().Name,
                                ["code"] = (error as Amazon.Runtime.AmazonServiceException)?.ErrorCode ?? (error as CloudException)?.Code,
                            }.ToJsonString());
                        }
                    }
                }
                finally
                {
                    // Idle or finished: release protection so a scale-in can stop this task. Expiry bounds a failed release.
                    try { await protection.Disable(CancellationToken.None); }
                    catch (Exception) { Console.WriteLine("""{"event":"book_worker_protection_release_failed"}"""); }
                }
            }
        }
        catch (OperationCanceledException) when (stopped.IsCancellationRequested) { }
        return 0;
    }

    private async Task<bool> Paused(CancellationToken cancellation) =>
        (await BookCapacityController.Load(Dynamo, jobsTable, cancellation)).Control.Paused;

    private async Task Handle(BookRepository repository, CatalogWorker catalog, IAmazonSQS sqs, TaskProtection protection, Message message,
        CancellationToken stopped)
    {
        using var decoded = JsonDocument.Parse(message.Body);
        var pointer = decoded.RootElement;
        if (pointer.Text("owner") != BookRepository.Owner || pointer.Text("bucket") != bucket ||
            pointer.Text("job_id") is not { } id || !BookRepository.IsHash(id))
            throw new InvalidDataException("Invalid queue pointer");
        var row = await repository.Get(id, stopped);
        if (BookRepository.IsTerminal(row.Text("status")))
        {
            await Acknowledge();
            return;
        }
        var kind = row["kind"]?.ToString() ?? "upload";
        if (pointer.Text("key") != BookRepository.InputKey(row) || pointer.Text("version_id") != row["input_version"]?.ToString() ||
            (pointer.Text("kind") ?? "upload") != kind)
            throw new InvalidDataException("Invalid queue input identity");

        if (await Paused(stopped))
        {
            // Maintenance pause: the job stays durable and active; recovery dispatches it again after admission resumes.
            await Acknowledge();
            return;
        }
        var claim = await repository.Claim(row, stopped);
        await Acknowledge();
        if (claim is null) return;
        using var working = CancellationTokenSource.CreateLinkedTokenSource(stopped);
        var cancellation = working.Token;
        var heartbeat = MaintainLease(repository, protection, claim, working);
        var current = claim;
        var scratch = Directory.CreateTempSubdirectory("book-alignment-");
        try
        {
            if (kind == "catalog_refresh")
            {
                var count = await catalog.Refresh(jobsTable, claim, Progress, cancellation);
                await repository.Change(current, "succeeded", 100, new JsonObject { ["catalog_count"] = count, ["lease_until"] = 0 }, cancellation);
                return;
            }
            var source = kind == "catalog_import" ? await catalog.StageBook(claim["source_book"]!.AsObject(), scratch.FullName, Progress, cancellation)
                : await DownloadInput(claim, scratch.FullName, cancellation);
            var (file, review) = await new BookMedia(modelDirectory).Align(source, scratch.FullName, current, kind, Progress, cancellation);
            await Progress("publishing", 95);
            var artifact = await Publish(current, kind, file, cancellation);
            await repository.Change(current, review ? "succeeded_with_review" : "succeeded", 100, new JsonObject
            {
                ["result"] = artifact, ["requires_review"] = review, ["lease_until"] = 0,
            }, cancellation);
        }
        catch (CloudException error) when (TerminalErrors.Contains(error.Code) && !cancellation.IsCancellationRequested)
        {
            await repository.Change(current, "failed", (int)current.Number("progress"),
                new JsonObject { ["error_code"] = error.Code, ["lease_until"] = 0 }, cancellation);
            if (kind == "catalog_import" && error.Code is "SOURCE_UNAVAILABLE" or "SOURCE_CHANGED")
                await RefreshStaleCatalog(repository, error.Code, cancellation);
        }
        catch (Exception) when (!cancellation.IsCancellationRequested)
        {
            if (current.Number("attempts") >= 3)
                await repository.Change(current, "failed", (int)current.Number("progress"),
                    new JsonObject { ["error_code"] = "INFRASTRUCTURE_FAILURE", ["lease_until"] = 0 }, cancellation);
            throw;
        }
        finally
        {
            await working.CancelAsync();
            try { await heartbeat; }
            catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { }
            finally { scratch.Delete(recursive: true); }
        }

        Task Acknowledge() => sqs.DeleteMessageAsync(queue, message.ReceiptHandle, stopped);
        async Task Progress(string status, int percentage)
        {
            if (current.Text("status") != status || current.Number("progress") != percentage)
                current = await repository.Change(current, status, percentage, new JsonObject { ["lease_until"] = repository.Now + 180 }, cancellation);
        }
    }

    private static async Task RefreshStaleCatalog(BookRepository repository, string reason, CancellationToken cancellation)
    {
        // Best effort: the import has already failed durably; a missed refresh only waits for the weekly schedule.
        try
        {
            if (await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.FromHours(6), cancellation))
                Console.WriteLine(new System.Text.Json.Nodes.JsonObject { ["event"] = "catalog_refresh_requested", ["reason"] = reason }.ToJsonString());
        }
        catch (Exception error) when (!cancellation.IsCancellationRequested)
        {
            Console.WriteLine(new System.Text.Json.Nodes.JsonObject { ["event"] = "catalog_refresh_request_failed", ["error"] = error.GetType().Name }.ToJsonString());
        }
    }

    private static async Task MaintainLease(BookRepository repository, TaskProtection protection, JsonObject claim, CancellationTokenSource working)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(20));
        var protectedAt = DateTimeOffset.UtcNow;
        try
        {
            while (await timer.WaitForNextTickAsync(working.Token))
            {
                await repository.Heartbeat(claim, working.Token);
                if (DateTimeOffset.UtcNow - protectedAt < TaskProtection.Renewal) continue;
                // Renew only while the lease is still ours: the heartbeat above throws once the lease is fenced off.
                await protection.Enable(working.Token);
                protectedAt = DateTimeOffset.UtcNow;
            }
        }
        catch (Exception) when (!working.IsCancellationRequested)
        {
            await working.CancelAsync();
            throw;
        }
    }

    private async Task<string> DownloadInput(JsonObject row, string root, CancellationToken cancellation)
    {
        var key = BookRepository.InputKey(row);
        var version = row.Text("input_version");
        var stored = await S3.GetObjectMetadataAsync(new GetObjectMetadataRequest { BucketName = bucket, Key = key, VersionId = version }, cancellation);
        var expected = row.Number("size_bytes");
        if (stored.ContentLength is <= 0 or > BookRepository.ArchiveLimit || stored.ContentLength != expected)
            throw new CloudException("INPUT_TOO_LARGE", 413);
        using var incoming = await S3.GetObjectAsync(new GetObjectRequest { BucketName = bucket, Key = key, VersionId = version }, cancellation);
        var output = Path.Combine(root, "input.zip");
        var (bytes, hash) = await WolneLekturySource.Copy(incoming.ResponseStream, output, BookRepository.ArchiveLimit, null, cancellation);
        if (bytes != expected || hash != row.Text("sha256")) throw new CloudException("CHECKSUM_MISMATCH", 409);
        return output;
    }

    private async Task<JsonObject> Publish(JsonObject row, string kind, string file, CancellationToken cancellation)
    {
        var id = row.Text("job_id");
        var lease = row.Text("lease_token");
        var fromCatalog = kind == "catalog_import";
        var key = fromCatalog ? $"library/catalog-results/{id}/{lease}/book.book.zip" : $"books/{BookRepository.Owner}/{id}/{lease}/book.book.zip";
        await using var stream = File.OpenRead(file);
        var hash = await SHA256.HashDataAsync(stream, cancellation);
        stream.Position = 0;
        var bytes = stream.Length;
        var result = await S3.PutObjectAsync(new PutObjectRequest
        {
            BucketName = fromCatalog ? library : bucket, Key = key, ContentType = "application/zip",
            ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256, InputStream = stream,
        }, cancellation);
        if (string.IsNullOrEmpty(result.VersionId) || result.VersionId == "null") throw new IOException("Book archive needs a version-pinned S3 object");
        return new JsonObject { ["key"] = key, ["version_id"] = result.VersionId, ["bytes"] = bytes, ["sha256"] = Convert.ToHexStringLower(hash) };
    }
}
