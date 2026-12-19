using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Alignment;

/// <summary>Serializer settings for alignment documents.</summary>
internal static class AlignmentJson
{
    /// <summary>Public wire format (HTTP bodies, S3 manifests and outcomes, worker exit lines): default escaping, explicit nulls kept.</summary>
    public static readonly JsonSerializerOptions Wire = new();

    /// <summary>DynamoDB records: absent optional attributes are not written.</summary>
    public static readonly JsonSerializerOptions Storage = new() { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

    /// <summary>Strict reading of worker documents whose field set is part of the contract.</summary>
    public static readonly JsonSerializerOptions Strict = new() { AllowDuplicateProperties = false };

    public static string Serialize<T>(T value) => JsonSerializer.Serialize(value, Wire);
}

/// <summary>Lifecycle state of an alignment job (<c>status</c> attribute and public field).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<JobStatus>))]
internal enum JobStatus
{
    [JsonStringEnumMemberName("awaiting_upload")] AwaitingUpload,
    [JsonStringEnumMemberName("starting")] Starting,
    [JsonStringEnumMemberName("running")] Running,
    [JsonStringEnumMemberName("cancelling")] Cancelling,
    [JsonStringEnumMemberName("succeeded")] Succeeded,
    [JsonStringEnumMemberName("succeeded_with_review")] SucceededWithReview,
    [JsonStringEnumMemberName("failed")] Failed,
    [JsonStringEnumMemberName("cancelled")] Cancelled,
    [JsonStringEnumMemberName("expired")] Expired,
}

/// <summary>Worker progress reported as the public <c>stage</c> (<c>result_stage</c> attribute).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<WorkerStage>))]
internal enum WorkerStage
{
    [JsonStringEnumMemberName("downloading")] Downloading,
    [JsonStringEnumMemberName("aligning")] Aligning,
    [JsonStringEnumMemberName("validating")] Validating,
    [JsonStringEnumMemberName("uploading")] Uploading,
}

internal static class JobStatuses
{
    public static bool IsActive(this JobStatus status) => status is JobStatus.Starting or JobStatus.Running or JobStatus.Cancelling;
    public static bool IsTerminal(this JobStatus status) => status is JobStatus.Succeeded or JobStatus.SucceededWithReview or
        JobStatus.Failed or JobStatus.Cancelled or JobStatus.Expired;
    public static bool IsSuccess(this JobStatus status) => status is JobStatus.Succeeded or JobStatus.SucceededWithReview;

    /// <summary>Wire name of a status, as stored and returned by the API.</summary>
    public static string Name(this JobStatus status) => JsonSerializer.Serialize(status).Trim('"');
}

/// <summary>
/// Job record, <c>pk=JOB#{job_id}</c>, <c>sk=METADATA</c>, schema version 1. Attributes written at creation are non-nullable; the
/// ones that appear later in the lifecycle (upload, start, worker, finalization, cleanup) are nullable. The key attributes are
/// added and stripped by <see cref="AlignmentRepository"/>.
/// </summary>
internal sealed record AlignmentJob
{
    public const int SchemaVersion1 = 1;

    // Created by POST /alignments.
    [JsonPropertyName("job_id"), JsonRequired] public required string JobId { get; init; }
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = SchemaVersion1;
    [JsonPropertyName("access_token_hash"), JsonRequired] public required string AccessTokenHash { get; init; }
    [JsonPropertyName("created_at"), JsonRequired] public required long CreatedAt { get; init; }
    [JsonPropertyName("updated_at"), JsonRequired] public required long UpdatedAt { get; init; }
    [JsonPropertyName("upload_expires_at"), JsonRequired] public required long UploadExpiresAt { get; init; }
    [JsonPropertyName("delete_after"), JsonRequired] public required long DeleteAfter { get; init; }
    [JsonPropertyName("status"), JsonRequired] public required JobStatus Status { get; init; }
    [JsonPropertyName("revision"), JsonRequired] public required long Revision { get; init; }
    [JsonPropertyName("profile_id"), JsonRequired] public required string ProfileId { get; init; }
    [JsonPropertyName("language"), JsonRequired] public required string Language { get; init; }
    [JsonPropertyName("allow_untimed_words"), JsonRequired] public required bool AllowUntimedWords { get; init; }
    [JsonPropertyName("expected_audio_bytes"), JsonRequired] public required long ExpectedAudioBytes { get; init; }
    [JsonPropertyName("expected_text_bytes"), JsonRequired] public required long ExpectedTextBytes { get; init; }
    [JsonPropertyName("expected_audio_sha256"), JsonRequired] public required string ExpectedAudioSha256 { get; init; }
    [JsonPropertyName("expected_text_sha256"), JsonRequired] public required string ExpectedTextSha256 { get; init; }
    [JsonPropertyName("multipart_upload_id"), JsonRequired] public required string MultipartUploadId { get; init; }
    [JsonPropertyName("completed_parts")] public IReadOnlyList<UploadedPart>? CompletedParts { get; init; }
    [JsonPropertyName("audio_key"), JsonRequired] public required string AudioKey { get; init; }
    [JsonPropertyName("text_key"), JsonRequired] public required string TextKey { get; init; }
    [JsonPropertyName("execution_name"), JsonRequired] public required string ExecutionName { get; init; }
    [JsonPropertyName("cleanup_pending")] public bool? CleanupPending { get; init; }
    /// <summary>Whether the job no longer holds a <c>COUNTER#ACTIVE</c> slot; absent means released.</summary>
    [JsonPropertyName("admission_released")] public bool? AdmissionReleased { get; init; }
    [JsonPropertyName("upload_slot_released")] public bool? UploadSlotReleased { get; init; }
    [JsonPropertyName("upload_complete")] public bool? UploadComplete { get; init; }

