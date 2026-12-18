using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment;

internal sealed class AlignmentCompletion(AlignmentRepository repository, AlignmentArtifacts storage, TimeProvider clock)
{
    private static readonly HashSet<string> WorkerErrors =
    [
        "INVALID_TEXT", "INVALID_AUDIO", "INPUT_TOO_LARGE", "DURATION_LIMIT", "CHECKSUM_MISMATCH", "TEXT_MISMATCH",
        "INSUFFICIENT_ANCHORS", "INVALID_TIMINGS", "TIMING_OUT_OF_RANGE", "OUTPUT_TOO_LARGE",
        "WORKER_RESOURCE_LIMIT", "WORKER_TIMEOUT", "INFRASTRUCTURE_FAILURE",
    ];

    public async Task<JsonObject> Complete(JsonElement source, CancellationToken cancellation)
    {
        var id = source.Text("job_id") ?? throw new InvalidDataException("Missing alignment job ID");
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var job = await repository.Get(id, cancellation);
        if (job is null) return Outcome("missing");
        var status = job.Text("status");
        if (status == "cancelling") return Outcome((await repository.Finalize(job, "cancelled", now, null, null, cancellation)).Text("status"));
        if (status is not ("starting" or "running")) return Outcome(status);
        var exit = source.Integer("worker_exit_code") ?? source.Child("task").Array("Containers").FirstOrDefault().Integer("ExitCode");
        var key = source.Text("manifest_key") ?? job["manifest_key"]?.ToString();
        var version = source.Text("manifest_version_id") ?? job["manifest_version_id"]?.ToString();
        if (exit == 0 && key is { Length: > 0 } && version is { Length: > 0 })
        {
            JsonObject? manifest = null;
            try { manifest = await storage.Validate(job, key, version, cancellation); }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
            if (manifest is not null)
            {
                var target = manifest["requires_review"]!.GetValue<bool>() ? "succeeded_with_review" : "succeeded";
                return Outcome((await repository.Finalize(job, target, now, null, manifest, cancellation)).Text("status"));
            }
        }
        var outcome = source.Child("outcome");
        if (outcome.ValueKind != JsonValueKind.Object)
        {
            var failureKey = source.Text("outcome_key") ?? job["worker_outcome_key"]?.ToString();
            var failureVersion = source.Text("outcome_version_id") ?? job["worker_outcome_version_id"]?.ToString();
            if (failureKey?.StartsWith($"jobs/{id}/attempt/1/", StringComparison.Ordinal) == true && failureVersion is { Length: > 0 })
            {
                try { outcome = JsonSerializer.SerializeToElement(await storage.Read(failureKey, failureVersion, cancellation)); }
                catch (Exception) when (!cancellation.IsCancellationRequested) { }
            }
        }
        var reason = source.Text("safe_failure");
        var error = outcome.ValueKind == JsonValueKind.Object
            ? WorkerErrors.Contains(outcome.Text("error_code") ?? "") ? outcome.Text("error_code")! : "INFRASTRUCTURE_FAILURE"
            : reason == "States.Timeout" ? "WORKER_TIMEOUT"
            : exit == 137 || reason is "OutOfMemoryError" or "TaskFailedToStart" ? "WORKER_RESOURCE_LIMIT" : "INFRASTRUCTURE_FAILURE";
        var details = outcome.Child("diagnostic_artifacts");
        var safeDetails = new JsonObject();
        if (details.ValueKind == JsonValueKind.Object)
            foreach (var item in details.EnumerateObject())
                if (item.Value.Text("key")?.StartsWith($"jobs/{id}/attempt/1/", StringComparison.Ordinal) == true)
                    safeDetails[item.Name] = JsonNode.Parse(item.Value.GetRawText());
        var fields = safeDetails.Count == 0 ? null : new JsonObject { ["diagnostic_artifacts"] = safeDetails };
        var result = await repository.Finalize(job, "failed", now, error, fields, cancellation);
        return Outcome(result.Text("status"), error);

        JsonObject Outcome(string state, string? code = null)
        {
            var value = new JsonObject { ["job_id"] = id, ["status"] = state };
            if (code is not null) value["error_code"] = code;
            return value;
        }
    }

