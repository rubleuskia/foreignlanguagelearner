using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon;
using Amazon.ECS;
using Amazon.Runtime;
using Amazon.S3;
using Amazon.S3.Model;
using Amazon.StepFunctions;
using Amazon.StepFunctions.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment.Tests;

public sealed class AdmissionTests
{
    private const string Machine = "arn:aws:states:eu-north-1:111111111111:stateMachine:workflow:1";
    private static readonly string Token = Convert.ToBase64String(new byte[32]).TrimEnd('=');
    private static readonly string Digest = new('a', 64);

    [LocalDynamoFact]
    public async Task PaidJobsAreOwnedAndAdmissionIsReservedOnceThenRefundedOnExpiry()
    {
        await using var local = new LocalDynamo();
        using var s3 = new Uploads();
        using var step = new WorkflowClient();
        using var ecs = new AmazonECSClient(new BasicAWSCredentials("test", "test"), RegionEndpoint.EUNorth1);
        var table = await local.Create("jobs", "pk", "sk");
        var accounts = await local.Create("accounts", "user_id");
        var subscriptions = await local.Create("subscriptions", "chain_key");
        var usage = await local.Create("usage", "counter_id");
        var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        await local.Client.PutItemAsync(accounts, Item(new { user_id = "alice", state = "active", chain_ids = new[] { "chain" } }, CloudJsonOptions.Wire));
        await local.Client.PutItemAsync(accounts, Item(new { user_id = "bob", state = "active" }, CloudJsonOptions.Wire));
        await local.Client.PutItemAsync(subscriptions, Item(new
        {
            chain_key = "Sandbox#chain", user_id = "alice", status = "subscribed", product_id = "example",
            verified_at = now, access_expires_at = now + 3600, revision = 1,
        }, CloudJsonOptions.Wire));
        var policy = new CloudPolicy("v1", new Dictionary<string, ProductAllowance> { ["example"] = new(0, 1) },
            20, 2, 1, 10, "gpt-5-nano", 64, false, true);
        var owner = Access("alice");
        var repo = new AlignmentRepository(local.Client, table, accounts, usage);
        var api = new AlignmentApi(repo, new AlignmentArtifacts(s3, "test"), new AlignmentWorkflow(step, ecs, Machine, "test"),
            Machine, acceptsWork: true, pilot: false, TimeProvider.System);
        var key = Guid.NewGuid().ToString();
        var created = await api.Handle(Request(key), "POST /v2/alignments", "alice", owner, default);
        var id = Assert.IsType<AlignmentCreateResponse>(created.Body).JobId;
        Assert.Equal(201, created.Status);
        Assert.Equal(200, (await api.Handle(Request(key), "POST /v2/alignments", "alice", owner, default)).Status);
        Assert.Equal(1, s3.Starts);
        Assert.Equal("NOT_FOUND", (await Assert.ThrowsAsync<AlignmentError>(() => api.Handle(Request(key, id), "GET /v2/alignments/{id}", "bob", Access("bob"), default))).Code);
        var capped = await Assert.ThrowsAsync<CloudException>(() => api.Handle(Request(Guid.NewGuid().ToString()), "POST /v2/alignments", "alice", owner, default));
        Assert.Equal("ADMISSION_LIMIT", capped.Code);
        var job = (await repo.Get(id, default))!;
        var reservation = job.PaidReservation!;
        Assert.Equal(1, await Value(reservation.QuotaKey));
        var expired = await repo.Expire(job, now + 86401, default);
        Assert.Equal(JobStatus.Expired, expired.Status);
        Assert.Equal(JobStatus.Expired, (await repo.Expire(expired, now + 86402, default)).Status);
        Assert.Equal(0, await Value(reservation.QuotaKey));

        PaidAlignmentAccess Access(string subject) => new(local.Client, accounts, subscriptions, usage, "Sandbox", policy, subject);

        CloudRequest Request(string idem, string? job = null) => new(JsonSerializer.SerializeToElement(new
        {
            headers = new Dictionary<string, string> { ["Idempotency-Key"] = idem },
            pathParameters = new { id = job },
            body = $$$"""{"language":"pl","profile_id":"base-guided-v1","allow_untimed_words":false,"audio":{"size_bytes":20,"extension":"wav","sha256":"{{{Digest}}}"},"text":{"size_bytes":6,"sha256":"{{{Digest}}}"}}""",
        }));

        async Task<long> Value(string counter)
        {
            var value = await local.Client.GetItemAsync(usage, Item(new UsageCounterKey(counter), CloudJsonOptions.Wire), consistentRead: true);
            return Item<UsageCounter>(value.Item, CloudJsonOptions.Wire).Value;
        }
    }

