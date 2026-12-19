using Amazon;
using Amazon.Runtime;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Aws;
using ForeignLanguageLearner.Exams.Packages;
using ForeignLanguageLearner.Tests;
using System.Net;
using System.Security.Cryptography;
using System.Text.Json.Nodes;
using Xunit;

public sealed class CloudPublicationTests
{
    [LocalDynamoFact]
    public async Task PublicationUsesPinnedObjectsAndAtomicCatalogVisibilityAndReceipt()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("exams", "pk", "sk");
        using var s3 = new FixtureS3();
        var package = ImportPackage.Load(Path.Combine(AppContext.BaseDirectory, "Fixtures", "package"));
        var admin = new CloudPublication(local.Client, s3, table, "fixture-bucket");
        var tx = Guid.NewGuid().ToString();
        await Assert.ThrowsAsync<ExamException>(() => admin.Publish("operator", package, tx, new string('0', 64), default));
        Assert.Empty(s3.Objects);
        var receipt = await admin.Publish("operator", package, tx, package.ManifestDigest, default);
        Assert.False(receipt["content_unchanged"]!.GetValue<bool>());
        var store = new DynamoExamStore(local.Client, s3, table, "fixture-bucket");
        Assert.Empty(await store.GetActiveCatalog(default));
        Assert.True(JsonNode.DeepEquals(receipt, await admin.Publish("operator", package, tx, package.ManifestDigest, default)));
        Assert.True((await admin.Publish("operator", package, Guid.NewGuid().ToString(), package.ManifestDigest, default))["content_unchanged"]!.GetValue<bool>());
        Assert.Equal(package.Artifacts.Count() + 1, s3.Objects.Count);
        await admin.SetActive(package.ExamId, true, default);
        Assert.Single(await store.GetActiveCatalog(default));
        var service = new ExamApplicationService(store, TimeProvider.System);
        var exam = await service.StudentPackage(package.ExamId, null);
        Assert.Equal(2, exam["exam"]!["sources"]!.AsArray().Count);
        Assert.Equal("EXAM_SOURCE_NOT_FOUND", (await Assert.ThrowsAsync<ExamException>(() => service.PublicDownload(package.ExamId, package.Revision, "keys"))).Code);
        await admin.SetActive(package.ExamId, false, default);
        Assert.Empty(await store.GetActiveCatalog(default));
    }
}

internal sealed class FixtureS3() : AmazonS3Client(new BasicAWSCredentials("fixture", "fixture"), RegionEndpoint.EUNorth1), IAmazonS3
{
    public System.Collections.Concurrent.ConcurrentDictionary<string, (byte[] Content, string Version)> Objects { get; } = new();
    public System.Collections.Concurrent.ConcurrentBag<string> PresignedKeys { get; } = [];
    private int copies;
    public int Copies => copies;

    public override Task<CopyObjectResponse> CopyObjectAsync(CopyObjectRequest request, CancellationToken cancellationToken = default)
    {
        Assert.Equal(ServerSideEncryptionMethod.AES256, request.ServerSideEncryptionMethod);
        var (content, _) = Objects[request.SourceKey];
        if (Objects.ContainsKey(request.DestinationKey)) Assert.Equal(content, Objects[request.DestinationKey].Content);
        else Objects.TryAdd(request.DestinationKey, (content, Guid.NewGuid().ToString()));
        Interlocked.Increment(ref copies);
        return Task.FromResult(new CopyObjectResponse { VersionId = Objects[request.DestinationKey].Version });
    }

    public override async Task<PutObjectResponse> PutObjectAsync(PutObjectRequest request, CancellationToken cancellationToken = default)
    {
        Assert.Equal("*", request.IfNoneMatch);
        Assert.Equal(ServerSideEncryptionMethod.AES256, request.ServerSideEncryptionMethod);
        if (Objects.ContainsKey(request.Key)) throw new AmazonS3Exception("Exists") { StatusCode = HttpStatusCode.PreconditionFailed };
        using var memory = new MemoryStream();
        await request.InputStream.CopyToAsync(memory, cancellationToken);
        var content = memory.ToArray();
        Assert.Equal(Convert.ToBase64String(SHA256.HashData(content)), request.ChecksumSHA256);
        var version = Guid.NewGuid().ToString();
        if (!Objects.TryAdd(request.Key, (content, version))) throw new AmazonS3Exception("Exists") { StatusCode = HttpStatusCode.PreconditionFailed };
        return new PutObjectResponse { VersionId = version };
    }

    public override Task<GetObjectMetadataResponse> GetObjectMetadataAsync(GetObjectMetadataRequest request, CancellationToken cancellationToken = default)
    {
        var (content, version) = Objects[request.Key];
        if (request.VersionId is not null) Assert.Equal(version, request.VersionId);
        return Task.FromResult(new GetObjectMetadataResponse
        {
            ContentLength = content.LongLength, VersionId = version, ChecksumSHA256 = Convert.ToBase64String(SHA256.HashData(content)),
        });
    }

    public override Task<GetObjectResponse> GetObjectAsync(GetObjectRequest request, CancellationToken cancellationToken = default)
    {
        var (content, version) = Objects[request.Key];
        Assert.Equal(version, request.VersionId);
        return Task.FromResult(new GetObjectResponse { ResponseStream = new MemoryStream(content) });
    }

    Task<string> IAmazonS3.GetPreSignedURLAsync(GetPreSignedUrlRequest request)
    {
        if (request.VersionId is not null) Assert.Equal(Objects[request.Key].Version, request.VersionId);
        PresignedKeys.Add(request.Key);
        Assert.DoesNotContain("keys.bin", request.Key);
        return Task.FromResult("https://example.test/pinned");
    }
}
