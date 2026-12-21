using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using Amazon;
using Amazon.DynamoDBv2.Model;
using Amazon.Runtime;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment.Tests;

public sealed class CompletionTests
{
    [LocalDynamoFact]
    public async Task FinalizationIsBoundToTheVersionsAndReleasesAdmissionOnlyOnce()
    {
        await using var local = new LocalDynamo();
        using var s3 = new TestS3(matching: true);
        var (repository, table) = await Fixture(local);
        var completion = new AlignmentCompletion(repository, new AlignmentArtifacts(s3, "test"), TimeProvider.System);
        var worker = Input("""{"job_id":"test","task":{"Containers":[{"ExitCode":0}]}}""");
        var result = await completion.Complete(worker, default);
        Assert.Equal("succeeded_with_review", result.Status);
        Assert.Equal("succeeded_with_review", (await completion.Complete(worker, default)).Status);
        var stored = (await repository.Get("test", default))!;
        Assert.True(stored.AdmissionReleased);
        Assert.True(stored.CleanupPending);
        Assert.Equal(0, await ActiveCount(local, table));
    }

    [LocalDynamoFact]
    public async Task WrongArtifactChecksumCannotPublishAndReleasesAdmission()
    {
        await using var local = new LocalDynamo();
        using var s3 = new TestS3(matching: false);
        var (repository, table) = await Fixture(local);
        var completion = new AlignmentCompletion(repository, new AlignmentArtifacts(s3, "test"), TimeProvider.System);
        var result = await completion.Complete(Input("""{"job_id":"test","worker_exit_code":0}"""), default);
        Assert.Equal("failed", result.Status);
        Assert.Equal("INFRASTRUCTURE_FAILURE", result.ErrorCode);
        Assert.Null((await repository.Get("test", default))!.Artifacts);
        Assert.Equal(0, await ActiveCount(local, table));
    }

    [LocalDynamoFact]
    public async Task CancelledJobSuppressesTheWorkerResult()
    {
        await using var local = new LocalDynamo();
        using var s3 = new TestS3(matching: true);
        var (repository, table) = await Fixture(local);
        var original = (await repository.Get("test", default))!;
        await repository.RequestCancel(original, 1793491200, default);
        var complete = new AlignmentCompletion(repository, new AlignmentArtifacts(s3, "test"), TimeProvider.System);
        Assert.Equal("cancelled", (await complete.Complete(Input("""{"job_id":"test","worker_exit_code":0}"""), default)).Status);
        Assert.Equal(0, s3.ManifestReads);
        Assert.Equal(0, await ActiveCount(local, table));
    }

    private static async Task<(AlignmentRepository Repository, string Table)> Fixture(LocalDynamo local)
    {
        var table = await local.Create("jobs", "pk", "sk");
        await local.Client.PutItemAsync(table, Item(new { pk = "COUNTER#ACTIVE", sk = "VALUE", count = 1 }, CloudJsonOptions.Wire));
        await local.Client.PutItemAsync(table, Item(new
        {
            pk = "JOB#test", sk = "METADATA", job_id = "test", status = "running", revision = 3,
            schema_version = 1, access_token_hash = Digest, created_at = 1, updated_at = 1, upload_expires_at = 1,
            delete_after = 1793491200, allow_untimed_words = false, expected_audio_bytes = 20, expected_text_bytes = 6,
            multipart_upload_id = "upload", audio_key = "jobs/test/input/audio.wav", text_key = "jobs/test/input/transcript.txt",
            execution_name = "alignment-test",
            profile_id = "base-guided-v1", language = "pl", audio_version_id = "audio", text_version_id = "text",
            expected_audio_sha256 = Digest, expected_text_sha256 = Digest,
            manifest_key = "jobs/test/attempt/1/manifest.json", manifest_version_id = "manifest",
            admission_released = false,
        }, CloudJsonOptions.Wire));
        return (new AlignmentRepository(local.Client, table), table);
    }

    /// <summary>The finalizer input as the Lambda runtime delivers it.</summary>
    private static AlignmentCompletionInput Input(string json) => JsonSerializer.Deserialize<AlignmentCompletionInput>(json)!;

    private static async Task<long> ActiveCount(LocalDynamo local, string table)
    {
        var value = await local.Client.GetItemAsync(new GetItemRequest
        {
            TableName = table, ConsistentRead = true, Key = Item(new CounterKey("COUNTER#ACTIVE", "VALUE"), CloudJsonOptions.Wire),
        });
        return Item<ActiveCounter>(value.Item, CloudJsonOptions.Wire).Count;
    }

    private static readonly string Digest = new('a', 64);

    private sealed record CounterKey([property: JsonPropertyName("pk")] string Pk, [property: JsonPropertyName("sk")] string Sk);

    private sealed record ActiveCounter([property: JsonPropertyName("count")] long Count);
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
