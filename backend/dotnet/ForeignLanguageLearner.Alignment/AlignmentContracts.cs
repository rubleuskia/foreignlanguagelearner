using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Alignment;

// Public wire contracts of the alignment service. Property names, the order of properties and whether a null field is written
// or omitted are part of the contract with the iOS app, Step Functions and the worker image; change them only together.

#region HTTP requests

/// <summary>Body of <c>POST /alignments</c>.</summary>
internal sealed record AlignmentCreateRequest
{
    [JsonPropertyName("language")] public required string Language { get; init; }
    [JsonPropertyName("profile_id")] public required string ProfileId { get; init; }
    [JsonPropertyName("allow_untimed_words")] public required bool AllowUntimedWords { get; init; }
    [JsonPropertyName("audio")] public required DeclaredAudio Audio { get; init; }
    [JsonPropertyName("text")] public required DeclaredText Text { get; init; }
}

internal sealed record DeclaredAudio
{
    [JsonPropertyName("extension")] public required string Extension { get; init; }
    [JsonPropertyName("size_bytes")] public required long SizeBytes { get; init; }
    [JsonPropertyName("sha256")] public required string Sha256 { get; init; }
}

internal sealed record DeclaredText
{
    [JsonPropertyName("size_bytes")] public required long SizeBytes { get; init; }
    [JsonPropertyName("sha256")] public required string Sha256 { get; init; }
}

/// <summary>Body of <c>POST /alignments/{id}/upload-urls</c>.</summary>
internal sealed record UploadUrlsRequest(IReadOnlyList<int> PartNumbers, bool IncludeText);

/// <summary>One part of <c>POST /alignments/{id}/complete-upload</c>.</summary>
internal sealed record SubmittedPart(int Number, string Etag);

#endregion

#region HTTP responses

/// <summary>Common base of alignment response bodies; serialized with the runtime type.</summary>
internal abstract record AlignmentResponse
{
    public string ToJson() => JsonSerializer.Serialize(this, GetType(), AlignmentJson.Wire);
}

