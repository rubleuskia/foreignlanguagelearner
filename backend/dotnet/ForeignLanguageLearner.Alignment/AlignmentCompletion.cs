
namespace ForeignLanguageLearner.Alignment;

internal sealed class AlignmentCompletion(AlignmentRepository repository, AlignmentArtifacts storage, TimeProvider clock)
{
    private static readonly HashSet<string> WorkerErrors =
    [
        "INVALID_TEXT", "INVALID_AUDIO", "INPUT_TOO_LARGE", "DURATION_LIMIT", "CHECKSUM_MISMATCH", "TEXT_MISMATCH",
        "INSUFFICIENT_ANCHORS", "INVALID_TIMINGS", "TIMING_OUT_OF_RANGE", "OUTPUT_TOO_LARGE",
        "WORKER_RESOURCE_LIMIT", "WORKER_TIMEOUT", "INFRASTRUCTURE_FAILURE",
    ];

    public async Task<AlignmentCompletionOutput> Complete(AlignmentCompletionInput source, CancellationToken cancellation)
    {
        var id = source.JobId ?? throw new InvalidDataException("Missing alignment job ID");
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var job = await repository.Get(id, cancellation);
        if (job is null) return Outcome("missing");
        var status = job.Status;
        if (status == JobStatus.Cancelling)
            return Outcome((await repository.Finalize(job, JobStatus.Cancelled, now, null, null, cancellation)).Status.Name());
        if (status is not (JobStatus.Starting or JobStatus.Running)) return Outcome(status.Name());
        var exit = source.ExitCode;
        var key = source.ManifestKey ?? job.ManifestKey;
        var version = source.ManifestVersionId ?? job.ManifestVersionId;
        if (exit == 0 && key is { Length: > 0 } && version is { Length: > 0 })
        {
            JobResult? manifest = null;
            try { manifest = await storage.Validate(job, key, version, cancellation); }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
            if (manifest is not null)
            {
                var target = manifest.RequiresReview == true ? JobStatus.SucceededWithReview : JobStatus.Succeeded;
                return Outcome((await repository.Finalize(job, target, now, null, manifest, cancellation)).Status.Name());
            }
        }
        var outcome = source.Outcome;
        if (outcome is null)
        {
            var failureKey = source.OutcomeKey ?? job.WorkerOutcomeKey;
            var failureVersion = source.OutcomeVersionId ?? job.WorkerOutcomeVersionId;
            if (failureKey?.StartsWith($"jobs/{id}/attempt/1/", StringComparison.Ordinal) == true && failureVersion is { Length: > 0 })
            {
                try { outcome = await storage.Read<WorkerOutcome>(failureKey, failureVersion, cancellation); }
                catch (Exception) when (!cancellation.IsCancellationRequested) { }
            }
        }
        var reason = source.SafeFailure;
        var error = outcome is not null
            ? WorkerErrors.Contains(outcome.ErrorCode ?? "") ? outcome.ErrorCode! : "INFRASTRUCTURE_FAILURE"
            : reason == "States.Timeout" ? "WORKER_TIMEOUT"
            : exit == 137 || reason is "OutOfMemoryError" or "TaskFailedToStart" ? "WORKER_RESOURCE_LIMIT" : "INFRASTRUCTURE_FAILURE";
        // Only diagnostics inside this attempt's prefix are kept, so a forged outcome cannot expose other objects.
        var safeDetails = (outcome?.DiagnosticArtifacts ?? new Dictionary<string, StoredArtifact>())
            .Where(item => item.Value.Key?.StartsWith($"jobs/{id}/attempt/1/", StringComparison.Ordinal) == true)
            .ToDictionary(item => item.Key, item => item.Value);
        var fields = safeDetails.Count == 0 ? null : new JobResult { DiagnosticArtifacts = safeDetails };
        var result = await repository.Finalize(job, JobStatus.Failed, now, error, fields, cancellation);
        return Outcome(result.Status.Name(), error);

        AlignmentCompletionOutput Outcome(string state, string? code = null) => new() { JobId = id, Status = state, ErrorCode = code };
    }