    // Owner: the operator subject (operator pilot) or the paid account (paid mode); absent for capability jobs.
    [JsonPropertyName("operator_subject")] public string? OperatorSubject { get; init; }
    [JsonPropertyName("owner_user_id")] public string? OwnerUserId { get; init; }
    [JsonPropertyName("paid_reservation")] public PaidReservation? PaidReservation { get; init; }
    [JsonPropertyName("paid_settled")] public bool? PaidSettled { get; init; }

    // Upload completion.
    [JsonPropertyName("audio_version_id")] public string? AudioVersionId { get; init; }
    [JsonPropertyName("text_version_id")] public string? TextVersionId { get; init; }

    // Start.
    [JsonPropertyName("start_requested_at")] public long? StartRequestedAt { get; init; }
    [JsonPropertyName("canonical_execution_input")] public string? CanonicalExecutionInput { get; init; }
    [JsonPropertyName("state_machine_version_arn")] public string? StateMachineVersionArn { get; init; }
    [JsonPropertyName("admission_day")] public string? AdmissionDay { get; init; }
    [JsonPropertyName("execution_arn")] public string? ExecutionArn { get; init; }
    [JsonPropertyName("cancel_requested_at")] public long? CancelRequestedAt { get; init; }

    // Worker.
    [JsonPropertyName("task_arn")] public string? TaskArn { get; init; }
    [JsonPropertyName("worker_claimed_at")] public long? WorkerClaimedAt { get; init; }
    [JsonPropertyName("result_stage")] public WorkerStage? ResultStage { get; init; }
    [JsonPropertyName("manifest_key")] public string? ManifestKey { get; init; }
    [JsonPropertyName("manifest_version_id")] public string? ManifestVersionId { get; init; }
    [JsonPropertyName("worker_outcome_key")] public string? WorkerOutcomeKey { get; init; }
    [JsonPropertyName("worker_outcome_version_id")] public string? WorkerOutcomeVersionId { get; init; }

    // Finalization.
    [JsonPropertyName("completed_at")] public long? CompletedAt { get; init; }
    [JsonPropertyName("result_expires_at")] public long? ResultExpiresAt { get; init; }
    [JsonPropertyName("error_code")] public string? ErrorCode { get; init; }
    [JsonPropertyName("requires_review")] public bool? RequiresReview { get; init; }
    [JsonPropertyName("counts")] public IReadOnlyDictionary<string, long>? Counts { get; init; }
    [JsonPropertyName("artifacts")] public IReadOnlyDictionary<string, StoredArtifact>? Artifacts { get; init; }
    [JsonPropertyName("diagnostic_artifacts")] public IReadOnlyDictionary<string, StoredArtifact>? DiagnosticArtifacts { get; init; }

    // Cleanup.
    [JsonPropertyName("retained_artifacts_deleted")] public bool? RetainedArtifactsDeleted { get; init; }

    /// <summary>The authenticated owner field for the mode: <c>owner_user_id</c> when paid, otherwise <c>operator_subject</c>.</summary>
    public string? Owner(bool paid) => paid ? OwnerUserId : OperatorSubject;
}

/// <summary>One completed multipart upload part (<c>completed_parts</c> entry and public <c>parts</c> entry).</summary>
internal sealed record UploadedPart(
    [property: JsonPropertyName("part_number")] int PartNumber,
    [property: JsonPropertyName("etag")] string Etag,
    [property: JsonPropertyName("size_bytes")] long SizeBytes);

/// <summary>A versioned object written by the worker: a result artifact or a diagnostic file.</summary>
internal sealed record StoredArtifact
{
    [JsonPropertyName("key")] public string? Key { get; init; }
    [JsonPropertyName("version_id")] public string? VersionId { get; init; }
    [JsonPropertyName("size_bytes")] public long? SizeBytes { get; init; }
    [JsonPropertyName("sha256")] public string? Sha256 { get; init; }