    [LocalDynamoFact]
    public async Task CapabilityReplaysAndCompletedUploadsPinTheInputsToTheWorkflow()
    {
        await using var local = new LocalDynamo();
        using var s3 = new Uploads();
        using var step = new WorkflowClient();
        using var ecs = new AmazonECSClient(new BasicAWSCredentials("test", "test"), RegionEndpoint.EUNorth1);
        var table = await local.Create("jobs", "pk", "sk");
        var repo = new AlignmentRepository(local.Client, table, null, null);
        var api = new AlignmentApi(repo, new AlignmentArtifacts(s3, "test"), new AlignmentWorkflow(step, ecs, Machine, "test"),
            Machine, acceptsWork: true, pilot: false, TimeProvider.System);
        var body = new AlignmentCreateRequest
        {
            Language = "pl", ProfileId = "base-guided-v1", AllowUntimedWords = false,
            Audio = new DeclaredAudio { SizeBytes = 20, Extension = "wav", Sha256 = Digest },
            Text = new DeclaredText { SizeBytes = 6, Sha256 = Digest },
        };
        var idem = Guid.NewGuid().ToString("D");
        var (status, response) = await Call("POST /v1/alignments", body: JsonSerializer.Serialize(body), key: idem);
        Assert.Equal(201, status);
        var created = Assert.IsType<AlignmentCreateResponse>(response);
        Assert.Equal(1, created.PartCount);
        Assert.Equal(Convert.ToBase64String(Convert.FromHexString(Digest)), created.TextUpload!.Headers.ChecksumSha256);
        var id = created.JobId;
        var retry = await Call("POST /v1/alignments", body: JsonSerializer.Serialize(body), key: idem);
        Assert.Equal(200, retry.Status);
        Assert.Equal(id, Assert.IsType<AlignmentCreateResponse>(retry.Body).JobId);
        Assert.Equal(1, s3.Starts);
        var changed = JsonSerializer.Serialize(body with { AllowUntimedWords = true });
        var conflict = await Assert.ThrowsAsync<AlignmentError>(() => Call("POST /v1/alignments", body: changed, key: idem));
        Assert.Equal("IDEMPOTENCY_CONFLICT", conflict.Code);
        Assert.Equal(404, (await Assert.ThrowsAsync<AlignmentError>(() =>
            Call("GET /v1/alignments/{id}", id, token: Token.Replace('A', 'B')[..42] + "A"))).Status);
        await Call("POST /v1/alignments/{id}/complete-upload", id, """{"parts":[{"part_number":1,"etag":"fixture"}]}""");
        Assert.True(Assert.IsType<UploadStatusResponse>((await Call("POST /v1/alignments/{id}/complete-upload", id)).Body).UploadComplete);
        var launched = await Call("POST /v1/alignments/{id}/start", id);
        Assert.Equal(202, launched.Status);
        Assert.Equal(JobStatus.Starting, Assert.IsType<JobStatusResponse>(launched.Body).Status);
        var declared = JsonSerializer.Deserialize<AlignmentExecutionInput>(step.Request!.Input)!;
        Assert.Equal("audio-v1", declared.Audio!.VersionId);
        Assert.Equal("text-v1", declared.Text!.VersionId);
        Assert.Equal(20, declared.Audio.SizeBytes);

        async Task<(int Status, AlignmentResponse Body)> Call(string route, string? job = null, string? body = null, string? key = null, string? token = null)
        {
            var (status, response) = await api.Handle(new CloudRequest(JsonSerializer.SerializeToElement(new
            {
                pathParameters = new { id = job }, body,
                headers = new Dictionary<string, string?> { ["Authorization"] = $"Bearer {token ?? Token}", ["Idempotency-Key"] = key },
            })), route, null, null, default);
            return (status, response);
        }
    }

    [LocalDynamoFact]
    public async Task WorkerClaimIsExclusiveAndTheInputChecksumIsEnforced()
    {
        await using var local = new LocalDynamo();
        using var s3 = new Uploads();
        var table = await local.Create("jobs", "pk", "sk");
        var repo = new AlignmentRepository(local.Client, table, null, null);
        var id = Guid.NewGuid().ToString();
        await local.Client.PutItemAsync(table, Item(new { pk = $"JOB#{id}", sk = "METADATA", job_id = id, status = "starting", revision = 1 },
            CloudJsonOptions.Wire));
        var directory = Directory.CreateTempSubdirectory("fll-worker-test-");
        try
        {
            Assert.True(await repo.ClaimWorker(id, "task", 1, default));
            var storage = new AlignmentArtifacts(s3, "fixture");
            var duplicate = await new AlignmentAttempt(repo, storage, directory.FullName, "image", false, TimeProvider.System)
                .Run(AlignmentAttempt.ParseInput($$"""{"job_id":"{{id}}","schema_version":1,"profile_id":"base-guided-v1"}"""),
                    _ => Task.FromResult("duplicate"), default, default);
            Assert.Equal(75, duplicate);
            Assert.Equal(0, s3.Downloads);
            var input = new ExecutionFile { Key = "fixture", VersionId = "v1", SizeBytes = 9, Sha256 = Digest };
            var target = Path.Combine(directory.FullName, "input");
            Assert.Equal("CHECKSUM_MISMATCH", (await Assert.ThrowsAsync<WorkerError>(() => storage.Download(input, target, 100, default))).Message);
            input = input with { Sha256 = Convert.ToHexStringLower(SHA256.HashData("alignment"u8)) };
            await storage.Download(input, target, 100, default);
            Assert.Equal("alignment", await File.ReadAllTextAsync(target));
        }
        finally { directory.Delete(recursive: true); }
    }

