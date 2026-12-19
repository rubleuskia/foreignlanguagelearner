using System.Globalization;
using System.Text;
using System.Text.Json.Nodes;
using Amazon.Lambda.Serialization.SystemTextJson;
using Xunit;

namespace ForeignLanguageLearner.Alignment.Tests;

/// <summary>The Lambda responses must stay byte-identical to the envelopes the API produced before its responses were typed.</summary>
public sealed class GatewayTests
{
    [Theory]
    [InlineData(false, "job-1", "RESOURCE_EXPIRED", 410, "Upload <session> & \"expired\".", null)]
    [InlineData(false, null, "DAILY_JOB_LIMIT", 429, "Daily job limit reached.", 3600)]
    [InlineData(false, "job-1", "INVALID_JSON", 400, null, null)]
    [InlineData(true, "job-1", "DAILY_JOB_LIMIT", 429, "Daily job limit reached.", 3600)]
    public void ErrorEnvelopeMatchesTheLegacyFormat(bool paid, string? id, string code, int status, string? explanation, int? retry)
    {
        var error = new JsonObject { ["code"] = code };
        var body = new JsonObject { ["error"] = error };
        if (!paid && explanation is not null) error["message"] = explanation;
        if (!paid && id is not null) body["job_id"] = id;
        Assert.Equal(Lambda(Legacy(paid, status, body, paid ? null : retry)), Lambda(AlignmentGateway.Error(paid, id, code, status, explanation, retry)));
    }

    [Fact]
    public void StatusEnvelopeKeepsExplicitNulls()
    {
        var status = new JobStatusResponse
        {
            JobId = "job", Status = JobStatus.SucceededWithReview, Stage = WorkerStage.Uploading, ErrorCode = null, CreatedAt = "2026-12-19T12:00:00Z",
            UpdatedAt = "2026-12-19T12:00:00Z", CompletedAt = null, RequiresReview = true, ResultExpiresAt = null, ResultAvailable = false,
        };
        var legacy = new JsonObject
        {
            ["job_id"] = "job", ["status"] = "succeeded_with_review", ["stage"] = "uploading", ["progress_percent"] = null, ["error_code"] = null,
            ["created_at"] = "2026-12-19T12:00:00Z", ["updated_at"] = "2026-12-19T12:00:00Z", ["completed_at"] = null, ["requires_review"] = true,
            ["result_expires_at"] = null, ["result_available"] = false,
        };
        Assert.Equal(legacy.ToJsonString(), status.ToJson());
        Assert.Equal(Lambda(Legacy(true, 202, legacy)), Lambda(AlignmentGateway.Response(true, 202, status)));
    }

    [Fact]
    public void WorkflowResultsKeepTheirShape()
    {
        Assert.Equal("""{"job_id":"j","status":"failed","error_code":"WORKER_TIMEOUT"}""",
            Lambda(new AlignmentCompletionOutput { JobId = "j", Status = "failed", ErrorCode = "WORKER_TIMEOUT" }));
        Assert.Equal("""{"job_id":"j","status":"missing"}""", Lambda(new AlignmentCompletionOutput { JobId = "j", Status = "missing" }));
        Assert.Equal("""{"examined":3,"repaired":1,"backlog_possible":false}""",
            Lambda(new ReconcileReport { Examined = 3, Repaired = 1, BacklogPossible = false }));
        Assert.Equal("""{"job_id":"j","worker_exit_code":75,"duplicate_claim":true}""",
            AlignmentJson.Serialize(new WorkerExitLine { JobId = "j", WorkerExitCode = 75, DuplicateClaim = true }));
        var input = System.Text.Json.JsonSerializer.Deserialize<AlignmentCompletionInput>(
            """{"job_id":"j","task":{"Containers":[{"ExitCode":137,"Name":"Worker"}],"LastStatus":"STOPPED"}}""")!;
        Assert.Equal(137, input.ExitCode);
    }

    private static JsonObject Legacy(bool paid, int status, JsonObject body, int? retry = null)
    {
        var headers = new JsonObject { ["content-type"] = "application/json" };
        if (paid) headers["cache-control"] = "no-store";
        if (retry is { } after) headers["retry-after"] = after.ToString(CultureInfo.InvariantCulture);
        return new JsonObject { ["statusCode"] = status, ["headers"] = headers, ["body"] = body.ToJsonString() };
    }

    private static string Lambda<T>(T value)
    {
        using var stream = new MemoryStream();
        new DefaultLambdaJsonSerializer().Serialize(value, stream);
        return Encoding.UTF8.GetString(stream.ToArray());
    }
}
