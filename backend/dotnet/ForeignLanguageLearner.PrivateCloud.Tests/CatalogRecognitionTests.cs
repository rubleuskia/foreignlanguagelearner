using System.IO.Compression;
using System.Text.Json;
using Amazon;
using Amazon.Runtime;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class CatalogRecognitionTests
{
    private const string Version = "v1";
    private static readonly string A = Hash('a'), B = Hash('b'), C = Hash('c'), D = Hash('d'), E = Hash('e'), X = Hash('1'), Y = Hash('2');

    [LocalDynamoFact]
    public async Task OwnAudioThatIsAPreparedCatalogBookIsRecognizedByItsFiles()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("catalog", "generation", "id");
        var jobs = new BookRepository(local.Client, await local.Create("books", "owner", "job_id"), TimeProvider.System);
        var catalog = new CatalogRepository(local.Client, table);
        var recognition = new CatalogRecognition(catalog, jobs);
        var generation = new string('a', 32);
        await catalog.WriteGeneration(generation, [Book("poem", 1), Book("collection", 3), Book("draft", 2)], default);
        await catalog.IndexTracks("poem", [A], default);
        await catalog.IndexTracks("collection", [A, B, C], default);
        await catalog.IndexTracks("draft", [D, E], default);

        // Nothing is recognized before the catalog is published and the books are prepared.
        Assert.Null(await recognition.Find([A, B, C], default));
        await local.Client.PutItemAsync(table, new() { ["generation"] = new("control"), ["id"] = new("active"), ["value"] = new(generation) });
        Assert.Null(await recognition.Find([A, B, C], default));
        foreach (var id in new[] { "poem", "collection" })
            await jobs.RecordLocalResult(CatalogApi.ImportJobId(id, Version), new CatalogAdmission
            {
                Kind = BookJobKind.CatalogImport, Title = id, Language = "pl", CatalogId = id, SourceVersion = Version, Pipeline = CatalogApi.Pipeline,
            }, new BookArtifact { Key = id, VersionId = "1" }, review: false, default);

        async Task<string?> Found(params string[] audio) => (await recognition.Find(audio, default))?.Id;
        Assert.Equal("collection", await Found(A, B, C));
        // Repeating the index and the order of the files change nothing.
        await catalog.IndexTracks("collection", [C, A, B], default);
        Assert.Equal("collection", await Found(C, B, A, A));
        // A file shared by a collection and its part: the book of the same size.
        Assert.Equal("poem", await Found(A));
        // More than half of the files, so one added or replaced file does not hide the book.
        Assert.Equal("collection", await Found(A, B, X));
        Assert.Null(await Found(A, X, Y));
        Assert.Null(await Found(B, X));
        // A book that is not prepared cannot be offered, and neither can one that left the catalog.
        Assert.Null(await Found(D, E));
        await catalog.IndexTracks("left", [X], default);
        Assert.Null(await Found(X));
        Assert.Null(await Found());

        using var s3 = new AmazonS3Client(new AnonymousAWSCredentials(), RegionEndpoint.EUNorth1);
        var api = new CatalogApi(local.Client, table, jobs, s3, "library", new CatalogSettings(new CatalogPlan(3, 10), []));
        var access = new CatalogBookAccess(new AccountAccess("user", false, "person"),
            new BookAllowances(local.Client, await local.Create("account", "id"), new BookLimits(3, 15, 1000), TimeProvider.System), [], _ => { });
        Task<object> Ask(object body) => api.Handle(new CloudRequest(JsonSerializer.SerializeToElement(new
        {
            routeKey = "POST /v1/catalog/recognize", body = JsonSerializer.Serialize(body),
        })), access, default);
        Assert.Equal("collection", Assert.IsType<CatalogRecognitionResponse>(await Ask(new { audio_sha256 = new[] { A, B, C } })).Book?.Id);
        Assert.Null(Assert.IsType<CatalogRecognitionResponse>(await Ask(new { audio_sha256 = new[] { X } })).Book);
        foreach (var body in new object[]
        {
            new { }, new { audio_sha256 = Array.Empty<string>() }, new { audio_sha256 = new[] { "abc" } }, new { audio_sha256 = new[] { A.ToUpperInvariant() } },
            new { audio_sha256 = Enumerable.Repeat(A, BookPackage.MaxTracks + 1) }, new { audio_sha256 = new[] { A }, title = "x" },
            new { audio_sha256 = new string?[] { null } },
        })
            Assert.Equal("INVALID_PARAMETER", (await Assert.ThrowsAsync<CloudException>(() => Ask(body))).Code);
    }

    [LocalDynamoFact]
    public async Task AJobWhoseAudioIsACatalogBookEndsWithThatBookAndSpendsNoHours()
    {
        await using var local = new LocalDynamo();
        var jobs = new BookRepository(local.Client, await local.Create("books", "owner", "job_id"), TimeProvider.System);
        var body = JsonSerializer.SerializeToElement(new { title = "Own", language = "pl", size_bytes = 10, sha256 = A });
        var job = await jobs.Create("anna", Guid.NewGuid().ToString("D"), body, null, default);
        job = await jobs.Queue(await jobs.MarkUploaded(job, "v", default), 3600, default);
        job = Assert.IsType<BookJob>(await jobs.Claim(job, default));
        job = await jobs.Measure(job, 1800, default);
        var view = BookJobView.From(await jobs.FailRecognized(job, "lalka", default));
        Assert.Equal((BookJobStatus.Failed, "CATALOG_BOOK", "lalka"), (view.Status, view.ErrorCode, view.CatalogBookId));
        Assert.Equal(0, (await jobs.Usage("anna", default)).MonthSeconds);
        Assert.Contains("\"catalog_book_id\":\"lalka\"", JsonSerializer.Serialize(view));
    }

    [Fact]
    public async Task FilesAreHashedAsTheyWereSent()
    {
        var directory = Directory.CreateTempSubdirectory("recognition-");
        try
        {
            var file = Path.Combine(directory.FullName, "a.mp3");
            await File.WriteAllTextAsync(file, "abc");
            Assert.Equal(["ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"], await CatalogRecognition.Hashes([file], default));
        }
        finally { directory.Delete(recursive: true); }
    }

    [Fact]
    public async Task AnArchiveInS3IsReadInBlocksWithoutDownloadingIt()
    {
        using var memory = new MemoryStream();
        using (var archive = new ZipArchive(memory, ZipArchiveMode.Create, leaveOpen: true))
        {
            var filler = new byte[700_000];
            Random.Shared.NextBytes(filler);
            await using (var audio = archive.CreateEntry("chapter-001/audio.m4a", CompressionLevel.NoCompression).Open()) await audio.WriteAsync(filler);
            await using (var entry = archive.CreateEntry("provenance.json").Open())
                await entry.WriteAsync("""{"files":[{"path":"audio/001.mp3","sha256":"x"}]}"""u8.ToArray());
            await using (var audio = archive.CreateEntry("chapter-002/audio.m4a", CompressionLevel.NoCompression).Open()) await audio.WriteAsync(filler);
        }
        using var s3 = new Ranged(memory.ToArray());
        await using var stream = await S3RangeStream.Open(s3, "library", "key", "1", default);
        using var read = new ZipArchive(stream, ZipArchiveMode.Read);
        using var text = new StreamReader(read.GetEntry("provenance.json")!.Open());
        Assert.Contains("audio/001.mp3", await text.ReadToEndAsync());
        Assert.InRange(s3.Bytes, 1, memory.Length / 2);
    }

    private static string Hash(char digit) => new(digit, 64);

    private static CatalogBook Book(string id, int tracks) => new()
    {
        Id = id, Title = id, Language = "pl", Author = "", Genres = [], Shelves = ["other"], ChapterCount = tracks, SourceUrl = "u", Excerpt = "",
        SourceVersion = Version, Source = new CatalogSource
        {
            Slug = id, Text = "t", TextFormat = "epub", Validators = [],
            Tracks = Enumerable.Range(1, tracks).Select(index => new CatalogTrack { Url = $"{id}/{index}", Title = $"{index}", Artist = "", Director = null }).ToArray(),
        },
    };

    /// <summary>One object served by ranges, counting the bytes asked for.</summary>
    private sealed class Ranged(byte[] content) : AmazonS3Client(new AnonymousAWSCredentials(), RegionEndpoint.EUNorth1)
    {
        public long Bytes { get; private set; }

        public override Task<GetObjectMetadataResponse> GetObjectMetadataAsync(GetObjectMetadataRequest request, CancellationToken cancellationToken = default) =>
            Task.FromResult(new GetObjectMetadataResponse { ContentLength = content.Length });

        public override Task<GetObjectResponse> GetObjectAsync(GetObjectRequest request, CancellationToken cancellationToken = default)
        {
            var (start, end) = ((int)request.ByteRange.Start, (int)request.ByteRange.End);
            Bytes += end - start + 1;
            return Task.FromResult(new GetObjectResponse { ResponseStream = new MemoryStream(content, start, end - start + 1) });
        }
    }
}
