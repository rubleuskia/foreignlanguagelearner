using System.Net;
using System.Text.Json;
using Amazon;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.Runtime;
using Amazon.S3;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using ForeignLanguageLearner.Books;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class CatalogWorkerTests
{
    private const string Detail = """
        {"language":"pol","title":"Book","authors":[{"name":"Author"}],
        "genres":[{"name":"powieść kryminalna"}],"url":"https://wolnelektury.pl/katalog/lektura/test-book/",
        "txt":"https://wolnelektury.pl/media/book/txt/test-book.txt","parent":null,
        "media":[{"type":"mp3","name":"Chapter","url":"https://wolnelektury.pl/media/book/mp3/test-book.mp3"}]}
        """;

    [Theory]
    [InlineData("http://wolnelektury.pl/media/book/example")]
    [InlineData("https://example.com/media/book/example")]
    [InlineData("https://wolnelektury.pl.example.com/media/book/example")]
    [InlineData("https://wolnelektury.pl/media/book/%2e%2e/example")]
    [InlineData("https://wolnelektury.pl/media/book/example?redirect=yes")]
    [InlineData("https://wolnelektury.s3.waw.io.cloud.ovh.net/other/example.mp3")]
    [InlineData("https://wolnelektury.s3.waw.io.cloud.ovh.net.example.com/book/example.mp3")]
    [InlineData("https://other.s3.waw.io.cloud.ovh.net/book/example.mp3")]
    [InlineData("https://wolnelektury.s3.waw.io.cloud.ovh.net/book/%2e%2e/example.mp3")]
    [InlineData("https://wolnelektury.s3.waw.io.cloud.ovh.net/book/example.mp3?X-Amz-Signature=1")]
    [InlineData("https://wolnelektury.s3.waw.io.cloud.ovh.net/api/books/")]
    public void MediaUrlsStayInsideTheProviderDirectory(string url) =>
        Assert.Equal("INVALID_SOURCE", Assert.Throws<CloudException>(() => WolneLekturySource.CheckedUrl(url, media: true)).Code);

    [Theory]
    [InlineData("https://wolnelektury.pl/media/book/txt/test-book.txt")]
    [InlineData("https://wolnelektury.s3.waw.io.cloud.ovh.net/book/mp3/balzac-komedia-ludzka-bank-nucingena.mp3")]
    public void MediaUrlsAcceptTheSiteAndItsObjectStorage(string url) =>
        Assert.Equal(url, WolneLekturySource.CheckedUrl(url, media: true).AbsoluteUri);

    [Fact]
    public void ApiUrlsStayOnTheMainHost() =>
        Assert.Equal("INVALID_SOURCE", Assert.Throws<CloudException>(() =>
            WolneLekturySource.CheckedUrl("https://wolnelektury.s3.waw.io.cloud.ovh.net/book/x", media: false)).Code);

    [Fact]
    public void NormalizationAcceptsAudioFromObjectStorage()
    {
        var detail = JsonSerializer.Deserialize<WlBookDetail>(
            Detail.Replace("https://wolnelektury.pl/media/book/mp3/", "https://wolnelektury.s3.waw.io.cloud.ovh.net/book/mp3/"))!;
        var book = WolneLekturySource.Normalize("test-book", detail)!;
        Assert.Equal("https://wolnelektury.s3.waw.io.cloud.ovh.net/book/mp3/test-book.mp3", book.Source.Tracks[0].Url);
    }

    [Fact]
    public void NormalizationPreservesTheExistingSourceHashAndShelves()
    {
        var book = WolneLekturySource.Normalize("test-book", JsonSerializer.Deserialize<WlBookDetail>(Detail)!)!;
        Assert.Equal("wl-test-book-4915346c", book.Id);
        Assert.Equal("fe7f17cf613779ba8a686994b899e856b850a45c86ddc0dbb7b5586d74022aeb", book.SourceVersion);
        Assert.Equal(["crime", "novels"], book.Shelves);
    }

    /// <summary>193 fables of a few lines stood among the novels: "przypowieść" holds the word "powieść".</summary>
    [Fact]
    public void AParableIsNotANovel()
    {
        var detail = JsonSerializer.Deserialize<WlBookDetail>(
            Detail.Replace("""[{"name":"powieść kryminalna"}]""", """[{"name":"Bajka"},{"name":"Przypowieść"}]"""))!;
        Assert.Equal(["fairy-tales", "short-stories"], WolneLekturySource.Normalize("test-book", detail)!.Shelves);
    }

    /// <summary>The book of the same name and the poems of a withdrawn collection stay.</summary>
    [Theory]
    [InlineData("bajki-i-przypowiesci-lew-i-zwierzeta", false)]
    [InlineData("keff-snajper-poemat-bez-dedykacji", false)]
    [InlineData("szewczenko-kobziarz", false)]
    [InlineData("tkaczyszyn-dycki-kamien-pelen-pokarmu", false)]
    [InlineData("lew-i-zwierzeta", true)]
    [InlineData("szewczenko-kobziarz-topola", true)]
    public void ABookWhoseRecordingIsNotItsTextStaysOutOfTheCatalog(string slug, bool listed) =>
        Assert.Equal(listed, WolneLekturySource.Normalize(slug, JsonSerializer.Deserialize<WlBookDetail>(Detail)!) is not null);

    [Theory]
    [InlineData("kandyd", "kandyd_001.mp3 kandyd_001.mp3 kandyd_002.mp3", "kandyd_001.mp3 kandyd_002.mp3")]
    [InlineData("wells-wehikul-czasu", "wells-wehikul-czasu_001_epilog.mp3 wells-wehikul-czasu_002_rozdzial-i.mp3 wells-wehikul-czasu_013_rozdzial-xii.mp3",
        "wells-wehikul-czasu_002_rozdzial-i.mp3 wells-wehikul-czasu_013_rozdzial-xii.mp3 wells-wehikul-czasu_001_epilog.mp3")]
    [InlineData("podroze-guliwera", "a.mp3 podroze-guliwera_013_czesc-druga-rozdzial-piaty.mp3 podroze-guliwera_014_czesc-druga-rozdzial-czwarty.mp3 b.mp3",
        "a.mp3 podroze-guliwera_014_czesc-druga-rozdzial-czwarty.mp3 podroze-guliwera_013_czesc-druga-rozdzial-piaty.mp3 b.mp3")]
    [InlineData("ksiega-dzungli", "a.mp3 ksiega-dzungli_005_sziwa-i-konik-polny.mp3 05-rudyard-kipling-ksiega-dzungli-tumai-przyjaciel-sloni.mp3",
        "a.mp3 05-rudyard-kipling-ksiega-dzungli-tumai-przyjaciel-sloni.mp3 ksiega-dzungli_005_sziwa-i-konik-polny.mp3")]
    [InlineData("wells-wehikul-czasu", "wells-wehikul-czasu_001_epilog.mp3 renamed.mp3", "wells-wehikul-czasu_001_epilog.mp3 renamed.mp3")]
    [InlineData("test-book", "b.mp3 a.mp3", "b.mp3 a.mp3")]
    public void NormalizationListsEachTrackOnceInTheOrderOfTheText(string slug, string listed, string expected)
    {
        const string directory = "https://wolnelektury.pl/media/book/mp3/";
        var media = string.Join(',', listed.Split(' ').Select(file => $$"""{"type":"mp3","name":"{{file}}","url":"{{directory}}{{file}}"}"""));
        var detail = Detail.Replace("""{"type":"mp3","name":"Chapter","url":"https://wolnelektury.pl/media/book/mp3/test-book.mp3"}""", media);
        var book = WolneLekturySource.Normalize(slug, JsonSerializer.Deserialize<WlBookDetail>(detail)!)!;
        Assert.Equal(expected.Split(' '), book.Source.Tracks.Select(track => track.Url[directory.Length..]));
        Assert.Equal(expected.Split(' ').Length, book.ChapterCount);
    }

    [LocalDynamoFact]
    public async Task PublishesTheGenerationOnlyWhileTheQueuedJobOwnsItsLease()
    {
        await using var local = new LocalDynamo();
        using var s3 = new AmazonS3Client(new BasicAWSCredentials("test", "test"), RegionEndpoint.EUNorth1);
        using var http = new HttpClient(new Fixtures());
        var jobsTable = await local.Create("jobs", "owner", "job_id");
        var table = await local.Create("catalog", "generation", "id");
        var jobs = new BookRepository(local.Client, jobsTable, TimeProvider.System);
        var worker = new CatalogWorker(new WolneLekturySource(http), local.Client, table, TimeProvider.System);
        var first = await jobs.AdmitCatalog("first", new CatalogAdmission(), restart: false, default);
        var lease = Assert.IsType<BookJob>(await jobs.Claim(first, default));
        await jobs.Heartbeat(lease, default);
        Assert.Equal(1, await worker.Refresh(jobs, lease, (_, _) => Task.CompletedTask, default));
        var old = await Generation();
        Assert.NotEmpty(old);
        var second = await jobs.AdmitCatalog("second", new CatalogAdmission(), restart: false, default);
        var stale = Assert.IsType<BookJob>(await jobs.Claim(second, default));
        await jobs.Change(stale, BookJobStatus.Failed, 10, job => job with { LeaseUntil = 0 }, default);
        await Assert.ThrowsAsync<TransactionCanceledException>(() => worker.Refresh(jobs, stale, (_, _) => Task.CompletedTask, default));
        Assert.Equal(old, await Generation());

        async Task<string> Generation()
        {
            var row = await local.Client.GetItemAsync(new GetItemRequest
            {
                TableName = table, ConsistentRead = true, Key = new() { ["generation"] = new() { S = "control" }, ["id"] = new() { S = "active" } },
            });
            return row.Item["value"].S;
        }
    }

    [Fact]
    public async Task ValidatorsOfGeneratedFilesLeaveOutTheirRequestTimeLastModified()
    {
        const string url = "https://wolnelektury.pl/media/book/epub/test-book.epub";
        var body = new byte[] { 1, 2, 3, 4 };

        using var generated = new HttpClient(new Respond(body, etag: null));
        Assert.Equal(new SourceValidator { Url = url, Etag = "", Modified = "", Bytes = body.Length },
            await new WolneLekturySource(generated).Validator(url, default));

        using var stored = new HttpClient(new Respond(body, etag: "\"kept\""));
        var validator = await new WolneLekturySource(stored).Validator(url, default);
        Assert.Equal("\"kept\"", validator.Etag);
        Assert.NotEmpty(validator.Modified);
    }

    [Fact]
    public async Task GeneratedFilesWithoutAnEtagAreCheckedByLengthNotByTheirRequestTimeLastModified()
    {
        const string url = "https://wolnelektury.pl/media/book/epub/test-book.epub";
        var body = new byte[] { 1, 2, 3, 4 };
        var directory = Directory.CreateTempSubdirectory("wl-download-");
        var count = 0;
        string Path() => System.IO.Path.Combine(directory.FullName, $"{count++}.epub");
        try
        {
            using var generated = new HttpClient(new Respond(body, etag: null));
            var source = new WolneLekturySource(generated);
            var seen = new SourceValidator { Url = url, Etag = "", Modified = "Wed, 23 Dec 2026 15:10:33 GMT", Bytes = body.Length };
            Assert.Equal(body.Length, (await source.Download(url, Path(), 100, seen, default)).Bytes);
            Assert.Equal("SOURCE_CHANGED", (await Assert.ThrowsAsync<CloudException>(() =>
                source.Download(url, Path(), 100, seen with { Bytes = 5 }, default))).Code);

            using var stored = new HttpClient(new Respond(body, etag: "\"new\""));
            Assert.Equal("SOURCE_CHANGED", (await Assert.ThrowsAsync<CloudException>(() =>
                new WolneLekturySource(stored).Download(url, Path(), 100, seen with { Etag = "\"old\"" }, default))).Code);
        }
        finally { directory.Delete(recursive: true); }
    }

    [Fact]
    public async Task MediaDownloadsRetryADroppedConnectionAndAStalledBodyWithoutAWholeFileDeadline()
    {
        const string url = "https://wolnelektury.pl/media/book/mp3/test-book.mp3";
        var body = new byte[] { 1, 2, 3, 4, 5, 6 };
        var directory = Directory.CreateTempSubdirectory("wl-retry-");
        var (idle, step) = (WolneLekturySource.ReadIdle, WolneLekturySource.RetryStep);
        try
        {
            WolneLekturySource.ReadIdle = TimeSpan.FromMilliseconds(200);
            WolneLekturySource.RetryStep = TimeSpan.FromMilliseconds(10);
            var flaky = new Flaky(body, ["drop", "stall"]);
            using var client = new HttpClient(flaky);
            var path = Path.Combine(directory.FullName, "book.mp3");
            var (bytes, _) = await new WolneLekturySource(client).Download(url, path, 100, null, default);
            Assert.Equal(body.Length, bytes);
            Assert.Equal(body, await File.ReadAllBytesAsync(path));
            Assert.Equal(3, flaky.Requests);

            using var dead = new HttpClient(new Flaky(body, ["drop", "drop", "drop"]));
            await Assert.ThrowsAnyAsync<Exception>(() =>
                new WolneLekturySource(dead).Download(url, Path.Combine(directory.FullName, "dead.mp3"), 100, null, default));
            Assert.False(File.Exists(Path.Combine(directory.FullName, "dead.mp3")));
        }
        finally
        {
            (WolneLekturySource.ReadIdle, WolneLekturySource.RetryStep) = (idle, step);
            directory.Delete(recursive: true);
        }
    }

    /// <summary>Fails the first requests as listed ("drop": the body ends early; "stall": the body never sends), then serves the file.</summary>
    private sealed class Flaky(byte[] body, string[] failures) : HttpMessageHandler
    {
        public int Requests { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var failure = Requests < failures.Length ? failures[Requests] : null;
            Requests++;
            HttpContent content = failure switch
            {
                "drop" => new StreamContent(new Failing(body[..2])),
                "stall" => new StreamContent(new Stalling()),
                _ => new ByteArrayContent(body),
            };
            content.Headers.ContentLength = body.Length;
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = content });
        }

        private sealed class Failing(byte[] start) : MemoryStream(start)
        {
            public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
            {
                var read = await base.ReadAsync(buffer, cancellationToken);
                return read > 0 ? read : throw new IOException("Received an unexpected EOF or 0 bytes from the transport stream.");
            }
        }

        private sealed class Stalling : MemoryStream
        {
            public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
            {
                await Task.Delay(Timeout.Infinite, cancellationToken);
                return 0;
            }
        }
    }

    /// <summary>Serves <paramref name="body"/> with Last-Modified set to the time of the request, as the provider does for generated EPUBs.</summary>
    private sealed class Respond(byte[] body, string? etag) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var response = new HttpResponseMessage(HttpStatusCode.OK) { Content = new ByteArrayContent(body) };
            response.Content.Headers.LastModified = DateTimeOffset.UtcNow;
            if (etag is not null) response.Headers.ETag = new System.Net.Http.Headers.EntityTagHeaderValue(etag);
            return Task.FromResult(response);
        }
    }

    private sealed class Fixtures : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var path = request.RequestUri!.AbsolutePath;
            var content = path switch
            {
                "/api/audiobooks/" => """[{"slug":"test-book"}]""",
                "/api/books/test-book/" => Detail,
                _ => "",
            };
            if (request.Method == HttpMethod.Head) Assert.StartsWith("/media/book/", path);
            else Assert.NotEmpty(content);
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(content) });
        }
    }

    [Fact]
    public async Task CatalogWritesRetryThrottledRequestsAndUnprocessedItems()
    {
        var item = new WriteRequest { PutRequest = new PutRequest { Item = new() { ["id"] = new AttributeValue { S = "a" } } } };
        var calls = 0;
        var waits = new List<TimeSpan>();
        await CatalogWorker.WriteAll((pending, _) =>
        {
            calls++;
            if (calls == 1) throw new ProvisionedThroughputExceededException("throttled");
            if (calls == 2) throw new AmazonDynamoDBException("throttled") { ErrorCode = "ThrottlingException" };
            return Task.FromResult(new BatchWriteItemResponse { UnprocessedItems = calls == 3 ? pending : [] });
        }, new() { ["catalog"] = [item] }, (delay, _) => { waits.Add(delay); return Task.CompletedTask; }, CancellationToken.None);
        Assert.Equal(4, calls);
        Assert.Equal([100, 200, 400], waits.Select(wait => wait.TotalMilliseconds));
    }

    [Fact]
    public async Task CatalogWritesStopRetryingOtherErrorsAndEndlessThrottling()
    {
        var item = new Dictionary<string, List<WriteRequest>> { ["catalog"] = [new WriteRequest()] };
        Task Wait(TimeSpan delay, CancellationToken token) => Task.CompletedTask;
        await Assert.ThrowsAsync<AmazonDynamoDBException>(() => CatalogWorker.WriteAll(
            (_, _) => throw new AmazonDynamoDBException("invalid") { ErrorCode = "ValidationException" }, item, Wait, CancellationToken.None));
        var calls = 0;
        await Assert.ThrowsAnyAsync<Exception>(() => CatalogWorker.WriteAll(
            (_, _) => { calls++; throw new ProvisionedThroughputExceededException("throttled"); }, item, Wait, CancellationToken.None));
        Assert.Equal(31, calls);
    }
}
