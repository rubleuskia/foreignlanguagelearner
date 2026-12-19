using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Alignment;

internal sealed class AlignmentApi(AlignmentRepository repo, AlignmentArtifacts storage, AlignmentWorkflow workflow,
    string machine, bool acceptsWork, bool pilot, TimeProvider clock)
{
    private long Now => clock.GetUtcNow().ToUnixTimeSeconds();

    public async Task<(int Status, AlignmentResponse Body)> Handle(CloudRequest request, string route, string? owner,
        PaidAlignmentAccess? access, CancellationToken cancellation)
    {
        if (route is "POST /v1/alignments" or "POST /v2/alignments") return await Create(request, owner, access, cancellation);
        var id = request.Path("id");
        if (string.IsNullOrEmpty(id)) throw AlignmentRequest.NotFound();
        var job = await Authorize(request, id, owner, access, cancellation);
        if (route is "GET /v1/alignments/{id}" or "GET /v2/alignments/{id}") return (200, Status(job));
        if (route.EndsWith("/upload", StringComparison.Ordinal) && route.StartsWith("GET ", StringComparison.Ordinal)) return (200, await UploadStatus(job, cancellation));
        if (route.EndsWith("/upload-urls", StringComparison.Ordinal) && route.StartsWith("POST ", StringComparison.Ordinal))
        {
            if (access is not null) await access.Current(Now, cancellation);
            return (200, await UploadUrls(job, request.Body(16384, "null")));
        }
        if (route.EndsWith("/complete-upload", StringComparison.Ordinal) && route.StartsWith("POST ", StringComparison.Ordinal))
            return (200, job.UploadComplete == true
                ? await UploadStatus(job, cancellation) : await Complete(job, request.Body(16384, "null"), cancellation));
        if (route.EndsWith("/start", StringComparison.Ordinal) && route.StartsWith("POST ", StringComparison.Ordinal))
            return (202, await Start(job, request.Body(16384, "null"), access, cancellation));
        if (route.EndsWith("/cancel", StringComparison.Ordinal) && route.StartsWith("POST ", StringComparison.Ordinal))
            return (202, await Cancel(job, request.Body(16384, "null"), cancellation));
        if (route.EndsWith("/result", StringComparison.Ordinal) && route.StartsWith("GET ", StringComparison.Ordinal))
            return (200, await Result(job, diagnostics: false));
        if (route.EndsWith("/diagnostics", StringComparison.Ordinal) && route.StartsWith("GET ", StringComparison.Ordinal))
            return (200, await Result(job, diagnostics: true));
        throw AlignmentRequest.NotFound();
    }

    private async Task<(int, AlignmentResponse)> Create(CloudRequest request, string? owner, PaidAlignmentAccess? access, CancellationToken cancellation)
    {
        if (access is not null) await access.Current(Now, cancellation);
        Accepting();
        var idem = AlignmentRequest.Idempotency(request.Header("Idempotency-Key"));
        var hash = access is not null ? $"account#{Hash($"{owner}:{idem}")}" : Authority(request, owner);
        var input = AlignmentRequest.Create(request.Body(16384, "null"), pilot);
        var fingerprint = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(input, AlignmentJson.Wire));
        if (await repo.Idempotency(hash, idem, cancellation) is { } replay) return (200, await Replay(replay));

        var now = Now;
        var id = Guid.NewGuid().ToString("D");
        var audioKey = $"jobs/{id}/input/audio.{input.Audio.Extension}";
        var textKey = $"jobs/{id}/input/transcript.txt";
        var upload = await storage.StartUpload(audioKey, input.Audio.Sha256, cancellation);
        var job = new AlignmentJob
        {
            JobId = id, SchemaVersion = AlignmentJob.SchemaVersion1, AccessTokenHash = hash,
            CreatedAt = now, UpdatedAt = now, UploadExpiresAt = now + AlignmentRequest.UploadLifetime,
            DeleteAfter = now + (access is null ? AlignmentRequest.RecordLifetime : 90 * 86400),
            Status = JobStatus.AwaitingUpload, Revision = 1, ProfileId = input.ProfileId, Language = input.Language,
            AllowUntimedWords = input.AllowUntimedWords, ExpectedAudioBytes = input.Audio.SizeBytes,
            ExpectedTextBytes = input.Text.SizeBytes, ExpectedAudioSha256 = input.Audio.Sha256, ExpectedTextSha256 = input.Text.Sha256,
            MultipartUploadId = upload, CompletedParts = [], AudioKey = audioKey, TextKey = textKey,
            ExecutionName = $"alignment-{id}", CleanupPending = false, AdmissionReleased = true,
            UploadSlotReleased = false, UploadComplete = false,
            OperatorSubject = access is null ? owner : null, OwnerUserId = access is null ? null : owner,
        };
        try
        {
            IReadOnlyList<Amazon.DynamoDBv2.Model.TransactWriteItem> reservation = [];
            if (access is not null)
            {
                var (paid, actions) = await access.Reserve(now, cancellation);
                job = job with { PaidReservation = paid, PaidSettled = false };
                reservation = actions;
            }
            await repo.Create(job, idem, fingerprint, now, reservation, cancellation);
        }
        catch (Exception) when (!cancellation.IsCancellationRequested)
        {
            try { await storage.Abort(audioKey, upload, cancellation); }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
            if (await repo.Idempotency(hash, idem, cancellation) is { } existing) return (200, await Replay(existing));
            throw;
        }
        return (201, await CreateResponse(job));

        async Task<AlignmentResponse> Replay(IdempotencyRecord previous)
        {
            if (previous.RequestHash != fingerprint)
                throw AlignmentRequest.Conflict("IDEMPOTENCY_CONFLICT", "Idempotency key was already used for different content.");
            var stored = await repo.Get(previous.JobId, cancellation) ?? throw new AlignmentError("INFRASTRUCTURE_FAILURE", "Idempotency record has no job.", 500);
            return await CreateResponse(stored);
        }
    }

    private async Task<AlignmentCreateResponse> CreateResponse(AlignmentJob job) => new()
    {
        JobId = job.JobId, Status = job.Status, UploadExpiresAt = AlignmentRequest.Iso(job.UploadExpiresAt),
        PartSizeBytes = AlignmentRequest.PartSize, PartCount = AlignmentRequest.Parts(job.ExpectedAudioBytes),
        TextUpload = job.Status == JobStatus.AwaitingUpload ? await storage.TextUrl(job.TextKey, job.ExpectedTextSha256, Now) : null,
    };

    private async Task<UploadUrlsResponse> UploadUrls(AlignmentJob job, JsonElement body)
    {
        Accepting();
        CheckUpload(job, "Upload URLs are available only while awaiting upload.");
        var total = job.ExpectedAudioBytes;
        var request = AlignmentRequest.PresignParts(body, AlignmentRequest.Parts(total));
        var parts = new List<PartUpload>();
        var now = Now;
        foreach (var number in request.PartNumbers)
            parts.Add(await storage.PartUrl(job.AudioKey, job.MultipartUploadId, number, AlignmentRequest.ExpectedPart(total, number), now));
        return new UploadUrlsResponse
        {
            Parts = parts, TextUpload = request.IncludeText ? await storage.TextUrl(job.TextKey, job.ExpectedTextSha256, now) : null,
        };
    }

    private async Task<UploadStatusResponse> UploadStatus(AlignmentJob job, CancellationToken cancellation)
    {
        var completed = job.UploadComplete == true;
        var parts = job.CompletedParts ?? [];
        if (!completed && job.Status == JobStatus.AwaitingUpload)
        {
            try { parts = PartResults(await storage.ListParts(job.AudioKey, job.MultipartUploadId, cancellation)); }
            catch (Exception) when (!cancellation.IsCancellationRequested) { parts = []; }
        }
        return new UploadStatusResponse
        {
            JobId = job.JobId, UploadComplete = completed, Parts = parts, UploadExpiresAt = AlignmentRequest.Iso(job.UploadExpiresAt),
        };
    }

    private async Task<UploadStatusResponse> Complete(AlignmentJob job, JsonElement body, CancellationToken cancellation)
    {
        CheckUpload(job, "Upload cannot be completed in the current state.");
        var bytes = job.ExpectedAudioBytes;
        var count = AlignmentRequest.Parts(bytes);
        var submitted = AlignmentRequest.CompletedParts(body, count);
        var key = job.AudioKey;
        var upload = job.MultipartUploadId;
        IReadOnlyList<(int Number, string Etag, long Size)>? remote;
        try { remote = await storage.ListParts(key, upload, cancellation); }
        catch (Exception) when (!cancellation.IsCancellationRequested) { remote = null; }
        string version;
        GetObjectMetadataResponse head;
        if (remote is not null)
        {
            if (remote.Count != count) throw AlignmentRequest.Conflict("UPLOAD_INCOMPLETE", "Uploaded audio parts are incomplete.");
            for (var index = 0; index < count; index++)
            {
                var part = remote[index];
                var expected = submitted[index];
                if (part.Number != expected.Number || part.Size != AlignmentRequest.ExpectedPart(bytes, expected.Number))
                    throw AlignmentRequest.Conflict("UPLOAD_INCOMPLETE", "Uploaded audio part sizes do not match the declaration.");
                if (part.Etag.Trim('"') != expected.Etag.Trim('"'))
                    throw AlignmentRequest.Conflict("UPLOAD_INCOMPLETE", "Uploaded audio part ETag does not match.");
            }
            version = await storage.FinishUpload(key, upload, submitted, cancellation);
            head = await storage.Head(key, version, cancellation);
        }
        else
        {
            head = await storage.Head(key, null, cancellation);
            version = AlignmentArtifacts.Version(head.VersionId);
            remote = submitted.Select(part => (part.Number, part.Etag, AlignmentRequest.ExpectedPart(bytes, part.Number))).ToArray();
        }
        var text = await storage.Head(job.TextKey, null, cancellation);
        if (head.ContentLength != bytes || text.ContentLength != job.ExpectedTextBytes)
            throw new AlignmentError("CHECKSUM_MISMATCH", "Uploaded object sizes do not match the declaration.", 409);
        var updated = await repo.CompleteUploads(job, version, AlignmentArtifacts.Version(text.VersionId), PartResults(remote), Now, cancellation);
        return await UploadStatus(updated, cancellation);
    }

    private async Task<JobStatusResponse> Start(AlignmentJob job, JsonElement body, PaidAlignmentAccess? paid, CancellationToken cancellation)
    {
        Accepting();
        Empty(body, "Start request must have an empty JSON object.");
        if (job.Status != JobStatus.AwaitingUpload) return Status(job);
        if (job.UploadComplete != true)
            throw AlignmentRequest.Conflict("UPLOAD_INCOMPLETE", "Both inputs must be completed before start.");
        var now = Now;
        var canonical = CanonicalJson.Serialize(JsonSerializer.SerializeToElement(new AlignmentExecutionInput
        {
            SchemaVersion = 1, JobId = job.JobId, Bucket = storage.Bucket, ProfileId = job.ProfileId, Language = job.Language,
            AllowUntimedWords = job.AllowUntimedWords,
            Audio = new ExecutionFile { Key = job.AudioKey, VersionId = job.AudioVersionId, SizeBytes = job.ExpectedAudioBytes, Sha256 = job.ExpectedAudioSha256 },
            Text = new ExecutionFile { Key = job.TextKey, VersionId = job.TextVersionId, SizeBytes = job.ExpectedTextBytes, Sha256 = job.ExpectedTextSha256 },
        }, AlignmentJson.Wire));
        var checks = paid is null ? [] : paid.Checks((await paid.Current(now, cancellation)).Subscription, now);
        var current = await repo.Start(job, canonical, machine, now, checks, cancellation);
        if (current.Status == JobStatus.Starting && current.ExecutionArn is null)
        {
            var arn = await workflow.Start(current.ExecutionName, current.CanonicalExecutionInput!, cancellation);
            await repo.SetExecutionArn(current, arn, now, cancellation);
            current = await repo.Get(current.JobId, cancellation) ?? current;
        }
        return Status(current);
    }

    private async Task<JobStatusResponse> Cancel(AlignmentJob job, JsonElement body, CancellationToken cancellation)
    {
        Empty(body, "Cancel request must have an empty JSON object.");
        var updated = await repo.RequestCancel(job, Now, cancellation);
        if (updated.Status == JobStatus.Cancelling)
        {
            try
            {
                if (updated.ExecutionArn is { Length: > 0 } arn) await workflow.StopExecution(arn, cancellation);
            }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
            try
            {
                if (updated.TaskArn is { Length: > 0 } task) await workflow.StopTask(task, cancellation);
            }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
        }
        return Status(updated);
    }

    private async Task<AlignmentResponse> Result(AlignmentJob job, bool diagnostics)
    {
        var status = job.Status;
        if (diagnostics && status is not (JobStatus.Failed or JobStatus.SucceededWithReview))
            throw AlignmentRequest.Conflict("DIAGNOSTICS_NOT_AVAILABLE", "Diagnostics are available only for failed or review jobs.");
        if (!diagnostics && !status.IsSuccess())
            throw AlignmentRequest.Conflict("RESULT_NOT_READY", "Alignment result is not available.");
        var now = Now;
        var expiry = job.ResultExpiresAt ?? 0;
        if (expiry <= now) throw AlignmentRequest.Gone(diagnostics ? "Alignment diagnostics have expired." : "Alignment result has expired.");
        var urlExpiry = AlignmentRequest.Iso(now + Math.Min(900, expiry - now));
        if (diagnostics)
        {
            var urls = new Dictionary<string, string>();
            foreach (var (name, entry) in job.DiagnosticArtifacts ?? new Dictionary<string, StoredArtifact>())
                urls[name] = await Sign(entry);
            return new DiagnosticsResponse { JobId = job.JobId, Diagnostics = urls, UrlExpiresAt = urlExpiry };
        }
        var artifacts = new Dictionary<string, ResultArtifact>();
        foreach (var (name, entry) in job.Artifacts ?? new Dictionary<string, StoredArtifact>())
            artifacts[name] = new ResultArtifact { Url = await Sign(entry), SizeBytes = entry.SizeBytes, Sha256 = entry.Sha256 };
        return new ResultResponse
        {
            JobId = job.JobId, Artifacts = artifacts, UrlExpiresAt = urlExpiry, ResultExpiresAt = AlignmentRequest.Iso(expiry),
            RequiresReview = job.RequiresReview, Counts = job.Counts,
        };

        Task<string> Sign(StoredArtifact entry) => storage.DownloadUrl(entry.Key ?? throw new InvalidDataException("Artifact has no key"),
            entry.VersionId ?? throw new InvalidDataException("Artifact has no version"), now, expiry - now);
    }

    private JobStatusResponse Status(AlignmentJob job) => new()
    {
        JobId = job.JobId, Status = job.Status, Stage = job.ResultStage, ProgressPercent = null, ErrorCode = job.ErrorCode,
        CreatedAt = AlignmentRequest.Iso(job.CreatedAt), UpdatedAt = AlignmentRequest.Iso(job.UpdatedAt), CompletedAt = AlignmentRequest.Iso(job.CompletedAt),
        RequiresReview = job.RequiresReview, ResultExpiresAt = AlignmentRequest.Iso(job.ResultExpiresAt),
        ResultAvailable = job.Status.IsSuccess() && job.ResultExpiresAt is { } expiry && Now < expiry,
    };

    private async Task<AlignmentJob> Authorize(CloudRequest request, string id, string? owner, PaidAlignmentAccess? access, CancellationToken cancellation)
    {
        if (access is not null) await access.Account(cancellation);
        var expected = access is null ? Authority(request, owner) : null;
        var job = await repo.Get(id, cancellation) ?? throw AlignmentRequest.NotFound();
        if (expected is not null && !AlignmentRequest.Matches(expected, job.AccessTokenHash)) throw AlignmentRequest.NotFound();
        if (owner is not null && job.Owner(paid: access is not null) != owner) throw AlignmentRequest.NotFound();
        return job;
    }

    private static string Authority(CloudRequest request, string? owner) => owner is null
        ? AlignmentRequest.Capability(request.Header("Authorization"))
        : Convert.ToHexStringLower(SHA256.HashData(SHA256.HashData(Encoding.UTF8.GetBytes($"operator:{owner}"))));
    private static string Hash(string value) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(value)));
    private static UploadedPart[] PartResults(IEnumerable<(int Number, string Etag, long Size)> items) =>
        items.Select(part => new UploadedPart(part.Number, part.Etag, part.Size)).ToArray();
    private void Accepting()
    {
        if (!acceptsWork) throw new AlignmentError("NEW_JOBS_DISABLED", "New alignment work is temporarily disabled.", 503);
    }

    private void CheckUpload(AlignmentJob job, string message)
    {
        if (job.Status != JobStatus.AwaitingUpload) throw AlignmentRequest.Conflict("INVALID_STATE", message);
        if (Now >= job.UploadExpiresAt) throw AlignmentRequest.Gone("Upload session has expired.");
    }

    private static void Empty(JsonElement body, string message)
    {
        if (body.ValueKind != JsonValueKind.Null && !(body.ValueKind == JsonValueKind.Object && !body.EnumerateObject().Any()))
            throw AlignmentRequest.Invalid(message);
    }
}
