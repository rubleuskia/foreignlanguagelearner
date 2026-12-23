using System.IO.Compression;
using System.Net;
using System.Text;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

internal sealed class CatalogWorker(WolneLekturySource source, IAmazonDynamoDB dynamo, string catalogTable, IAmazonS3 s3, string cacheBucket,
    TimeProvider clock)
{
    private const int TextLimit = 10_000_000;
    private readonly CatalogRepository catalog = new(dynamo, catalogTable);

    public async Task<int> Refresh(BookRepository jobs, BookJob job, Func<BookJobStatus, int, Task> progress, CancellationToken cancellation)
    {
        var listing = await source.Listing(cancellation);
        var books = new List<CatalogBook>();
        for (var index = 0; index < listing.Count; index++)
        {
            if (listing[index] is not { } item) throw new CloudException("INVALID_SOURCE");
            var slug = item.Slug ?? throw new InvalidDataException("Wolne Lektury listing entry has no slug");
            var detail = await source.Detail(slug, cancellation);
            if (WolneLekturySource.Normalize(slug, detail) is { } book)
            {
                var validators = new List<SourceValidator>();
                foreach (var url in Urls(book.Source)) validators.Add(await source.Validator(url, cancellation));
                books.Add(WolneLekturySource.Normalize(slug, detail, validators)!);
            }
            await progress(BookJobStatus.Preparing, 10 + 80 * (index + 1) / listing.Count);
        }
        await Publish(books, jobs, job, cancellation);
        return books.Count;
    }

    /// <summary>
    /// Writes one batch until DynamoDB has stored every item. All records of a generation share one partition key, so a refresh
    /// writes into a single partition (about 1000 WCU/s) and DynamoDB throttles whole requests, not only individual items. Throttled
    /// requests and unprocessed items are retried with backoff for about two minutes before the refresh gives up.
    /// </summary>
    internal static async Task WriteAll(Func<Dictionary<string, List<WriteRequest>>, CancellationToken, Task<BatchWriteItemResponse>> write,
        Dictionary<string, List<WriteRequest>> pending, Func<TimeSpan, CancellationToken, Task> wait, CancellationToken cancellation)
    {
        var delay = TimeSpan.FromMilliseconds(100);
        for (var attempt = 0; pending.Count > 0; attempt++)
        {
            try { pending = (await write(pending, cancellation)).UnprocessedItems ?? []; }
            catch (AmazonDynamoDBException error) when (Throttled(error) && attempt < 30) { }
            if (pending.Count == 0) return;
            if (attempt >= 30) throw new InvalidOperationException("DynamoDB kept throttling the catalog generation");
            await wait(delay, cancellation);
            delay = TimeSpan.FromMilliseconds(Math.Min(5000, delay.TotalMilliseconds * 2));
        }
    }

    private static bool Throttled(AmazonDynamoDBException error) =>
        error is ProvisionedThroughputExceededException or RequestLimitExceededException || error.ErrorCode is "ThrottlingException";

    private async Task Publish(IReadOnlyCollection<CatalogBook> books, BookRepository jobs, BookJob job, CancellationToken cancellation)
    {
        if (books.Count == 0 || books.Select(book => book.Id).Distinct(StringComparer.Ordinal).Count() != books.Count)
            throw new CloudException("INVALID_SOURCE");
        var previous = await catalog.ActiveGeneration(cancellation);
        var generation = Guid.NewGuid().ToString("N");
        await catalog.WriteGeneration(generation, books, cancellation);
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        await catalog.Activate(new CatalogControl { Value = generation, UpdatedAt = now, Count = books.Count }, previous, jobs.LeaseCheck(job, now),
            cancellation);
    }

    public async Task<string> StageBook(CatalogBook book, string root, Func<BookJobStatus, int, Task> progress, CancellationToken cancellation)
    {
        var spec = book.Source;
        var tracks = spec.Tracks;
        if (tracks.Count > BookPackage.MaxTracks) throw new CloudException("TRACK_LIMIT_EXCEEDED");
        var limit = BookInputLimits.Catalog.Archive;
        var records = spec.Validators;
        var validators = records.GroupBy(value => value.Url, StringComparer.Ordinal)
            .ToDictionary(group => group.Key, group => group.First(), StringComparer.Ordinal);
        if (records.Sum(validator => validator.Bytes) > limit)
            throw new CloudException("INPUT_TOO_LARGE", 413);
        var input = Directory.CreateDirectory(Path.Combine(root, "source")).FullName;
        var format = spec.TextFormat;
        if (format is not ("txt" or "epub")) throw new CloudException("INVALID_TEXT");
        var text = $"text.{format}";
        var definitions = new List<(string Url, string Name)> { (spec.Text, text) };
        for (var index = 0; index < tracks.Count; index++) definitions.Add((tracks[index].Url, $"audio/{index + 1:000}.mp3"));
        long used = 0;
        var hashes = new List<ProvenanceFile>();
        for (var index = 0; index < definitions.Count; index++)
        {
            var (url, name) = definitions[index];
            var path = Path.Combine(input, name);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            var key = $"sources/{book.Id}/{book.SourceVersion}/{name}";
            var remaining = Math.Min(limit - used, index == 0 ? TextLimit : limit);
            var (bytes, hash) = await FromCacheOrSource(url, path, key, remaining, validators.GetValueOrDefault(url), cancellation);
            used += bytes;
            hashes.Add(new ProvenanceFile(name, hash));
            await progress(BookJobStatus.Downloading, 10 + 4 * (index + 1) / definitions.Count);
        }
        var provenance = new BookProvenance
        {
            Url = book.SourceUrl, Title = book.Title, Author = book.Author, SourceVersion = book.SourceVersion, Files = hashes, Narration = tracks,
        };
        if (format == "txt")
        {
            var path = Path.Combine(input, text);
            var original = (await File.ReadAllTextAsync(path, new UTF8Encoding(false, true), cancellation)).Replace("\r\n", "\n").Replace('\r', '\n');
            var notice = original.LastIndexOf("\n-----\nTa lektura, podobnie jak", StringComparison.Ordinal);
            if (notice >= 0)
            {
                provenance.OriginalNotices = original[notice..];
                original = original[..notice];
            }
            await File.WriteAllTextAsync(path, original, cancellation);
        }
        else provenance.OriginalTextUrl = spec.Text;
        if (book.CoverUrl is { Length: > 0 } cover && Path.GetExtension(cover) is ".jpg" or ".jpeg" or ".png")
        {
            var file = Path.Combine(input, "cover.jpg");
            try { await source.Download(cover, file, Math.Min(2_000_000, limit - used), null, cancellation); }
            catch (Exception error) when (error is CloudException or HttpRequestException or IOException) { File.Delete(file); }
        }
        await File.WriteAllTextAsync(Path.Combine(input, "provenance.json"), BookJson.Serialize(provenance), cancellation);
        await File.WriteAllTextAsync(Path.Combine(input, "input.json"), BookJson.Serialize(new BookInputManifest
        {
            Audio = definitions.Skip(1).Select(item => item.Name).ToArray(), Text = text,
        }), cancellation);
        var archive = Path.Combine(root, "input.zip");
        // Stored, not deflated: MP3 does not compress and a long book would spend minutes on it.
        ZipFile.CreateFromDirectory(input, archive, CompressionLevel.NoCompression, includeBaseDirectory: false);
        if (new FileInfo(archive).Length > limit) throw new CloudException("INPUT_TOO_LARGE", 413);
        return archive;
    }

    private async Task<(long Bytes, string Sha256)> FromCacheOrSource(string url, string path, string key, long limit,
        SourceValidator? expected, CancellationToken cancellation)
    {
        GetObjectResponse? cached = null;
        try { cached = await s3.GetObjectAsync(cacheBucket, key, cancellation); }
        catch (AmazonS3Exception error) when (error.StatusCode == HttpStatusCode.NotFound) { }
        if (cached is not null)
        {
            using (cached)
            {
                var result = await WolneLekturySource.Copy(cached.ResponseStream, path, limit, cached.ContentLength, cancellation);
                if (result.Sha256 != cached.Metadata["x-amz-meta-sha256"]) throw new CloudException("CHECKSUM_MISMATCH", 409);
                return result;
            }
        }
        var downloaded = await source.Download(url, path, limit, expected, cancellation);
        await using var stream = File.OpenRead(path);
        var put = new PutObjectRequest { BucketName = cacheBucket, Key = key, InputStream = stream, ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256 };
        put.Metadata["sha256"] = downloaded.Sha256;
        await s3.PutObjectAsync(put, cancellation);
        return downloaded;
    }

    private static IEnumerable<string> Urls(CatalogSource media) => new[] { media.Text }.Concat(media.Tracks.Select(track => track.Url));
}
