using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.Runtime;
using Amazon.S3;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class BookRepositoryTests
{
    [LocalDynamoFact]
    public async Task BookUploadKeepsTheRequestDigestAndQueuesThePinnedVersionOnce()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("books", "owner", "job_id");
        var repository = new BookRepository(local.Client, table, TimeProvider.System);
        const string key = "34964dea-8646-463f-abc1-94d3431ebcb0";
        var input = JsonSerializer.SerializeToElement(new { title = " Łódź ", language = "pl", size_bytes = 123, sha256 = new string('a', 64) });
        var row = await repository.Create(key, input, default);
        Assert.Equal("ab8241da12b138926a80c9240e7ea361ed6ae7d445e91c5a53ff631f5dfae62c", row["fingerprint"]!.ToString());
        Assert.True(JsonNode.DeepEquals(row, await repository.Create(key.ToUpperInvariant(), input, default)));
        var uploaded = await repository.Change(row, "uploaded", 0, new JsonObject { ["input_version"] = "object-version" }, default);
        var queued = await repository.Change(uploaded, "queued", 5, null, default);
        Assert.Equal("active", queued["dispatch_state"]!.ToString());
        Assert.Equal("object-version", queued["input_version"]!.ToString());
        Assert.Equal("STATE_CHANGED", (await Assert.ThrowsAsync<CloudException>(() => repository.Change(uploaded, "queued", 5, null, default))).Code);
        var page = await repository.Page(null, default);
        var published = Assert.Single(page["jobs"]!.AsArray());
        Assert.Null(published!["input_version"]);
        Assert.Null(published["sha256"]);
        Assert.Equal("queued", published["status"]!.ToString());
    }

    [LocalDynamoFact]
    public async Task CapacityDemandCountsLeasesAndRunnableJobsAndExhaustsSpentAttempts()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("books", "owner", "job_id", recovery: true);
        var repository = new BookRepository(local.Client, table, TimeProvider.System);
        var now = repository.Now;
        var input = JsonSerializer.SerializeToElement(new { title = "Book", language = "pl", size_bytes = 1, sha256 = new string('a', 64) });
        async Task<JsonObject> Queued(string key)
        {
            var row = await repository.Create(key, input, default);
            return await repository.Change(await repository.Change(row, "uploaded", 0, new JsonObject { ["input_version"] = "v" }, default),
                "queued", 5, null, default);
        }
        await repository.Create("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0a01", input, default);
        var queued = await Queued("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0a02");
        Assert.NotNull(await repository.Claim(await Queued("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0a03"), default));
        var spent = await repository.Change(await Queued("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0a04"), "aligning", 50,
            new JsonObject { ["lease_token"] = "old", ["lease_until"] = now - 10, ["attempts"] = BookRepository.MaxAttempts }, default);
        Assert.Null(await repository.Claim(spent, default));

        var demand = await BookCapacityController.Demand(repository, now, default);
        Assert.Equal(new CapacityDemand(Runnable: 1, Leased: 1), demand);
        var failed = await repository.Get(spent.Text("job_id"), default);
        Assert.Equal("failed", failed["status"]!.ToString());
        Assert.Equal("INFRASTRUCTURE_FAILURE", failed["error_code"]!.ToString());
        Assert.Equal("queued", (await repository.Get(queued.Text("job_id"), default))["status"]!.ToString());

        var (control, exists) = await BookCapacityController.Load(local.Client, table, default);
        Assert.False(exists);
        Assert.False(control.Paused);
        await local.Client.PutItemAsync(new Amazon.DynamoDBv2.Model.PutItemRequest
        {
            TableName = table, Item = CloudDynamo.Attributes(new JsonObject
            {
                ["owner"] = BookCapacityController.ControlOwner, ["job_id"] = BookCapacityController.ControlId, ["paused"] = true, ["revision"] = 1,
            }),
        });
        (control, exists) = await BookCapacityController.Load(local.Client, table, default);
        Assert.True(exists);
        Assert.Equal(CapacityControl.Initial with { Paused = true, Revision = 1 }, control);
    }

    [Fact]
    public async Task UploadSignatureBindsSizeChecksumAndEncryption()
    {
        using var s3 = new AmazonS3Client(new AmazonS3Config
        {
            RegionEndpoint = RegionEndpoint.EUNorth1,
            DefaultAWSCredentials = new BasicAWSCredentials("test-key", "test-secret"),
        });
        var row = new JsonObject
        {
            ["owner"] = "system", ["job_id"] = new string('a', 64), ["status"] = "awaiting_upload",
            ["sha256"] = new string('b', 64), ["size_bytes"] = 1024,
        };
        var response = await BookFunctions.Upload(s3, "fll-test-bucket", row, TimeProvider.System);
        var uri = new Uri(response["url"]!.ToString());
        Assert.Equal("https", uri.Scheme);
        var query = Uri.UnescapeDataString(uri.Query);
        Assert.Contains("X-Amz-Credential=test-key/", query);
        var signed = query.Split('&').Single(part => part.Contains("X-Amz-SignedHeaders=", StringComparison.Ordinal));
        foreach (var header in new[] { "content-length", "content-type", "x-amz-checksum-sha256", "x-amz-sdk-checksum-algorithm", "x-amz-server-side-encryption" })
            Assert.Contains(header, signed);
        Assert.Equal("application/zip", response["headers"]!["content-type"]!.ToString());
        Assert.Equal("AES256", response["headers"]!["x-amz-server-side-encryption"]!.ToString());
    }

    [LocalDynamoFact]
    public async Task StaleCatalogRefreshRunsOnceAndThenWaitsForTheInterval()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("books", "owner", "job_id");
        var repository = new BookRepository(local.Client, table, TimeProvider.System);
        Assert.True(await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.FromHours(6), default));
        var queued = await repository.Get(CatalogApi.RefreshId, default);
        Assert.Equal("catalog_refresh", queued["kind"]!.ToString());
        Assert.False(await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.FromHours(6), default));
        var finished = await repository.Change(queued, "succeeded", 100, null, default);
        Assert.False(await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.FromHours(6), default));
        Assert.True(await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.Zero, default));
        Assert.Equal("queued", (await repository.Get(CatalogApi.RefreshId, default))["status"]!.ToString());
        Assert.True(finished.Number("revision") < (await repository.Get(CatalogApi.RefreshId, default)).Number("revision"));
    }
}