    public async Task<ReconcileReport> Reconcile(AlignmentWorkflow workflow, string backendTag, CancellationToken cancellation)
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
                var id = job.JobId;
                var prefix = $"jobs/{id}/";
                var deleted = await repository.IsOwnerDeleted(job, cancellation);
                if (deleted && job.Status is JobStatus.AwaitingUpload or JobStatus.Starting or JobStatus.Running)
                    job = await repository.RequestCancel(job, now, cancellation);
                if (job.Status == JobStatus.AwaitingUpload && job.UploadExpiresAt <= now)
                {
                    job = await repository.Expire(job, now, cancellation);
                    repaired++;
                }
                var execution = job.ExecutionArn;
                if (job.Status == JobStatus.Starting && string.IsNullOrEmpty(execution))
                {
                    var arn = await workflow.Start(job.ExecutionName,
                        job.CanonicalExecutionInput ?? throw new InvalidDataException("Starting job has no execution input"), cancellation);
                    await repository.SetExecutionArn(job, arn, now, cancellation);
                    repaired++;
                    continue;
                }
                var state = execution is null ? null : await TryState(execution);
                if (job.Status is JobStatus.Starting or JobStatus.Running && Stopped(state))
                {
                    var signal = state == "SUCCEEDED" && job.ManifestKey is not null
                        ? new AlignmentCompletionInput { JobId = id, WorkerExitCode = 0 }
                        : new AlignmentCompletionInput { JobId = id, SafeFailure = state == "TIMED_OUT" ? "States.Timeout" : "TaskFailure" };
                    await Complete(signal, cancellation);
                    job = await repository.Get(id, cancellation) ?? throw new InvalidDataException("Alignment job disappeared");
                    repaired++;
                }
                var status = job.Status;
                var overdue = job.StartRequestedAt is { } requested && now - requested >= 14400;
                if (status == JobStatus.Cancelling || (status is JobStatus.Starting or JobStatus.Running && overdue))
                {
                    var tasks = job.TaskArn is { Length: > 0 } task ? [task] : await workflow.TaggedTasks(backendTag, id, 2, cancellation);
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
                        job = await repository.Finalize(job, status == JobStatus.Cancelling ? JobStatus.Cancelled : JobStatus.Failed, now,
                            status == JobStatus.Cancelling ? null : "WORKER_TIMEOUT", null, cancellation);
                        repaired++;
                    }
                }
                if (job.CleanupPending == true)
                {
                    await storage.Delete(prefix + "input/", null, cancellation);
                    if (!job.Status.IsSuccess())
                    {
                        var preserved = new HashSet<string>(StringComparer.Ordinal);
                        if (job.WorkerOutcomeKey is { Length: > 0 } outcome) preserved.Add(outcome);
                        foreach (var item in (job.DiagnosticArtifacts ?? new Dictionary<string, StoredArtifact>()).Values)
                            if (item.Key is { Length: > 0 } key) preserved.Add(key);
                        await storage.Delete(prefix + "attempt/1/", preserved, cancellation);
                    }
                    if (job.MultipartUploadId is { Length: > 0 } upload && job.UploadComplete != true)
                        await Safe(() => storage.Abort(job.AudioKey, upload, cancellation));
                    await repository.MarkClean(job, now, cancellation);
                    repaired++;
                }
                if (deleted && job.Status.IsTerminal())
                {
                    await storage.Delete(prefix, null, cancellation);
                    await repository.MarkDeleted(job, now, cancellation);
                }
                else if (job.RetainedArtifactsDeleted != true && job.ResultExpiresAt is { } expiry && expiry <= now)
                {
                    await storage.Delete(prefix + "attempt/1/", null, cancellation);
                    await repository.MarkDeleted(job, now, cancellation);
                    repaired++;
                }
            }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
        }
        return new ReconcileReport { Examined = jobs.Count, Repaired = repaired, BacklogPossible = jobs.Count == limit };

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
