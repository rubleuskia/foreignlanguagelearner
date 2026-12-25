using System.Runtime.InteropServices;
using System.Security.Cryptography;
using Amazon;
using Amazon.S3;
using Amazon.S3.Model;
using Amazon.SQS;
using Amazon.SQS.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Books.BookAws;

namespace ForeignLanguageLearner.Books;

internal sealed class BookWorker
{
    private static readonly HashSet<string> TerminalErrors = new(StringComparer.Ordinal)
    {
        "INPUT_TOO_LARGE", "CHECKSUM_MISMATCH", "INVALID_TEXT", "INVALID_AUDIO", "INVALID_ARCHIVE", "INVALID_TIMINGS",
        "ALIGNMENT_FAILED", "TRACK_LIMIT_EXCEEDED", "SOURCE_UNAVAILABLE", "SOURCE_CHANGED", "INVALID_SOURCE", "ALIGNMENT_HOURS_LIMIT",
    };

    /// <summary>The learner's files are a prepared catalog book; ends the job without an attempt at alignment.</summary>
    private sealed class RecognizedBookException(string book) : Exception(book)
    {
        public string Book { get; } = book;
    }

    private readonly string jobsTable = Required("BOOK_ALIGNMENT_TABLE");
    private readonly string bucket = Required("BOOK_ALIGNMENT_BUCKET");
    private readonly string queue = Required("BOOK_ALIGNMENT_QUEUE");
    private readonly string library = Required("BOOK_LIBRARY_BUCKET");
    private readonly string modelDirectory = Required("MODEL_DIR");
    private CatalogRepository tracks = null!;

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
        var source = new WolneLekturySource(http);
        var catalog = new CatalogWorker(source, Dynamo, Required("BOOK_CATALOG_TABLE"), Clock);
        var staging = new CatalogStaging(source, new SourceCache(S3, bucket));
        var repository = new BookRepository(Dynamo, jobsTable, Clock);
        tracks = new CatalogRepository(Dynamo, Required("BOOK_CATALOG_TABLE"));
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
                        try { await Handle(repository, catalog, staging, sqs, protection, message, stopped.Token); }
                        catch (Exception error) when (!stopped.IsCancellationRequested)
                        {
                            // The type only: messages can carry provider URLs or request details.
                            Console.WriteLine(BookJson.Serialize(new WorkerRetryLog(error.GetType().Name,
                                (error as Amazon.Runtime.AmazonServiceException)?.ErrorCode ?? (error as CloudException)?.Code)));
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
        (await new BookRepository(Dynamo, jobsTable, Clock).LoadControl(cancellation)).Control.Paused;

    private async Task Handle(BookRepository repository, CatalogWorker catalog, CatalogStaging staging, IAmazonSQS sqs, TaskProtection protection, Message message,
        CancellationToken stopped)
    {
        var pointer = BookQueueMessage.Read(message.Body);
        if (pointer.Owner is not { } owner || !BookRepository.IsOwner(owner) || pointer.Bucket != bucket || pointer.JobId is not { } id || !BookRepository.IsHash(id))
            throw new InvalidDataException("Invalid queue pointer");
        var row = await repository.Find(owner, id, stopped);
        if (BookRepository.IsSettled(owner, row))
        {
            await Acknowledge();
            return;
        }
        if (row is null) throw new CloudException("NOT_FOUND", 404);
        var kind = row.EffectiveKind;
        if (pointer.Key != BookRepository.InputKey(row) || pointer.VersionId != row.InputVersion ||
            (pointer.Kind ?? BookJson.Name(BookJobKind.Upload)) != BookJson.Name(kind))
            throw new InvalidDataException("Invalid queue input identity");

        if (await Paused(stopped))
        {
            // Maintenance pause: the job stays durable and active. Giving back its dispatch reservation lets recovery queue a fresh
            // pointer at once, which waits in the queue until admission resumes.
            await repository.ReleaseDispatch(row, stopped);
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
            if (kind == BookJobKind.CatalogRefresh)
            {
                var count = await catalog.Refresh(repository, claim, Progress, cancellation);
                await repository.CompleteRefresh(current, count, cancellation);
                return;
            }
            var source = kind == BookJobKind.CatalogImport
                ? await staging.StageBook(claim.SourceBook ?? throw new InvalidDataException("Missing DynamoDB record field source_book"),
                    scratch.FullName, Progress, cancellation)
                : await DownloadInput(claim, scratch.FullName, cancellation);
            IReadOnlyList<string> hashes = [];
            var (file, review, seconds) = await new BookMedia(modelDirectory).Align(source, scratch.FullName, BookPackage.For(current), Progress,
                cancellation, async audio =>
                {
                    current = await repository.Measure(current, audio, cancellation);
                    // The length is known only now. A book longer than the Premium hours left ends here, before the long stage.
                    if (current.OverAudioLimit) throw new CloudException("ALIGNMENT_HOURS_LIMIT", 403);
                }, async audio =>
                {
                    hashes = await CatalogRecognition.Hashes(audio, cancellation);
                    // The app asks before it uploads; this is the same check on what actually arrived.
                    if (kind == BookJobKind.Upload && await new CatalogRecognition(tracks, repository).Find(hashes, cancellation) is { } book)
                        throw new RecognizedBookException(book.Id);
                });
            await Progress(BookJobStatus.Publishing, 95);
            var artifact = await Publish(current, kind, file, cancellation);
            await repository.Succeed(current, artifact, review, (long)Math.Ceiling(seconds), cancellation);
            // The provider's files of a prepared catalog book are how the same book is recognized among own files.
            if (kind == BookJobKind.CatalogImport && claim.CatalogId is { } prepared) await IndexTracks(prepared, hashes, cancellation);
        }
        catch (RecognizedBookException error) when (!cancellation.IsCancellationRequested)
        {
            await repository.FailRecognized(current, error.Book, cancellation);
        }
        catch (CloudException error) when (TerminalErrors.Contains(error.Code) && !cancellation.IsCancellationRequested)
        {
            await repository.Fail(current, error.Code, cancellation);
            if (kind == BookJobKind.CatalogImport && error.Code is "SOURCE_UNAVAILABLE" or "SOURCE_CHANGED")
                await RefreshStaleCatalog(repository, error.Code, cancellation);
        }
        catch (Exception) when (!cancellation.IsCancellationRequested)
        {
            if (current.Attempts >= 3) await repository.Fail(current, "INFRASTRUCTURE_FAILURE", cancellation);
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
        async Task Progress(BookJobStatus status, int percentage)
        {
            if (current.Status != status || current.Progress != percentage) current = await repository.Advance(current, status, percentage, cancellation);
        }
    }

    private async Task IndexTracks(string book, IReadOnlyList<string> hashes, CancellationToken cancellation)
    {
        // Best effort: the book is published already, and `catalog-index` fills in what is missing here.
        try { await tracks.IndexTracks(book, hashes, cancellation); }
        catch (Exception error) when (error is Amazon.DynamoDBv2.AmazonDynamoDBException && !cancellation.IsCancellationRequested)
        {
            Console.WriteLine(BookJson.Serialize(new CatalogRefreshLog("catalog_track_index_failed", Error: error.GetType().Name)));
        }
    }

    private static async Task RefreshStaleCatalog(BookRepository repository, string reason, CancellationToken cancellation)
    {
        // Best effort: the import has already failed durably; a missed refresh only waits for the weekly schedule.
        try
        {
            if (await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.FromHours(6), cancellation))
                Console.WriteLine(BookJson.Serialize(new CatalogRefreshLog("catalog_refresh_requested", Reason: reason)));
        }
        catch (Exception error) when (!cancellation.IsCancellationRequested)
        {
            Console.WriteLine(BookJson.Serialize(new CatalogRefreshLog("catalog_refresh_request_failed", Error: error.GetType().Name)));
        }
    }

    private static async Task MaintainLease(BookRepository repository, TaskProtection protection, BookJob claim, CancellationTokenSource working)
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

    private async Task<string> DownloadInput(BookJob row, string root, CancellationToken cancellation)
    {
        var key = BookRepository.InputKey(row);
        var version = row.InputVersion ?? throw new InvalidDataException("Missing DynamoDB record field input_version");
        var stored = await S3.GetObjectMetadataAsync(new GetObjectMetadataRequest { BucketName = bucket, Key = key, VersionId = version }, cancellation);
        var expected = row.SizeBytes ?? throw new InvalidDataException("Missing DynamoDB record field size_bytes");
        if (stored.ContentLength is <= 0 or > BookRepository.ArchiveLimit || stored.ContentLength != expected)
            throw new CloudException("INPUT_TOO_LARGE", 413);
        using var incoming = await S3.GetObjectAsync(new GetObjectRequest { BucketName = bucket, Key = key, VersionId = version }, cancellation);
        var output = Path.Combine(root, "input.zip");
        var (bytes, hash) = await WolneLekturySource.Copy(incoming.ResponseStream, output, BookRepository.ArchiveLimit, null, cancellation);
        if (bytes != expected || hash != (row.Sha256 ?? throw new InvalidDataException("Missing DynamoDB record field sha256"))) throw new CloudException("CHECKSUM_MISMATCH", 409);
        return output;
    }

    private async Task<BookArtifact> Publish(BookJob row, BookJobKind kind, string file, CancellationToken cancellation)
    {
        var id = row.JobId;
        var lease = row.LeaseToken ?? throw new InvalidDataException("Missing DynamoDB record field lease_token");
        var fromCatalog = kind == BookJobKind.CatalogImport;
        var key = fromCatalog ? $"library/catalog-results/{id}/{lease}/book.book.zip" : $"books/{row.Owner}/{id}/{lease}/book.book.zip";
        byte[] hash;
        await using (var stream = File.OpenRead(file)) hash = await SHA256.HashDataAsync(stream, cancellation);
        var version = await ArchiveUpload.Put(S3, fromCatalog ? library : bucket, key, file, cancellation);
        return new BookArtifact { Key = key, VersionId = version, Bytes = new FileInfo(file).Length, Sha256 = Convert.ToHexStringLower(hash) };
    }
}
