using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.DynamoDBv2.Model;
using Amazon.Runtime;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Tests;
using Xunit;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment.Tests;

public sealed class CompletionTests
{
    [LocalDynamoFact]
    public async Task PaidFinalizationIsBoundToTheVersionsAndChargesOnlyOnce()
    {
        await using var local = new LocalDynamo();
        using var s3 = new TestS3(matching: true);
        var (repository, usage) = await PaidFixture(local);
        var completion = new AlignmentCompletion(repository, new AlignmentArtifacts(s3, "test"), TimeProvider.System);
        using var worker = JsonDocument.Parse("""{"job_id":"test","task":{"Containers":[{"ExitCode":0}]}}""");
        var result = await completion.Complete(worker.RootElement, default);
        Assert.Equal("succeeded_with_review", result.Text("status"));
        Assert.Equal("succeeded_with_review", (await completion.Complete(worker.RootElement, default)).Text("status"));
        var stored = (await repository.Get("test", default))!;
        Assert.True(stored["paid_settled"]!.GetValue<bool>());
        Assert.True(stored["cleanup_pending"]!.GetValue<bool>());
        Assert.Equal(0, await Counter(local, usage, "active:global"));
        Assert.Equal(1, await Counter(local, usage, "quota"));
    }

    [LocalDynamoFact]
    public async Task WrongArtifactChecksumCannotPublishAndRefundsTheReservation()
    {
        await using var local = new LocalDynamo();
        using var s3 = new TestS3(matching: false);
        var (repository, usage) = await PaidFixture(local);
        var completion = new AlignmentCompletion(repository, new AlignmentArtifacts(s3, "test"), TimeProvider.System);
        using var worker = JsonDocument.Parse("""{"job_id":"test","worker_exit_code":0}""");
        var result = await completion.Complete(worker.RootElement, default);
        Assert.Equal("failed", result.Text("status"));
        Assert.Equal("INFRASTRUCTURE_FAILURE", result.Text("error_code"));
        Assert.Null((await repository.Get("test", default))!["artifacts"]);
        Assert.Equal(0, await Counter(local, usage, "quota"));
    }

    [LocalDynamoFact]
    public async Task CancelledJobSuppressesTheWorkerResult()
    {
        await using var local = new LocalDynamo();
        using var s3 = new TestS3(matching: true);
        var (repository, usage) = await PaidFixture(local);
        var original = (await repository.Get("test", default))!;
        await repository.RequestCancel(original, 1793491200, default);
        var complete = new AlignmentCompletion(repository, new AlignmentArtifacts(s3, "test"), TimeProvider.System);
        using var source = JsonDocument.Parse("""{"job_id":"test","worker_exit_code":0}""");
        Assert.Equal("cancelled", (await complete.Complete(source.RootElement, default)).Text("status"));
        Assert.Equal(0, s3.ManifestReads);
        Assert.Equal(0, await Counter(local, usage, "quota"));
    }

    private static async Task<(AlignmentRepository Repository, string Usage)> PaidFixture(LocalDynamo local)
    {
        var table = await local.Create("jobs", "pk", "sk");
        var accounts = await local.Create("accounts", "user_id");
        var usage = await local.Create("usage", "counter_id");
        await local.Client.PutItemAsync(accounts, Attributes(new JsonObject { ["user_id"] = "alice", ["state"] = "active" }));
        foreach (var counter in new[] { "active:global", "active:alice", "quota" })
            await local.Client.PutItemAsync(usage, Attributes(new JsonObject { ["counter_id"] = counter, ["value"] = 1 }));
        await local.Client.PutItemAsync(table, Attributes(new JsonObject { ["pk"] = "COUNTER#ACTIVE", ["sk"] = "VALUE", ["count"] = 1 }));
        await local.Client.PutItemAsync(table, Attributes(new JsonObject
        {
            ["pk"] = "JOB#test", ["sk"] = "METADATA", ["job_id"] = "test", ["status"] = "running", ["revision"] = 3,
            ["profile_id"] = "base-guided-v1", ["language"] = "pl", ["audio_version_id"] = "audio", ["text_version_id"] = "text",
            ["expected_audio_sha256"] = Digest, ["expected_text_sha256"] = Digest,
            ["manifest_key"] = "jobs/test/attempt/1/manifest.json", ["manifest_version_id"] = "manifest",
            ["admission_released"] = false, ["paid_settled"] = false, ["owner_user_id"] = "alice",
            ["paid_reservation"] = new JsonObject { ["release_keys"] = new JsonArray("active:global", "active:alice"), ["quota_key"] = "quota" },
        }));
        return (new AlignmentRepository(local.Client, table, accounts, usage), usage);
    }

    private static async Task<long> Counter(LocalDynamo local, string table, string id)
    {
        var value = await local.Client.GetItemAsync(new GetItemRequest
        {
            TableName = table, ConsistentRead = true, Key = Attributes(new JsonObject { ["counter_id"] = id }),
        });
        return Row(value.Item).Number("value");
    }

    private static readonly string Digest = new('a', 64);
    private sealed class TestS3(bool matching) : AmazonS3Client(new BasicAWSCredentials("test", "test"), RegionEndpoint.EUNorth1)
    {
        public int ManifestReads { get; private set; }

        public override Task<GetObjectResponse> GetObjectAsync(GetObjectRequest request, CancellationToken cancellationToken = default)
        {
            ManifestReads++;
            var manifest = new JsonObject
            {
                ["schema_version"] = 1, ["job_id"] = "test", ["attempt"] = 1, ["image_digest"] = "test-image",
                ["profile_id"] = "base-guided-v1", ["language"] = "pl", ["requires_review"] = true, ["counts"] = new JsonObject { ["words"] = 1 },
                ["inputs"] = new JsonObject { ["audio"] = Input("audio"), ["text"] = Input("text") },
                ["artifacts"] = new JsonObject(new[] { "srt", "vtt", "json" }.Select(name => KeyValuePair.Create<string, JsonNode?>(name,
                    new JsonObject { ["key"] = $"jobs/test/attempt/1/result.{name}", ["version_id"] = "v1", ["size_bytes"] = 8, ["sha256"] = Digest }))),
            };
            var bytes = Encoding.UTF8.GetBytes(manifest.ToJsonString());
            return Task.FromResult(new GetObjectResponse { ResponseStream = new MemoryStream(bytes), ContentLength = bytes.Length, VersionId = request.VersionId });
        }

        public override Task<GetObjectMetadataResponse> GetObjectMetadataAsync(GetObjectMetadataRequest request, CancellationToken cancellationToken = default) =>
            Task.FromResult(new GetObjectMetadataResponse
            {
                ContentLength = 8, VersionId = request.VersionId, ChecksumSHA256 = matching ? Convert.ToBase64String(Convert.FromHexString(Digest)) : "wrong",
            });

        private static JsonObject Input(string version) => new() { ["version_id"] = version, ["sha256"] = Digest };
    }
}
