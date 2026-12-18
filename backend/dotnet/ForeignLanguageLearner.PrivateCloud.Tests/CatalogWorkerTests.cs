using System.Net;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.Runtime;
using Amazon.S3;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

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
        var detail = JsonNode.Parse(Detail.Replace("https://wolnelektury.pl/media/book/mp3/", "https://wolnelektury.s3.waw.io.cloud.ovh.net/book/mp3/"))!.AsObject();
        var book = WolneLekturySource.Normalize("test-book", detail)!;
        Assert.Equal("https://wolnelektury.s3.waw.io.cloud.ovh.net/book/mp3/test-book.mp3", book["source"]!["tracks"]![0]!["url"]!.ToString());
    }

    [Fact]
    public void NormalizationPreservesTheExistingSourceHashAndShelves()
    {
        var book = WolneLekturySource.Normalize("test-book", JsonNode.Parse(Detail)!.AsObject())!;
        Assert.Equal("wl-test-book-4915346c", book["id"]!.ToString());
        Assert.Equal("fe7f17cf613779ba8a686994b899e856b850a45c86ddc0dbb7b5586d74022aeb", book["sourceVersion"]!.ToString());
        Assert.Equal(["crime", "novels"], book["shelves"]!.AsArray().Select(value => value!.ToString()));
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
        var worker = new CatalogWorker(new WolneLekturySource(http), local.Client, table, s3, "unused", TimeProvider.System);
        var first = await jobs.AdmitCatalog("first", new JsonObject(), restart: false, default);
        var lease = Assert.IsType<JsonObject>(await jobs.Claim(first, default));
        await jobs.Heartbeat(lease, default);
        Assert.Equal(1, await worker.Refresh(jobsTable, lease, (_, _) => Task.CompletedTask, default));
        var old = await Generation();
        Assert.NotEmpty(old);
        var second = await jobs.AdmitCatalog("second", new JsonObject(), restart: false, default);
        var stale = Assert.IsType<JsonObject>(await jobs.Claim(second, default));
        await jobs.Change(stale, "failed", 10, new JsonObject { ["lease_until"] = 0 }, default);
        await Assert.ThrowsAsync<TransactionCanceledException>(() => worker.Refresh(jobsTable, stale, (_, _) => Task.CompletedTask, default));
        Assert.Equal(old, await Generation());

        async Task<string> Generation()
        {
            var row = await local.Client.GetItemAsync(new GetItemRequest
            {
                TableName = table, ConsistentRead = true, Key = Attributes(new JsonObject { ["generation"] = "control", ["id"] = "active" }),
            });
            return row.Item["value"].S;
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