    /// <summary>Unknown fields; the worker manifest contract allows none.</summary>
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>Paid-mode usage reservation stored on the job (<c>paid_reservation</c>) and released or charged at finalization.</summary>
internal sealed record PaidReservation
{
    [JsonPropertyName("user_id")] public string? UserId { get; init; }
    [JsonPropertyName("feature")] public string? Feature { get; init; }
    [JsonPropertyName("period_id")] public string? PeriodId { get; init; }
    [JsonPropertyName("reset_at")] public long? ResetAt { get; init; }
    [JsonPropertyName("policy_version")] public string? PolicyVersion { get; init; }
    [JsonPropertyName("quota_key"), JsonRequired] public required string QuotaKey { get; init; }
    [JsonPropertyName("release_keys"), JsonRequired] public required IReadOnlyList<string> ReleaseKeys { get; init; }
    [JsonPropertyName("settled")] public bool? Settled { get; init; }
}

/// <summary>Idempotency record, <c>pk=IDEMP#{access_token_hash}</c>, <c>sk={idempotency key}</c>.</summary>
internal sealed record IdempotencyRecord
{
    [JsonPropertyName("job_id"), JsonRequired] public required string JobId { get; init; }
    [JsonPropertyName("request_hash"), JsonRequired] public required string RequestHash { get; init; }
    [JsonPropertyName("delete_after")] public long DeleteAfter { get; init; }
}

/// <summary>Capability binding, <c>pk=TOKEN#{access_token_hash}</c>, <c>sk=BINDING</c>: one job per capability.</summary>
internal sealed record TokenBinding
{
    [JsonPropertyName("job_id"), JsonRequired] public required string JobId { get; init; }
    [JsonPropertyName("idempotency_key"), JsonRequired] public required string IdempotencyKey { get; init; }
    [JsonPropertyName("delete_after")] public long DeleteAfter { get; init; }
}

/// <summary>Admission counter, <c>pk=COUNTER#{name}</c>, <c>sk=VALUE</c>; daily counters also carry <c>delete_after</c>.</summary>
internal sealed record AdmissionCounter
{
    [JsonPropertyName("count")] public long Count { get; init; }
    [JsonPropertyName("delete_after")] public long? DeleteAfter { get; init; }
}

/// <summary>Names of the admission counters.</summary>
internal static class Counters
{
    public const string Active = "ACTIVE";
    public const string Uploads = "UPLOADS";
    public static string Jobs(string day) => $"JOBS#{day}";
    public static string Starts(string day) => $"STARTS#{day}";
}

/// <summary>Fields written by the finalization: the validated manifest summary or the safe diagnostic pointers of a failure.</summary>
internal sealed record JobResult
{
    [JsonPropertyName("manifest_key")] public string? ManifestKey { get; init; }
    [JsonPropertyName("manifest_version_id")] public string? ManifestVersionId { get; init; }
    [JsonPropertyName("requires_review")] public bool? RequiresReview { get; init; }
    [JsonPropertyName("counts")] public IReadOnlyDictionary<string, long>? Counts { get; init; }
    [JsonPropertyName("artifacts")] public IReadOnlyDictionary<string, StoredArtifact>? Artifacts { get; init; }
    [JsonPropertyName("diagnostic_artifacts")] public IReadOnlyDictionary<string, StoredArtifact>? DiagnosticArtifacts { get; init; }
}

/// <summary>Projection of a paid account (billing <c>accounts</c> table) read by alignment.</summary>
internal sealed record PaidAccount
{
    [JsonPropertyName("user_id")] public string? UserId { get; init; }
    [JsonPropertyName("state")] public string? State { get; init; }
    [JsonPropertyName("chain_ids")] public IReadOnlyList<string>? ChainIds { get; init; }
    [JsonPropertyName("valid_after")] public long? ValidAfter { get; init; }
    public bool IsActive => State == "active";
}

/// <summary>Projection of a verified subscription chain (billing <c>subscriptions</c> table) read by alignment.</summary>
internal sealed record PaidSubscription
{
    [JsonPropertyName("chain_key"), JsonRequired] public required string ChainKey { get; init; }
    [JsonPropertyName("user_id"), JsonRequired] public required string UserId { get; init; }
    [JsonPropertyName("status"), JsonRequired] public required string Status { get; init; }
    [JsonPropertyName("product_id"), JsonRequired] public required string ProductId { get; init; }
    [JsonPropertyName("access_expires_at"), JsonRequired] public required long AccessExpiresAt { get; init; }
    [JsonPropertyName("verified_at"), JsonRequired] public required long VerifiedAt { get; init; }
    [JsonPropertyName("revision"), JsonRequired] public required long Revision { get; init; }
}
