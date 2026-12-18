using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment;

internal sealed class AlignmentApi(AlignmentRepository repo, AlignmentArtifacts storage, AlignmentWorkflow workflow,
    string machine, bool acceptsWork, bool pilot, TimeProvider clock)
{
    private long Now => clock.GetUtcNow().ToUnixTimeSeconds();

    public async Task<(int Status, JsonObject Body)> Handle(CloudRequest request, string route, string? owner,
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
            return (200, job["upload_complete"]?.GetValue<bool>() == true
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

    private async Task<(int, JsonObject)> Create(CloudRequest request, string? owner, PaidAlignmentAccess? access, CancellationToken cancellation)
    {
        if (access is not null) await access.Current(Now, cancellation);
        Accepting();
        var idem = AlignmentRequest.Idempotency(request.Header("Idempotency-Key"));
        var hash = access is not null ? $"account#{Hash($"{owner}:{idem}")}" : Authority(request, owner);
        var input = AlignmentRequest.Create(request.Body(16384, "null"), pilot);
        var fingerprint = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(input));
        if (await repo.Idempotency(hash, idem, cancellation) is { } replay) return (200, await Replay(replay));

        var now = Now;
        var id = Guid.NewGuid().ToString("D");
        var audio = input["audio"]!.AsObject();
        var text = input["text"]!.AsObject();
        var audioKey = $"jobs/{id}/input/audio.{audio.Text("extension")}";
        var textKey = $"jobs/{id}/input/transcript.txt";
        var upload = await storage.StartUpload(audioKey, audio.Text("sha256"), cancellation);
        var job = new JsonObject
        {
            ["pk"] = $"JOB#{id}", ["sk"] = "METADATA", ["job_id"] = id, ["schema_version"] = 1, ["access_token_hash"] = hash,
            ["created_at"] = now, ["updated_at"] = now, ["upload_expires_at"] = now + AlignmentRequest.UploadLifetime,
            ["delete_after"] = now + (access is null ? AlignmentRequest.RecordLifetime : 90 * 86400),
            ["status"] = "awaiting_upload", ["revision"] = 1, ["profile_id"] = input.Copy("profile_id"), ["language"] = input.Copy("language"),
            ["allow_untimed_words"] = input.Copy("allow_untimed_words"), ["expected_audio_bytes"] = audio.Copy("size_bytes"),
            ["expected_text_bytes"] = text.Copy("size_bytes"), ["expected_audio_sha256"] = audio.Copy("sha256"), ["expected_text_sha256"] = text.Copy("sha256"),
            ["multipart_upload_id"] = upload, ["completed_parts"] = new JsonArray(), ["audio_key"] = audioKey, ["text_key"] = textKey,
            ["execution_name"] = $"alignment-{id}", ["cleanup_pending"] = false, ["admission_released"] = true,
            ["upload_slot_released"] = false, ["upload_complete"] = false,
        };
        if (owner is not null) job[access is null ? "operator_subject" : "owner_user_id"] = owner;
        try
        {
            await repo.Create(job, idem, fingerprint, now, access is null ? [] : await access.Reserve(job, now, cancellation), cancellation);
        }
        catch (Exception) when (!cancellation.IsCancellationRequested)
        {
            try { await storage.Abort(audioKey, upload, cancellation); }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
            if (await repo.Idempotency(hash, idem, cancellation) is { } existing) return (200, await Replay(existing));
            throw;
        }
        return (201, await CreateResponse(job));

        async Task<JsonObject> Replay(JsonObject previous)
        {
            if (previous.Text("request_hash") != fingerprint)
                throw AlignmentRequest.Conflict("IDEMPOTENCY_CONFLICT", "Idempotency key was already used for different content.");
            var stored = await repo.Get(previous.Text("job_id"), cancellation) ?? throw new AlignmentError("INFRASTRUCTURE_FAILURE", "Idempotency record has no job.", 500);
            return await CreateResponse(stored);
        }
    }

    private async Task<JsonObject> CreateResponse(JsonObject job)
    {
        var value = new JsonObject
        {
            ["job_id"] = job.Copy("job_id"), ["status"] = job.Copy("status"), ["upload_expires_at"] = AlignmentRequest.Iso(job.Number("upload_expires_at")),
            ["part_size_bytes"] = AlignmentRequest.PartSize, ["part_count"] = AlignmentRequest.Parts(job.Number("expected_audio_bytes")),
        };
        if (job.Text("status") == "awaiting_upload") value["text_upload"] = await storage.TextUrl(job.Text("text_key"), job.Text("expected_text_sha256"), Now);
        return value;
    }

    private async Task<JsonObject> UploadUrls(JsonObject job, JsonElement body)
    {
        Accepting();
        CheckUpload(job, "Upload URLs are available only while awaiting upload.");
        var total = job.Number("expected_audio_bytes");
        var (numbers, includeText) = AlignmentRequest.PresignParts(body, AlignmentRequest.Parts(total));
        var parts = new JsonArray();
        var now = Now;
        foreach (var number in numbers)
            parts.Add(await storage.PartUrl(job.Text("audio_key"), job.Text("multipart_upload_id"), number, AlignmentRequest.ExpectedPart(total, number), now));
        var result = new JsonObject { ["parts"] = parts };
        if (includeText) result["text_upload"] = await storage.TextUrl(job.Text("text_key"), job.Text("expected_text_sha256"), now);
        return result;
    }

    private async Task<JsonObject> UploadStatus(JsonObject job, CancellationToken cancellation)
    {
        var completed = job["upload_complete"]?.GetValue<bool>() == true;
        var parts = job.Copy("completed_parts") ?? new JsonArray();
        if (!completed && job.Text("status") == "awaiting_upload")
        {
            try { parts = PartResults(await storage.ListParts(job.Text("audio_key"), job.Text("multipart_upload_id"), cancellation)); }
            catch (Exception) when (!cancellation.IsCancellationRequested) { parts = new JsonArray(); }
        }
        return new JsonObject
        {
            ["job_id"] = job.Copy("job_id"), ["upload_complete"] = completed, ["parts"] = parts,
            ["upload_expires_at"] = AlignmentRequest.Iso(job.Number("upload_expires_at")),
        };
    }

    private async Task<JsonObject> Complete(JsonObject job, JsonElement body, CancellationToken cancellation)
    {
        CheckUpload(job, "Upload cannot be completed in the current state.");
        var bytes = job.Number("expected_audio_bytes");
        var count = AlignmentRequest.Parts(bytes);
        var submitted = AlignmentRequest.CompletedParts(body, count);
        var key = job.Text("audio_key");
        var upload = job.Text("multipart_upload_id");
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
        var text = await storage.Head(job.Text("text_key"), null, cancellation);
        if (head.ContentLength != bytes || text.ContentLength != job.Number("expected_text_bytes"))
            throw new AlignmentError("CHECKSUM_MISMATCH", "Uploaded object sizes do not match the declaration.", 409);
        var updated = await repo.CompleteUploads(job, version, AlignmentArtifacts.Version(text.VersionId), PartResults(remote), Now, cancellation);
        return await UploadStatus(updated, cancellation);
    }

    private async Task<JsonObject> Start(JsonObject job, JsonElement body, PaidAlignmentAccess? paid, CancellationToken cancellation)
    {
        Accepting();
        Empty(body, "Start request must have an empty JSON object.");
        if (job.Text("status") != "awaiting_upload") return Status(job);
        if (job["upload_complete"]?.GetValue<bool>() != true)
            throw AlignmentRequest.Conflict("UPLOAD_INCOMPLETE", "Both inputs must be completed before start.");
        var now = Now;
        var canonical = CanonicalJson.Serialize(JsonSerializer.SerializeToElement(new JsonObject
        {
            ["schema_version"] = 1, ["job_id"] = job.Copy("job_id"), ["bucket"] = storage.Bucket,
            ["profile_id"] = job.Copy("profile_id"), ["language"] = job.Copy("language"), ["allow_untimed_words"] = job.Copy("allow_untimed_words"),
            ["audio"] = Input("audio"), ["text"] = Input("text"),
        }));
        var checks = paid is null ? [] : paid.Checks((await paid.Current(now, cancellation)).Subscription, now);
        var current = await repo.Start(job, canonical, machine, now, checks, cancellation);
        if (current.Text("status") == "starting" && current["execution_arn"] is null)
        {
            var arn = await workflow.Start(current.Text("execution_name"), current.Text("canonical_execution_input"), cancellation);
            await repo.SetExecutionArn(current, arn, now, cancellation);
            current = await repo.Get(current.Text("job_id"), cancellation) ?? current;
        }
        return Status(current);

        JsonObject Input(string name) => new()
        {
            ["key"] = job.Copy($"{name}_key"), ["version_id"] = job.Copy($"{name}_version_id"),
            ["size_bytes"] = job.Copy($"expected_{name}_bytes"), ["sha256"] = job.Copy($"expected_{name}_sha256"),
        };
    }

    private async Task<JsonObject> Cancel(JsonObject job, JsonElement body, CancellationToken cancellation)
    {
        Empty(body, "Cancel request must have an empty JSON object.");
        var updated = await repo.RequestCancel(job, Now, cancellation);
        if (updated.Text("status") == "cancelling")
        {
            try
            {
                if (updated["execution_arn"]?.ToString() is { Length: > 0 } arn) await workflow.StopExecution(arn, cancellation);
            }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
            try
            {
                if (updated["task_arn"]?.ToString() is { Length: > 0 } task) await workflow.StopTask(task, cancellation);
            }
            catch (Exception) when (!cancellation.IsCancellationRequested) { }
        }
        return Status(updated);
    }

    private async Task<JsonObject> Result(JsonObject job, bool diagnostics)
    {
        var status = job.Text("status");
        if (diagnostics && status is not ("failed" or "succeeded_with_review"))
            throw AlignmentRequest.Conflict("DIAGNOSTICS_NOT_AVAILABLE", "Diagnostics are available only for failed or review jobs.");
        if (!diagnostics && status is not ("succeeded" or "succeeded_with_review"))
            throw AlignmentRequest.Conflict("RESULT_NOT_READY", "Alignment result is not available.");
        var now = Now;
        var expiry = job["result_expires_at"] is null ? 0 : job.Number("result_expires_at");
        if (expiry <= now) throw AlignmentRequest.Gone(diagnostics ? "Alignment diagnostics have expired." : "Alignment result has expired.");
        var artifacts = new JsonObject();
        var prop = diagnostics ? "diagnostics" : "artifacts";
        foreach (var (name, value) in job[diagnostics ? "diagnostic_artifacts" : "artifacts"] as JsonObject ?? new JsonObject())
        {
            var entry = value!.AsObject();
            var signed = await storage.DownloadUrl(entry.Text("key"), entry.Text("version_id"), now, expiry - now);
            artifacts[name] = diagnostics ? JsonValue.Create(signed) : new JsonObject
            {
                ["url"] = signed, ["size_bytes"] = entry.Copy("size_bytes"), ["sha256"] = entry.Copy("sha256"),
            };
        }
        var result = new JsonObject
        {
            ["job_id"] = job.Copy("job_id"), [prop] = artifacts, ["url_expires_at"] = AlignmentRequest.Iso(now + Math.Min(900, expiry - now)),
        };
        if (!diagnostics)
        {
            result["result_expires_at"] = AlignmentRequest.Iso(expiry);
            result["requires_review"] = job.Copy("requires_review");
            result["counts"] = job.Copy("counts");
        }
        return result;
    }

    private JsonObject Status(JsonObject job) => new()
    {
        ["job_id"] = job.Copy("job_id"), ["status"] = job.Copy("status"), ["stage"] = job.Copy("result_stage"), ["progress_percent"] = null,
        ["error_code"] = job.Copy("error_code"), ["created_at"] = Iso(job, "created_at"), ["updated_at"] = Iso(job, "updated_at"),
        ["completed_at"] = Iso(job, "completed_at"), ["requires_review"] = job.Copy("requires_review"), ["result_expires_at"] = Iso(job, "result_expires_at"),
        ["result_available"] = job.Text("status") is "succeeded" or "succeeded_with_review" && job["result_expires_at"] is not null && Now < job.Number("result_expires_at"),
    };

    private async Task<JsonObject> Authorize(CloudRequest request, string id, string? owner, PaidAlignmentAccess? access, CancellationToken cancellation)
    {
        if (access is not null) await access.Account(cancellation);
        var expected = access is null ? Authority(request, owner) : null;
        var job = await repo.Get(id, cancellation) ?? throw AlignmentRequest.NotFound();
        if (expected is not null && !AlignmentRequest.Matches(expected, job.Text("access_token_hash"))) throw AlignmentRequest.NotFound();
        if (owner is not null && job[access is null ? "operator_subject" : "owner_user_id"]?.ToString() != owner) throw AlignmentRequest.NotFound();
        return job;
    }

    private static string Authority(CloudRequest request, string? owner) => owner is null
        ? AlignmentRequest.Capability(request.Header("Authorization"))
        : Convert.ToHexStringLower(SHA256.HashData(SHA256.HashData(Encoding.UTF8.GetBytes($"operator:{owner}"))));
    private static string Hash(string value) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(value)));
    private static string? Iso(JsonObject row, string field) => row[field] is null ? null : AlignmentRequest.Iso(row.Number(field));
    private static JsonArray PartResults(IEnumerable<(int Number, string Etag, long Size)> items) => new(items.Select(part =>
        (JsonNode)new JsonObject { ["part_number"] = part.Number, ["etag"] = part.Etag, ["size_bytes"] = part.Size }).ToArray());
    private void Accepting()
    {
        if (!acceptsWork) throw new AlignmentError("NEW_JOBS_DISABLED", "New alignment work is temporarily disabled.", 503);
    }

    private void CheckUpload(JsonObject job, string message)
    {
        if (job.Text("status") != "awaiting_upload") throw AlignmentRequest.Conflict("INVALID_STATE", message);
        if (Now >= job.Number("upload_expires_at")) throw AlignmentRequest.Gone("Upload session has expired.");
    }

    private static void Empty(JsonElement body, string message)
    {
        if (body.ValueKind != JsonValueKind.Null && !(body.ValueKind == JsonValueKind.Object && !body.EnumerateObject().Any()))
            throw AlignmentRequest.Invalid(message);
    }
}
