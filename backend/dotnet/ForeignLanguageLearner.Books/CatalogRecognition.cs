using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json;
using Amazon;
using Amazon.DynamoDBv2;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

/// <summary>
/// Recognizes a prepared catalog book in audio a learner brings as their own, by the SHA-256 of each file: the provider's recordings
/// can be downloaded from its site, and a book taken that way would not be a catalog book. Only untouched files are recognized;
/// a re-encoded or retagged file has another hash.
/// </summary>
internal sealed class CatalogRecognition(CatalogRepository catalog, BookRepository jobs)
{
    /// <summary>Terminal error of an upload job whose audio is a catalog book; the job names the book.</summary>
    public const string ErrorCode = "CATALOG_BOOK";

    /// <summary>
    /// The prepared catalog book that more than half of these files belong to, or null. Among several (a collection and one of its
    /// parts share files) it is the one with the most of them, then the one closest in size.
    /// </summary>
    public async Task<CatalogBook?> Find(IReadOnlyCollection<string> audio, CancellationToken cancellation)
    {
        var hashes = audio.Distinct(StringComparer.Ordinal).ToArray();
        if (hashes.Length == 0) return null;
        var counts = (await catalog.TrackBooks(hashes, cancellation)).Values.SelectMany(books => books)
            .GroupBy(book => book, StringComparer.Ordinal).Select(group => (Book: group.Key, Count: group.Count()))
            .Where(item => item.Count * 2 > hashes.Length).OrderByDescending(item => item.Count).ThenBy(item => item.Book, StringComparer.Ordinal)
            .Take(20).ToArray();
        if (counts.Length == 0 || await catalog.ActiveGeneration(cancellation) is not { } generation) return null;
        var candidates = new List<(CatalogBook Book, int Count)>();
        foreach (var (id, count) in counts)
            if (await catalog.Get(generation, id, cancellation) is { } book) candidates.Add((book, count));
        var finished = await jobs.Finished(candidates.Select(item => JobId(item.Book)).ToArray(), cancellation);
        return candidates.Where(item => finished.Contains(JobId(item.Book)))
            .OrderByDescending(item => item.Count).ThenBy(item => Math.Abs(item.Book.Source.Tracks.Count - hashes.Length))
            .ThenBy(item => item.Book.Id, StringComparer.Ordinal).Select(item => item.Book).FirstOrDefault();
    }

    /// <summary>SHA-256 of each file, as lowercase hex.</summary>
    public static async Task<IReadOnlyList<string>> Hashes(IEnumerable<string> files, CancellationToken cancellation)
    {
        var hashes = new List<string>();
        foreach (var file in files)
        {
            await using var stream = File.OpenRead(file);
            hashes.Add(Convert.ToHexStringLower(await SHA256.HashDataAsync(stream, cancellation)));
        }
        return hashes;
    }

    /// <summary>
    /// Fills the index from the results already published: reads <c>provenance.json</c> out of each prepared book's archive in the
    /// library bucket, a few ranged requests a book, and records its audio files. Books prepared by the worker after this code is
    /// deployed record themselves; books published from a local run need this again. Repeating it changes nothing.
    /// </summary>
    public static async Task<int> Index(string catalogTable, string jobsTable, string libraryBucket)
    {
        using var dynamo = new AmazonDynamoDBClient(RegionEndpoint.EUNorth1);
        using var s3 = new AmazonS3Client(RegionEndpoint.EUNorth1);
        var catalog = new CatalogRepository(dynamo, catalogTable);
        var jobs = new BookRepository(dynamo, jobsTable, TimeProvider.System);
        var generation = await catalog.ActiveGeneration(default) ?? throw new InvalidDataException("The catalog has no published generation");
        int indexed = 0, unprepared = 0, failed = 0;
        string? after = null;
        do
        {
            var (books, next) = await catalog.Page(generation, after, default);
            foreach (var book in books)
            {
                if (await jobs.Find(JobId(book), default) is not { Result: { Key: { } key, VersionId: { } version } } job || !job.Status.IsSuccess())
                {
                    unprepared++;
                    continue;
                }
                try
                {
                    await using var stream = await S3RangeStream.Open(s3, libraryBucket, key, version, default);
                    using var archive = new ZipArchive(stream, ZipArchiveMode.Read);
                    await using var entry = (archive.GetEntry("provenance.json") ?? throw new InvalidDataException("no provenance.json")).Open();
                    var provenance = await JsonSerializer.DeserializeAsync<BookProvenance>(entry) ?? throw new InvalidDataException("empty provenance.json");
                    var audio = provenance.Files.Where(file => file.Path.StartsWith("audio/", StringComparison.Ordinal)).Select(file => file.Sha256).ToArray();
                    if (audio.Length == 0) throw new InvalidDataException("provenance.json names no audio");
                    await catalog.IndexTracks(book.Id, audio, default);
                    indexed++;
                }
                catch (Exception error) when (error is InvalidDataException or IOException or JsonException or AmazonS3Exception or AmazonDynamoDBException)
                {
                    Console.WriteLine($"failed {book.Id}: {error.Message}");
                    failed++;
                }
            }
            after = next;
        } while (after is not null);
        Console.WriteLine($"indexed {indexed}, not prepared {unprepared}, failed {failed}");
        return failed == 0 ? 0 : 1;
    }

    private static string JobId(CatalogBook book) => CatalogApi.ImportJobId(book.Id, book.SourceVersion);
}

/// <summary>Read-only seekable view of one S3 object version, fetched in blocks, so a ZIP's directory and one small entry cost a few requests.</summary>
internal sealed class S3RangeStream : Stream
{
    private const int Block = 256 * 1024;
    private readonly IAmazonS3 s3;
    private readonly string bucket, key, version;
    private readonly Dictionary<long, byte[]> blocks = [];

    private S3RangeStream(IAmazonS3 s3, string bucket, string key, string version, long length) =>
        (this.s3, this.bucket, this.key, this.version, Length) = (s3, bucket, key, version, length);

    public static async Task<S3RangeStream> Open(IAmazonS3 s3, string bucket, string key, string version, CancellationToken cancellation)
    {
        var stored = await s3.GetObjectMetadataAsync(new GetObjectMetadataRequest { BucketName = bucket, Key = key, VersionId = version }, cancellation);
        return new S3RangeStream(s3, bucket, key, version, stored.ContentLength);
    }

    public override bool CanRead => true;
    public override bool CanSeek => true;
    public override bool CanWrite => false;
    public override long Length { get; }
    public override long Position { get; set; }

    public override int Read(byte[] buffer, int offset, int count)
    {
        if (Position >= Length || count == 0) return 0;
        var index = Position / Block;
        if (!blocks.TryGetValue(index, out var block))
        {
            var start = index * Block;
            using var response = s3.GetObjectAsync(new GetObjectRequest
            {
                BucketName = bucket, Key = key, VersionId = version, ByteRange = new ByteRange(start, Math.Min(start + Block, Length) - 1),
            }).GetAwaiter().GetResult();
            using var memory = new MemoryStream();
            response.ResponseStream.CopyTo(memory);
            blocks[index] = block = memory.ToArray();
        }
        var from = (int)(Position - index * Block);
        var length = Math.Min(count, block.Length - from);
        if (length <= 0) return 0;
        Array.Copy(block, from, buffer, offset, length);
        Position += length;
        return length;
    }

    public override long Seek(long offset, SeekOrigin origin) =>
        Position = origin switch { SeekOrigin.Begin => offset, SeekOrigin.Current => Position + offset, _ => Length + offset };

    public override void Flush() { }
    public override void SetLength(long value) => throw new NotSupportedException();
    public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
}