internal sealed record AlignmentCreateResponse : AlignmentResponse
{
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    [JsonPropertyName("status")] public required JobStatus Status { get; init; }
    [JsonPropertyName("upload_expires_at")] public required string? UploadExpiresAt { get; init; }
    [JsonPropertyName("part_size_bytes")] public required int PartSizeBytes { get; init; }
    [JsonPropertyName("part_count")] public required int PartCount { get; init; }
    [JsonPropertyName("text_upload"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public TextUpload? TextUpload { get; init; }
}

internal sealed record TextUpload
{
    [JsonPropertyName("url")] public required string Url { get; init; }
    [JsonPropertyName("headers")] public required TextUploadHeaders Headers { get; init; }
}

internal sealed record TextUploadHeaders
{
    [JsonPropertyName("content-type")] public required string ContentType { get; init; }
    [JsonPropertyName("x-amz-checksum-sha256")] public required string ChecksumSha256 { get; init; }
    [JsonPropertyName("x-amz-server-side-encryption")] public required string ServerSideEncryption { get; init; }
}

internal sealed record UploadUrlsResponse : AlignmentResponse
{
    [JsonPropertyName("parts")] public required IReadOnlyList<PartUpload> Parts { get; init; }
    [JsonPropertyName("text_upload"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public TextUpload? TextUpload { get; init; }
}

internal sealed record PartUpload
{
    [JsonPropertyName("part_number")] public required int PartNumber { get; init; }
    [JsonPropertyName("url")] public required string Url { get; init; }
    [JsonPropertyName("headers")] public required PartUploadHeaders Headers { get; init; }
}

internal sealed record PartUploadHeaders([property: JsonPropertyName("content-length")] string ContentLength);

internal sealed record UploadStatusResponse : AlignmentResponse
{
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    [JsonPropertyName("upload_complete")] public required bool UploadComplete { get; init; }
    [JsonPropertyName("parts")] public required IReadOnlyList<UploadedPart> Parts { get; init; }
    [JsonPropertyName("upload_expires_at")] public required string? UploadExpiresAt { get; init; }
}

/// <summary>Job status; every field is always present, with <c>null</c> for values not known yet.</summary>
internal sealed record JobStatusResponse : AlignmentResponse
{
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    [JsonPropertyName("status")] public required JobStatus Status { get; init; }
    [JsonPropertyName("stage")] public required WorkerStage? Stage { get; init; }
    [JsonPropertyName("progress_percent")] public int? ProgressPercent { get; init; }
    [JsonPropertyName("error_code")] public required string? ErrorCode { get; init; }
    [JsonPropertyName("created_at")] public required string? CreatedAt { get; init; }
    [JsonPropertyName("updated_at")] public required string? UpdatedAt { get; init; }
    [JsonPropertyName("completed_at")] public required string? CompletedAt { get; init; }
    [JsonPropertyName("requires_review")] public required bool? RequiresReview { get; init; }
    [JsonPropertyName("result_expires_at")] public required string? ResultExpiresAt { get; init; }
    [JsonPropertyName("result_available")] public required bool ResultAvailable { get; init; }
}

internal sealed record ResultResponse : AlignmentResponse
{
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    [JsonPropertyName("artifacts")] public required IReadOnlyDictionary<string, ResultArtifact> Artifacts { get; init; }
    [JsonPropertyName("url_expires_at")] public required string? UrlExpiresAt { get; init; }
    [JsonPropertyName("result_expires_at")] public required string? ResultExpiresAt { get; init; }
    [JsonPropertyName("requires_review")] public required bool? RequiresReview { get; init; }
    [JsonPropertyName("counts")] public required IReadOnlyDictionary<string, long>? Counts { get; init; }
}

internal sealed record ResultArtifact
{
    [JsonPropertyName("url")] public required string Url { get; init; }
    [JsonPropertyName("size_bytes")] public required long? SizeBytes { get; init; }
    [JsonPropertyName("sha256")] public required string? Sha256 { get; init; }
}

/// <summary>Diagnostics: file name to presigned URL.</summary>
internal sealed record DiagnosticsResponse : AlignmentResponse
{
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    [JsonPropertyName("diagnostics")] public required IReadOnlyDictionary<string, string> Diagnostics { get; init; }
    [JsonPropertyName("url_expires_at")] public required string? UrlExpiresAt { get; init; }
}

/// <summary>Error body. The paid API returns only <c>error.code</c>; the public API adds the message and job ID.</summary>
internal sealed record AlignmentErrorResponse : AlignmentResponse
{
    [JsonPropertyName("error")] public required AlignmentErrorDetail Error { get; init; }
    [JsonPropertyName("job_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? JobId { get; init; }
}

internal sealed record AlignmentErrorDetail
{
    [JsonPropertyName("code")] public required string Code { get; init; }
    [JsonPropertyName("message"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Message { get; init; }
}

/// <summary>API Gateway HTTP API (payload 2.0) Lambda response.</summary>
internal sealed record GatewayResponse
{
    [JsonPropertyName("statusCode")] public required int StatusCode { get; init; }
    [JsonPropertyName("headers")] public required GatewayHeaders Headers { get; init; }
    [JsonPropertyName("body")] public required string Body { get; init; }
}

internal sealed record GatewayHeaders
{
    [JsonPropertyName("content-type")] public required string ContentType { get; init; }
    [JsonPropertyName("cache-control"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? CacheControl { get; init; }
    [JsonPropertyName("retry-after"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? RetryAfter { get; init; }
}

/// <summary>Builds API Gateway responses. The paid API adds <c>cache-control: no-store</c> and hides messages, job IDs and
/// <c>retry-after</c>; the public API returns all three.</summary>
internal static class AlignmentGateway
{
    public static GatewayResponse Error(bool paid, string? id, string code, int status, string? explanation, int? retry = null) =>
        Response(paid, status, new AlignmentErrorResponse
        {
            Error = new AlignmentErrorDetail { Code = code, Message = paid ? null : explanation }, JobId = paid ? null : id,
        }, paid ? null : retry);

    public static GatewayResponse Response(bool paid, int status, AlignmentResponse body, int? retry = null) => new()
    {
        StatusCode = status, Body = body.ToJson(),
        Headers = new GatewayHeaders
        {
            ContentType = "application/json", CacheControl = paid ? "no-store" : null,
            RetryAfter = retry?.ToString(System.Globalization.CultureInfo.InvariantCulture),
        },
    };
}

#endregion

#region Workflow

/// <summary>Step Functions execution input, stored canonically on the job and passed to the worker as <c>ALIGNMENT_INPUT</c>.
/// Fields are nullable so a malformed input reaches the worker's own validation and is reported as an outcome.</summary>
internal sealed record AlignmentExecutionInput
{
    [JsonPropertyName("schema_version")] public int? SchemaVersion { get; init; }
    [JsonPropertyName("job_id")] public string? JobId { get; init; }
    [JsonPropertyName("bucket")] public string? Bucket { get; init; }
    [JsonPropertyName("profile_id")] public string? ProfileId { get; init; }
    [JsonPropertyName("language")] public string? Language { get; init; }
    [JsonPropertyName("allow_untimed_words")] public bool? AllowUntimedWords { get; init; }
    [JsonPropertyName("audio")] public ExecutionFile? Audio { get; init; }
    [JsonPropertyName("text")] public ExecutionFile? Text { get; init; }
}

/// <summary>A pinned input object of the execution.</summary>
internal sealed record ExecutionFile
{
    [JsonPropertyName("key")] public string? Key { get; init; }
    [JsonPropertyName("version_id")] public string? VersionId { get; init; }
    [JsonPropertyName("size_bytes")] public long? SizeBytes { get; init; }
    [JsonPropertyName("sha256")] public string? Sha256 { get; init; }
}

/// <summary>Input of the <c>Finalize</c> Lambda: <c>{job_id, task}</c> after the worker task, <c>{job_id, safe_failure}</c> from the
/// catch branches, or a reconciler signal with <c>worker_exit_code</c> or <c>safe_failure</c>.</summary>
internal sealed record AlignmentCompletionInput
{
    [JsonPropertyName("job_id")] public string? JobId { get; init; }
    [JsonPropertyName("worker_exit_code"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? WorkerExitCode { get; init; }
    [JsonPropertyName("task"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public EcsTaskResult? Task { get; init; }
    [JsonPropertyName("manifest_key"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ManifestKey { get; init; }
    [JsonPropertyName("manifest_version_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ManifestVersionId { get; init; }
    [JsonPropertyName("outcome"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public WorkerOutcome? Outcome { get; init; }
    [JsonPropertyName("outcome_key"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? OutcomeKey { get; init; }
    [JsonPropertyName("outcome_version_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? OutcomeVersionId { get; init; }
    [JsonPropertyName("safe_failure"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? SafeFailure { get; init; }

    public long? ExitCode => WorkerExitCode ?? Task?.Containers?.FirstOrDefault()?.ExitCode;
}

/// <summary>The part of the ECS <c>DescribeTasks</c> result returned by <c>ecs:runTask.sync</c> that the finalizer reads.</summary>
internal sealed record EcsTaskResult([property: JsonPropertyName("Containers")] IReadOnlyList<EcsContainerResult>? Containers);

internal sealed record EcsContainerResult([property: JsonPropertyName("ExitCode")] long? ExitCode);

/// <summary>Result of the <c>Finalize</c> Lambda.</summary>
internal sealed record AlignmentCompletionOutput
{
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    /// <summary>The job status after finalization, or <c>missing</c> when the job does not exist.</summary>
    [JsonPropertyName("status")] public required string Status { get; init; }
    [JsonPropertyName("error_code"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ErrorCode { get; init; }
}

/// <summary>Result of the <c>Reconcile</c> Lambda.</summary>
internal sealed record ReconcileReport
{
    [JsonPropertyName("examined")] public required int Examined { get; init; }
    [JsonPropertyName("repaired")] public required int Repaired { get; init; }
    [JsonPropertyName("backlog_possible")] public required bool BacklogPossible { get; init; }
}

#endregion

#region Worker documents

/// <summary><c>manifest.json</c> written by a successful worker attempt and validated by the finalizer.</summary>
internal sealed record WorkerManifest
{
    private string? language;

    [JsonPropertyName("schema_version")] public int? SchemaVersion { get; init; }
    [JsonPropertyName("job_id")] public string? JobId { get; init; }
    [JsonPropertyName("attempt")] public int? Attempt { get; init; }
    [JsonPropertyName("profile_id")] public string? ProfileId { get; init; }
    [JsonPropertyName("image_digest")] public string? ImageDigest { get; init; }

    /// <summary>Optional; when present it must match the job.</summary>
    [JsonPropertyName("language")]
    public string? Language
    {
        get => language;
        init
        {
            language = value;
            HasLanguage = true;
        }
    }

    [JsonPropertyName("artifacts")] public Dictionary<string, StoredArtifact>? Artifacts { get; init; }
    [JsonPropertyName("inputs")] public ManifestInputs? Inputs { get; init; }
    [JsonPropertyName("requires_review")] public bool? RequiresReview { get; init; }
    [JsonPropertyName("counts")] public Dictionary<string, long>? Counts { get; init; }

    /// <summary>Unknown fields; the manifest contract allows none.</summary>
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }

    [JsonIgnore] public bool HasLanguage { get; private init; }
}

internal sealed record ManifestInputs
{
    [JsonPropertyName("audio")] public InputPin? Audio { get; init; }
    [JsonPropertyName("text")] public InputPin? Text { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

internal sealed record InputPin
{
    [JsonPropertyName("version_id")] public string? VersionId { get; init; }
    [JsonPropertyName("sha256")] public string? Sha256 { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary><c>outcome.json</c> written by a failed worker attempt.</summary>
internal sealed record WorkerOutcome
{
    [JsonPropertyName("schema_version")] public int? SchemaVersion { get; init; }
    [JsonPropertyName("job_id")] public string? JobId { get; init; }
    [JsonPropertyName("attempt")] public int? Attempt { get; init; }
    [JsonPropertyName("error_code")] public string? ErrorCode { get; init; }
    [JsonPropertyName("diagnostic_artifacts")] public IReadOnlyDictionary<string, StoredArtifact>? DiagnosticArtifacts { get; init; }
}

/// <summary>The single JSON line the worker prints on exit.</summary>
internal sealed record WorkerExitLine
{
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    [JsonPropertyName("worker_exit_code")] public required int WorkerExitCode { get; init; }
    [JsonPropertyName("duplicate_claim"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? DuplicateClaim { get; init; }
    [JsonPropertyName("manifest_key"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ManifestKey { get; init; }
    [JsonPropertyName("manifest_version_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ManifestVersionId { get; init; }
    [JsonPropertyName("outcome_key"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? OutcomeKey { get; init; }
    [JsonPropertyName("outcome_version_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? OutcomeVersionId { get; init; }
    [JsonPropertyName("safe_error_code"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? SafeErrorCode { get; init; }
}

/// <summary>The fields of the pipeline's <c>alignment.json</c> report that the worker summarizes in the manifest.</summary>
internal sealed record AlignmentReportSummary
{
    [JsonPropertyName("requires_review")] public bool? RequiresReview { get; init; }
    [JsonPropertyName("untimed_words")] public IReadOnlyList<UntimedWord>? UntimedWords { get; init; }
    [JsonPropertyName("cues")] public IReadOnlyList<ReportCue?>? Cues { get; init; }
    [JsonPropertyName("alignment")] public ReportAlignment? Alignment { get; init; }
}

internal sealed record ReportCue([property: JsonPropertyName("start")] double? Start, [property: JsonPropertyName("end")] double? End);

/// <summary>Engine output embedded in the report. Words and duplicates are only counted here; their records are the pipeline's
/// <see cref="EngineWord"/>.</summary>
internal sealed record ReportAlignment
{
    [JsonPropertyName("segments")] public IReadOnlyList<ReportSegment>? Segments { get; init; }
    [JsonPropertyName("engine_duplicate_words")] public IReadOnlyList<EngineWord>? EngineDuplicateWords { get; init; }
}

internal sealed record ReportSegment([property: JsonPropertyName("words"), JsonRequired] IReadOnlyList<EngineWord> Words);

/// <summary><c>ffprobe -of json</c> output.</summary>
internal sealed record ProbeReport
{
    [JsonPropertyName("streams"), JsonRequired] public required IReadOnlyList<ProbeStream> Streams { get; init; }
    [JsonPropertyName("format")] public ProbeFormat? Format { get; init; }
}

internal sealed record ProbeStream
{
    [JsonPropertyName("codec_type")] public string? CodecType { get; init; }
    [JsonPropertyName("codec_name")] public string? CodecName { get; init; }
    [JsonPropertyName("disposition")] public ProbeDisposition? Disposition { get; init; }
}

internal sealed record ProbeDisposition([property: JsonPropertyName("attached_pic")] int? AttachedPic);

internal sealed record ProbeFormat([property: JsonPropertyName("duration")] string? Duration);

/// <summary>ECS task metadata endpoint v4 <c>/task</c> response.</summary>
internal sealed record TaskMetadata([property: JsonPropertyName("TaskARN")] string? TaskArn);

#endregion