    public async Task<JsonObject> Reconcile(AlignmentWorkflow workflow, string backendTag, CancellationToken cancellation)
    {
        const int limit = 50;
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var jobs = await repository.ReconcilePage(now, limit, cancellation);
        var repaired = 0;
        foreach (var original in jobs)
        {
            try
            {
                var job = original;
                var id = job.Text("job_id");
                var prefix = $"jobs/{id}/";
                var deleted = await repository.IsOwnerDeleted(job, cancellation);
                if (deleted && job.Text("status") is "awaiting_upload" or "starting" or "running")
                    job = await repository.RequestCancel(job, now, cancellation);
                if (job.Text("status") == "awaiting_upload" && job.Number("upload_expires_at") <= now)
                {
                    job = await repository.Expire(job, now, cancellation);
                    repaired++;
                }
                var execution = job["execution_arn"]?.ToString();
                if (job.Text("status") == "starting" && string.IsNullOrEmpty(execution))
                {
                    var arn = await workflow.Start(job.Text("execution_name"), job.Text("canonical_execution_input"), cancellation);
                    await repository.SetExecutionArn(job, arn, now, cancellation);
                    repaired++;
                    continue;
                }
                var state = execution is null ? null : await TryState(execution);
                if (job.Text("status") is "starting" or "running" && Stopped(state))
                {
                    var signal = new JsonObject { ["job_id"] = id };
                    if (state == "SUCCEEDED" && job["manifest_key"] is not null) signal["worker_exit_code"] = 0;
                    else signal["safe_failure"] = state == "TIMED_OUT" ? "States.Timeout" : "TaskFailure";
                    await Complete(JsonSerializer.SerializeToElement(signal), cancellation);
                    job = await repository.Get(id, cancellation) ?? throw new InvalidDataException("Alignment job disappeared");
                    repaired++;
                }
                var status = job.Text("status");
                var overdue = job["start_requested_at"] is not null && now - job.Number("start_requested_at") >= 14400;
                if (status == "cancelling" || (status is "starting" or "running" && overdue))
                {
                    var tasks = job["task_arn"]?.ToString() is { Length: > 0 } task ? [task] : await workflow.TaggedTasks(backendTag, id, 2, cancellation);
                    if (execution is { Length: > 0 })
                    {
                        await Safe(() => workflow.StopExecution(execution, cancellation));
                        state = await TryState(execution);
                    }
                    foreach (var arn in tasks) await Safe(() => workflow.StopTask(arn, cancellation));
                    var stopped = true;
                    foreach (var arn in tasks)
                    {
                        try { stopped &= await workflow.IsTaskStopped(arn, cancellation); }
                        catch (Exception) when (!cancellation.IsCancellationRequested) { stopped = false; }
                    }
                    if ((execution is null || Stopped(state)) && stopped)
                    {
                        job = await repository.Finalize(job, status == "cancelling" ? "cancelled" : "failed", now,
                            status == "cancelling" ? null : "WORKER_TIMEOUT", null, cancellation);
                        repaired++;
                    }
                }
                if (job["cleanup_pending"]?.GetValue<bool>() == true)
                {
                    await storage.Delete(prefix + "input/", null, cancellation);
                    if (job.Text("status") is not ("succeeded" or "succeeded_with_review"))
                    {
                        var preserved = new HashSet<string>(StringComparer.Ordinal);
                        if (job["worker_outcome_key"]?.ToString() is { Length: > 0 } outcome) preserved.Add(outcome);
                        if (job["diagnostic_artifacts"] is JsonObject diagnostics)
                            foreach (var item in diagnostics)
                                if (item.Value?["key"]?.ToString() is { Length: > 0 } key) preserved.Add(key);
                        await storage.Delete(prefix + "attempt/1/", preserved, cancellation);
                    }
                    if (job["multipart_upload_id"]?.ToString() is { Length: > 0 } upload && job["upload_complete"]?.GetValue<bool>() != true)
                        await Safe(() => storage.Abort(job.Text("audio_key"), upload, cancellation));
                    await repository.MarkClean(job, now, cancellation);
                    repaired++;
                }
                if (deleted && AlignmentRepository.Terminal(job.Text("status")))
                {
                    await storage.Delete(prefix, null, cancellation);
                    await repository.MarkDeleted(job, now, cancellation);
                }
                else if (job["retained_artifacts_deleted"]?.GetValue<bool>() != true && job["result_expires_at"] is not null && job.Number("result_expires_at") <= now)
                {
                    await storage.Delete(prefix + "attempt/1/", null, cancellation);
                    await repository.MarkDeleted(job, now, cancellation);
                    repaired++;
                }
            }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
        }
        return new JsonObject { ["examined"] = jobs.Count, ["repaired"] = repaired, ["backlog_possible"] = jobs.Count == limit };

        async Task<string?> TryState(string arn)
        {
            try { return await workflow.ExecutionState(arn, cancellation); }
            catch (Exception) when (!cancellation.IsCancellationRequested) { return null; }
        }

        async Task Safe(Func<Task> run)
        {
            try { await run(); }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
        }
    }

    private static bool Stopped(string? state) => state is "SUCCEEDED" or "FAILED" or "TIMED_OUT" or "ABORTED";
}
