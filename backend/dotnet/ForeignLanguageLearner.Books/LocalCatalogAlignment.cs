using System.Diagnostics;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon;
using Amazon.DynamoDBv2;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

/// <summary>
/// Aligns catalog books on this computer with the cloud worker's pipeline (provider download, <see cref="BookMedia"/>, book archive)
/// and no AWS compute, queue, job table or bucket. <c>catalog-export</c> saves the published catalog once; <c>catalog-align</c> then
/// works offline from that file, one result directory per book, and resumes by skipping books whose archive already exists.
/// </summary>
internal static class LocalCatalogAlignment
{
    private static readonly JsonSerializerOptions Lines = new() { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

    /// <summary>Writes every book of the active catalog generation to <paramref name="output"/> as one JSON array.</summary>
    public static async Task<int> Export(string table, string output)
    {
        using var dynamo = new AmazonDynamoDBClient(RegionEndpoint.EUNorth1);
        var catalog = new CatalogRepository(dynamo, table);
        var generation = await catalog.ActiveGeneration(default) ?? throw new InvalidOperationException("The catalog has no published generation");
        var books = new List<CatalogBook>();
        string? after = null;
        do
        {
            var (page, next) = await catalog.Page(generation, after, default);
            books.AddRange(page.Select(book => book with { Generation = null }));
            after = next;
        } while (after is not null);
        await File.WriteAllTextAsync(output, JsonSerializer.Serialize(books, BookJson.Storage));
        Console.WriteLine($"{books.Count} books of generation {generation} written to {output}");
        return 0;
    }

    /// <summary>
    /// Aligns the books of <paramref name="catalogFile"/>, in the order of <paramref name="idsFile"/> (one id per line) when given.
    /// Writes <c>&lt;output&gt;/&lt;id&gt;/book.book.zip</c> and <c>result.json</c>, and one line per event to <c>&lt;output&gt;/log.jsonl</c>.
    /// A failed book is logged and left without an archive, so the next run tries it again.
    /// </summary>
    public static async Task<int> Align(string catalogFile, string? idsFile, string output, string modelDirectory, int parallel)
    {
        if (parallel < 1) throw new ArgumentException("--parallel must be at least 1");
        var all = JsonSerializer.Deserialize<List<CatalogBook>>(await File.ReadAllTextAsync(catalogFile), BookJson.Storage)
            ?? throw new InvalidDataException("Empty catalog file");
        var byId = all.ToDictionary(book => book.Id, StringComparer.Ordinal);
        var order = idsFile is null
            ? all
            : (await File.ReadAllLinesAsync(idsFile)).Select(line => line.Trim()).Where(line => line.Length > 0)
                .Select(id => byId.GetValueOrDefault(id) ?? throw new InvalidDataException($"Book {id} is not in the catalog file")).ToList();
        Directory.CreateDirectory(output);
        var pending = new Queue<CatalogBook>(order.Where(book => !File.Exists(Path.Combine(output, book.Id, "book.book.zip"))));
        // The model processes share the cores: each gets an equal slice of threads.
        var threads = Math.Max(1, Environment.ProcessorCount / parallel).ToString();
        Environment.SetEnvironmentVariable("OMP_NUM_THREADS", threads);
        Environment.SetEnvironmentVariable("MKL_NUM_THREADS", threads);

        using var stopped = new CancellationTokenSource();
        Console.CancelKeyPress += (_, args) =>
        {
            args.Cancel = true;
            stopped.Cancel();
        };
        using var http = CloudHttp.CreateClient();
        var staging = new CatalogStaging(new WolneLekturySource(http), cache: null);
        var log = new SemaphoreSlim(1, 1);
        await Log(new LocalEvent("start", Total: order.Count, Pending: pending.Count, Parallel: parallel));
        var failed = 0;
        var workers = Enumerable.Range(0, parallel).Select(async _ =>
        {
            while (!stopped.IsCancellationRequested)
            {
                CatalogBook book;
                lock (pending)
                {
                    if (!pending.TryDequeue(out book!)) return;
                }
                if (!await AlignOne(book)) Interlocked.Increment(ref failed);
            }
        });
        await Task.WhenAll(workers);
        await Log(new LocalEvent(stopped.IsCancellationRequested ? "stopped" : "finished", Failed: failed));
        return failed == 0 && !stopped.IsCancellationRequested ? 0 : 1;

        async Task<bool> AlignOne(CatalogBook book)
        {
            var timer = Stopwatch.StartNew();
            var scratch = Directory.CreateTempSubdirectory("local-book-");
            var job = new BookPackage(book.Title, book.Language, book.Source.Tracks.Select(track => track.Title).ToArray());
            await Log(new LocalEvent("started", book.Id, book.Title, Duration: book.Duration));
            try
            {
                var archive = await staging.StageBook(book, scratch.FullName, NoProgress, stopped.Token);
                var (file, review, _) = await new BookMedia(modelDirectory).Align(archive, scratch.FullName, job, NoProgress, stopped.Token);
                var target = Directory.CreateDirectory(Path.Combine(output, book.Id)).FullName;
                string sha;
                await using (var stream = File.OpenRead(file)) sha = Convert.ToHexStringLower(await SHA256.HashDataAsync(stream, stopped.Token));
                var bytes = new FileInfo(file).Length;
                var result = new LocalResult(book.Id, book.Title, book.SourceVersion, review, bytes, sha, (long)timer.Elapsed.TotalSeconds,
                    DateTimeOffset.UtcNow.ToUnixTimeSeconds());
                await File.WriteAllTextAsync(Path.Combine(target, "result.json"), JsonSerializer.Serialize(result, Lines));
                // The archive goes last: its presence marks the book done for the next run.
                File.Move(file, Path.Combine(target, "book.book.zip"), overwrite: true);
                await Log(new LocalEvent("done", book.Id, book.Title, Duration: book.Duration, Review: review, Bytes: bytes,
                    Seconds: (long)timer.Elapsed.TotalSeconds));
                return true;
            }
            catch (Exception error) when (!stopped.IsCancellationRequested)
            {
                var reason = error is CloudException cloud ? cloud.Code : $"{error.GetType().Name}: {error.Message}";
                await Log(new LocalEvent("failed", book.Id, book.Title, Duration: book.Duration, Error: reason, Seconds: (long)timer.Elapsed.TotalSeconds));
                await RecordFailure(output, new LocalFailure("align", book.Id, book.Title, book.Duration, reason, DateTimeOffset.UtcNow.ToString("O")));
                KeepEvidence(scratch.FullName, Path.Combine(output, "_failed", book.Id), error);
                return false;
            }
            finally
            {
                try { scratch.Delete(recursive: true); }
                catch (IOException) { }
            }
        }

        async Task Log(LocalEvent value)
        {
            var line = JsonSerializer.Serialize(value with { At = DateTimeOffset.UtcNow.ToString("O") }, Lines);
            await log.WaitAsync();
            try
            {
                await File.AppendAllTextAsync(Path.Combine(output, "log.jsonl"), line + "\n");
                Console.WriteLine(line);
            }
            finally { log.Release(); }
        }
    }

    /// <summary>
    /// Publishes finished local results so the app can download them: uploads each archive to the library bucket under
    /// <c>library/catalog-results/&lt;job&gt;/local-&lt;sha&gt;/book.book.zip</c> and records the book's import job as succeeded.
    /// A <c>published.json</c> marks a published book. Books whose import is active or already succeeded in the cloud are left alone.
    /// A book that fails <see cref="BookTimingCheck"/> is held back, with the reason in its <c>held.json</c>, until it is aligned again
    /// or named in <paramref name="accepted"/>: someone listened to it and decided that it may be published as it is.
    /// </summary>
    public static async Task<int> Publish(string catalogFile, string results, string jobsTable, string libraryBucket, IReadOnlyCollection<string> accepted)
    {
        var byId = (JsonSerializer.Deserialize<List<CatalogBook>>(await File.ReadAllTextAsync(catalogFile), BookJson.Storage)
            ?? throw new InvalidDataException("Empty catalog file")).ToDictionary(book => book.Id, StringComparer.Ordinal);
        using var dynamo = new AmazonDynamoDBClient(RegionEndpoint.EUNorth1);
        using var s3 = new AmazonS3Client(RegionEndpoint.EUNorth1);
        var jobs = new BookRepository(dynamo, jobsTable, TimeProvider.System);
        int published = 0, skipped = 0, held = 0, failed = 0;
        foreach (var directory in Directory.EnumerateDirectories(results).Order(StringComparer.Ordinal))
        {
            var archive = Path.Combine(directory, "book.book.zip");
            var marker = Path.Combine(directory, "published.json");
            if (!File.Exists(archive) || File.Exists(marker)) continue;
            var result = JsonSerializer.Deserialize<LocalResult>(await File.ReadAllTextAsync(Path.Combine(directory, "result.json")))
                ?? throw new InvalidDataException($"Empty result in {directory}");
            try
            {
                var book = byId.GetValueOrDefault(result.Id) ?? throw new InvalidDataException("not in the catalog file");
                if (book.SourceVersion != result.SourceVersion) throw new InvalidDataException("source version differs from the catalog");
                string sha;
                await using (var stream = File.OpenRead(archive)) sha = Convert.ToHexStringLower(await SHA256.HashDataAsync(stream));
                if (sha != result.Sha256) throw new InvalidDataException("archive checksum differs from result.json");
                if (!accepted.Contains(book.Id) && await Hold(directory, result, sha))
                {
                    held++;
                    continue;
                }
                var id = CatalogApi.ImportJobId(book.Id, book.SourceVersion);
                if (await jobs.Find(id, default) is { } existing && (!existing.Status.IsTerminal() || existing.Status.IsSuccess()))
                {
                    Console.WriteLine($"skip {book.Id}: cloud job is {BookJson.Name(existing.Status)}");
                    skipped++;
                    continue;
                }
                var key = $"library/catalog-results/{id}/local-{sha[..16]}/book.book.zip";
                var version = await ArchiveUpload.Put(s3, libraryBucket, key, archive, default);
                var artifact = new BookArtifact { Key = key, VersionId = version, Bytes = new FileInfo(archive).Length, Sha256 = sha };
                var title = string.Concat(book.Title.EnumerateRunes().Take(200).Select(rune => rune.ToString()));
                var recorded = await jobs.RecordLocalResult(id, new CatalogAdmission
                {
                    Kind = BookJobKind.CatalogImport, Title = title, Language = book.Language, CatalogId = book.Id, SourceVersion = book.SourceVersion,
                    SourceBook = book, Pipeline = CatalogApi.Pipeline,
                }, artifact, result.RequiresReview, default);
                if (recorded is null)
                {
                    Console.WriteLine($"skip {book.Id}: cloud job changed meanwhile");
                    skipped++;
                    continue;
                }
                await File.WriteAllTextAsync(marker, JsonSerializer.Serialize(new { job_id = id, key, version_id = version }));
                published++;
            }
            catch (Exception error) when (error is InvalidDataException or IOException or AmazonS3Exception or AmazonDynamoDBException or CloudException)
            {
                Console.WriteLine($"failed {result.Id}: {error.Message}");
                await RecordFailure(results, new LocalFailure("publish", result.Id, result.Title, null, $"{error.GetType().Name}: {error.Message}",
                    DateTimeOffset.UtcNow.ToString("O")));
                failed++;
            }
        }
        Console.WriteLine($"published {published}, skipped {skipped}, held {held}, failed {failed}");
        return failed == 0 ? 0 : 1;
    }

    /// <summary>Whether the book fails the timing check. The verdict on an archive is kept in <c>held.json</c>, so a publisher that runs
    /// in a loop reads a held archive once and lists it in <c>failures.jsonl</c> once.</summary>
    internal static async Task<bool> Hold(string directory, LocalResult result, string sha)
    {
        var file = Path.Combine(directory, "held.json");
        if (File.Exists(file))
        {
            if (JsonSerializer.Deserialize<HeldBook>(await File.ReadAllTextAsync(file))?.Sha256 == sha) return true;
            File.Delete(file);
        }
        var failed = (await BookTimingCheck.Read(Path.Combine(directory, "book.book.zip"))).Where(chapter => chapter.Failed).ToArray();
        if (failed.Length == 0) return false;
        await File.WriteAllTextAsync(file, JsonSerializer.Serialize(new HeldBook(sha, failed), BookJson.Storage));
        var worst = failed.MaxBy(chapter => chapter.LongestRun)!;
        Console.WriteLine($"held {result.Id}: {failed.Length} chapters, {worst.Describe()}");
        await RecordFailure(Path.GetDirectoryName(directory)!, new LocalFailure("timings", result.Id, result.Title, null, worst.Describe(),
            DateTimeOffset.UtcNow.ToString("O")));
        return true;
    }

    /// <summary>
    /// Keeps what explains a failed book in <paramref name="target"/>: the engine's alignment output and the normalized transcript (small
    /// text files, not the audio) and the exception with its stack. Overwrites an earlier attempt's evidence.
    /// </summary>
    private static void KeepEvidence(string scratch, string target, Exception error)
    {
        try
        {
            if (Directory.Exists(target)) Directory.Delete(target, recursive: true);
            Directory.CreateDirectory(target);
            File.WriteAllText(Path.Combine(target, "error.txt"), error.ToString());
            var transcript = Path.Combine(scratch, "transcript.txt");
            if (File.Exists(transcript)) File.Copy(transcript, Path.Combine(target, "transcript.txt"));
            var alignment = Path.Combine(scratch, "alignment");
            if (Directory.Exists(alignment))
                foreach (var file in Directory.EnumerateFiles(alignment))
                    File.Copy(file, Path.Combine(target, Path.GetFileName(file)));
        }
        catch (IOException) { }
    }

    private static readonly SemaphoreSlim FailureFile = new(1, 1);

    /// <summary>
    /// Appends a failure to <c>failures.jsonl</c> next to the results: the list to come back to once the run is over. Entries are never
    /// removed; a book that later succeeds is recognised by its <c>book.book.zip</c> (align) or <c>published.json</c> (publish).
    /// </summary>
    private static async Task RecordFailure(string directory, LocalFailure failure)
    {
        await FailureFile.WaitAsync();
        try { await File.AppendAllTextAsync(Path.Combine(directory, "failures.jsonl"), JsonSerializer.Serialize(failure, Lines) + "\n"); }
        finally { FailureFile.Release(); }
    }

    private static Task NoProgress(BookJobStatus status, int percentage) => Task.CompletedTask;

    private sealed record LocalEvent(
        [property: JsonPropertyName("event")] string Event,
        [property: JsonPropertyName("id")] string? Id = null,
        [property: JsonPropertyName("title")] string? Title = null,
        [property: JsonPropertyName("duration")] string? Duration = null,
        [property: JsonPropertyName("review")] bool? Review = null,
        [property: JsonPropertyName("bytes")] long? Bytes = null,
        [property: JsonPropertyName("seconds")] long? Seconds = null,
        [property: JsonPropertyName("error")] string? Error = null,
        [property: JsonPropertyName("total")] int? Total = null,
        [property: JsonPropertyName("pending")] int? Pending = null,
        [property: JsonPropertyName("parallel")] int? Parallel = null,
        [property: JsonPropertyName("failed")] int? Failed = null,
        [property: JsonPropertyName("at")] string? At = null);

    private sealed record LocalFailure(
        [property: JsonPropertyName("stage")] string Stage,
        [property: JsonPropertyName("id")] string Id,
        [property: JsonPropertyName("title")] string Title,
        [property: JsonPropertyName("duration")] string? Duration,
        [property: JsonPropertyName("error")] string Error,
        [property: JsonPropertyName("at")] string At);

    /// <summary>What a finished book left in its directory, next to <c>book.book.zip</c>.</summary>
    internal sealed record LocalResult(
        [property: JsonPropertyName("id")] string Id,
        [property: JsonPropertyName("title")] string Title,
        [property: JsonPropertyName("source_version")] string SourceVersion,
        [property: JsonPropertyName("requires_review")] bool RequiresReview,
        [property: JsonPropertyName("bytes")] long Bytes,
        [property: JsonPropertyName("sha256")] string Sha256,
        [property: JsonPropertyName("seconds")] long Seconds,
        [property: JsonPropertyName("finished_at")] long FinishedAt);

    /// <summary><c>held.json</c>: why the archive with this checksum was not published.</summary>
    private sealed record HeldBook(
        [property: JsonPropertyName("sha256")] string Sha256,
        [property: JsonPropertyName("chapters")] IReadOnlyList<ChapterTimings> Chapters);
}
