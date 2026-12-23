using System.Text.Json;
using Amazon;
using Amazon.Runtime;
using Amazon.S3;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using ForeignLanguageLearner.Books;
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
        var row = await repository.Create(BookRepository.Owner, key, input, null, default);
        Assert.Equal("ab8241da12b138926a80c9240e7ea361ed6ae7d445e91c5a53ff631f5dfae62c", row.Fingerprint);
        Assert.Equal(BookJson.Serialize(row), BookJson.Serialize(await repository.Create(BookRepository.Owner, key.ToUpperInvariant(), input, null, default)));
        var uploaded = await repository.MarkUploaded(row, "object-version", default);
        var queued = await repository.Queue(uploaded, false, default);
        Assert.Equal(DispatchState.Active, queued.DispatchState);
        Assert.Equal("object-version", queued.InputVersion);
        Assert.Equal("STATE_CHANGED", (await Assert.ThrowsAsync<CloudException>(() => repository.Queue(uploaded, false, default))).Code);
        var page = await repository.Page(BookRepository.Owner, null, default);
        var published = JsonDocument.Parse(BookJson.Serialize(Assert.Single(page.Jobs))).RootElement;
        Assert.False(published.TryGetProperty("input_version", out _));
        Assert.False(published.TryGetProperty("sha256", out _));
        Assert.Equal("queued", published.GetProperty("status").GetString());
    }

    [LocalDynamoFact]
    public async Task CapacityDemandCountsLeasesAndRunnableJobsAndExhaustsSpentAttempts()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("books", "owner", "job_id", recovery: true);
        var repository = new BookRepository(local.Client, table, TimeProvider.System);
        var now = repository.Now;
        var input = JsonSerializer.SerializeToElement(new { title = "Book", language = "pl", size_bytes = 1, sha256 = new string('a', 64) });
        async Task<BookJob> Queued(string key)
        {
            var row = await repository.Create(BookRepository.Owner, key, input, null, default);
            return await repository.Queue(await repository.MarkUploaded(row, "v", default), false, default);
        }
        await repository.Create(BookRepository.Owner, "6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0a01", input, null, default);
        var queued = await Queued("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0a02");
        Assert.NotNull(await repository.Claim(await Queued("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0a03"), default));
        var spent = await repository.Change(await Queued("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0a04"), BookJobStatus.Aligning, 50,
            job => job with { LeaseToken = "old", LeaseUntil = now - 10, Attempts = BookRepository.MaxAttempts }, default);
        Assert.Null(await repository.Claim(spent, default));

        var demand = await BookCapacityController.Demand(repository, now, default);
        Assert.Equal(new CapacityDemand(Runnable: 1, Leased: 1), demand);
        var failed = await repository.Get(spent.JobId, default);
        Assert.Equal(BookJobStatus.Failed, failed.Status);
        Assert.Equal("INFRASTRUCTURE_FAILURE", failed.ErrorCode);
        Assert.Equal(BookJobStatus.Queued, (await repository.Get(queued.JobId, default)).Status);

        var (control, exists) = await repository.LoadControl(default);
        Assert.False(exists);
        Assert.False(control.Paused);
        // An operator pause may create the control item with only these attributes (docs/CLOUD_BOOK_ALIGNMENT.md).
        await local.Client.PutItemAsync(new Amazon.DynamoDBv2.Model.PutItemRequest
        {
            TableName = table, Item = new()
            {
                ["owner"] = new() { S = "control" }, ["job_id"] = new() { S = "book-worker" }, ["paused"] = new() { BOOL = true },
                ["revision"] = new() { N = "1" },
            },
        });
        (control, exists) = await repository.LoadControl(default);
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
        var row = new BookJob
        {
            Owner = "system", JobId = new string('a', 64), Status = BookJobStatus.AwaitingUpload, Progress = 0, Revision = 0, CreatedAt = 0,
            UpdatedAt = 0, Attempts = 0, History = [], Sha256 = new string('b', 64), SizeBytes = 1024,
        };
        var response = await BookFunctions.Upload(s3, "fll-test-bucket", row, TimeProvider.System);
        var uri = new Uri(response.Url);
        Assert.Equal("https", uri.Scheme);
        var query = Uri.UnescapeDataString(uri.Query);
        Assert.Contains("X-Amz-Credential=test-key/", query);
        var signed = query.Split('&').Single(part => part.Contains("X-Amz-SignedHeaders=", StringComparison.Ordinal));
        foreach (var header in new[] { "content-length", "content-type", "x-amz-checksum-sha256", "x-amz-sdk-checksum-algorithm", "x-amz-server-side-encryption" })
            Assert.Contains(header, signed);
        Assert.Equal(
            """{"content-type":"application/zip","x-amz-checksum-sha256":"u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7s=","x-amz-sdk-checksum-algorithm":"SHA256","x-amz-server-side-encryption":"AES256"}""",
            PrivateCloudJson.Serialize(response.Headers));
    }

    [LocalDynamoFact]
    public async Task StaleCatalogRefreshRunsOnceAndThenWaitsForTheInterval()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("books", "owner", "job_id");
        var repository = new BookRepository(local.Client, table, TimeProvider.System);
        Assert.True(await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.FromHours(6), default));
        var queued = await repository.Get(CatalogApi.RefreshId, default);
        Assert.Equal(BookJobKind.CatalogRefresh, queued.Kind);
        Assert.False(await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.FromHours(6), default));
        var finished = await repository.Change(queued, BookJobStatus.Succeeded, 100, null, default);
        Assert.False(await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.FromHours(6), default));
        Assert.True(await CatalogApi.RefreshStaleCatalog(repository, TimeSpan.Zero, default));
        Assert.Equal(BookJobStatus.Queued, (await repository.Get(CatalogApi.RefreshId, default)).Status);
        Assert.True(finished.Revision < (await repository.Get(CatalogApi.RefreshId, default)).Revision);
    }
}