    [Theory]
    [InlineData(0, "60", 3600, "INVALID_AUDIO")]
    [InlineData(1, "3600.001", 3600, "DURATION_LIMIT")]
    [InlineData(1, "300.001", 300, "DURATION_LIMIT")]
    [InlineData(1, "300", 300, null)]
    public void WorkerHandlesCoverArtAndChecksTheMeasuredDuration(int attached, string duration, int limit, string? code)
    {
        var probe = $$$"""{"streams":[{"codec_type":"audio","codec_name":"mp3"},{"codec_type":"video","disposition":{"attached_pic":{{{attached}}}}}],"format":{"duration":"{{{duration}}}"}}""";
        if (code is null) Assert.Equal(limit, AlignmentAttempt.ValidateProbe(probe, limit));
        else Assert.Equal(code, Assert.Throws<WorkerError>(() => AlignmentAttempt.ValidateProbe(probe, limit)).Message);
    }

    private sealed record UsageCounterKey([property: JsonPropertyName("counter_id")] string CounterId);

    private sealed record UsageCounter([property: JsonPropertyName("value")] long Value);

    private sealed class Uploads() : AmazonS3Client(new AmazonS3Config
    {
        DefaultAWSCredentials = new BasicAWSCredentials("test", "test"), RegionEndpoint = RegionEndpoint.EUNorth1,
    })
    {
        public int Starts { get; private set; }
        public int Downloads { get; private set; }

        public override Task<InitiateMultipartUploadResponse> InitiateMultipartUploadAsync(InitiateMultipartUploadRequest request,
            CancellationToken cancellationToken = default)
        {
            Starts++;
            return Task.FromResult(new InitiateMultipartUploadResponse { UploadId = "test-upload" });
        }

        public override Task<ListPartsResponse> ListPartsAsync(ListPartsRequest request, CancellationToken cancellationToken = default) =>
            Task.FromResult(new ListPartsResponse { Parts = [new PartDetail { PartNumber = 1, ETag = "fixture", Size = 20 }] });

        public override Task<AbortMultipartUploadResponse> AbortMultipartUploadAsync(AbortMultipartUploadRequest request,
            CancellationToken cancellationToken = default) => Task.FromResult(new AbortMultipartUploadResponse());

        public override Task<CompleteMultipartUploadResponse> CompleteMultipartUploadAsync(CompleteMultipartUploadRequest request,
            CancellationToken cancellationToken = default) => Task.FromResult(new CompleteMultipartUploadResponse { VersionId = "audio-v1" });

        public override Task<GetObjectMetadataResponse> GetObjectMetadataAsync(GetObjectMetadataRequest request,
            CancellationToken cancellationToken = default) => Task.FromResult(request.Key.EndsWith(".txt", StringComparison.Ordinal)
                ? new GetObjectMetadataResponse { VersionId = "text-v1", ContentLength = 6 }
                : new GetObjectMetadataResponse { VersionId = "audio-v1", ContentLength = 20 });

        public override Task<GetObjectResponse> GetObjectAsync(GetObjectRequest request, CancellationToken cancellationToken = default)
        {
            Downloads++;
            return Task.FromResult(new GetObjectResponse
            {
                VersionId = request.VersionId, ContentLength = 9, ResponseStream = new MemoryStream(Encoding.UTF8.GetBytes("alignment")),
            });
        }
    }

    private sealed class WorkflowClient() : AmazonStepFunctionsClient(new BasicAWSCredentials("test", "test"), RegionEndpoint.EUNorth1)
    {
        public StartExecutionRequest? Request { get; private set; }

        public override Task<StartExecutionResponse> StartExecutionAsync(StartExecutionRequest request, CancellationToken cancellationToken = default)
        {
            Request = request;
            return Task.FromResult(new StartExecutionResponse { ExecutionArn = "arn:execution:test" });
        }
    }
}
