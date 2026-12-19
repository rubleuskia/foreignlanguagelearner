using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Exams;

[JsonConverter(typeof(JsonStringEnumConverter<ExamMode>))]
public enum ExamMode
{
    [JsonStringEnumMemberName("exam")] Exam,
    [JsonStringEnumMemberName("training")] Training,
}

/// <summary>Lifecycle state of an attempt (<c>state</c>).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<AttemptState>))]
public enum AttemptState
{
    [JsonStringEnumMemberName("in_progress")] InProgress,
    [JsonStringEnumMemberName("interrupted")] Interrupted,
    [JsonStringEnumMemberName("grading_pending")] GradingPending,
    [JsonStringEnumMemberName("graded")] Graded,
}

/// <summary>Why a section was submitted (<c>section_submission_reasons</c> values).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<SubmissionReason>))]
public enum SubmissionReason
{
    [JsonStringEnumMemberName("user")] User,
    [JsonStringEnumMemberName("deadline")] Deadline,
}

/// <summary>
/// Attempt document, schema version 1: stored as the attempt record's <c>data_json</c> and returned, as a snapshot, by every attempt
/// endpoint. Property order is the wire order. <see cref="CreationFingerprint"/> exists only in storage and
/// <see cref="ServerTime"/> only in snapshots.
/// </summary>
public sealed class ExamAttempt
{
    [JsonPropertyName("id")] public required string Id { get; set; }
    [JsonPropertyName("owner_id")] public required string OwnerId { get; set; }
    [JsonPropertyName("exam_id")] public required string ExamId { get; set; }
    [JsonPropertyName("revision")] public required string Revision { get; set; }
    [JsonPropertyName("mode")] public required ExamMode Mode { get; set; }
    [JsonPropertyName("device_id")] public required string DeviceId { get; set; }
    [JsonPropertyName("active_device_id")] public required string ActiveDeviceId { get; set; }
    [JsonPropertyName("section_ids")] public required List<string> SectionIds { get; set; }
    [JsonPropertyName("version")] public required int Version { get; set; }
    [JsonPropertyName("state")] public required AttemptState State { get; set; }
    /// <summary>Answers by item ID, in the order they were first given.</summary>
    [JsonPropertyName("responses")] public required Dictionary<string, ExamAnswer> Responses { get; set; }
    [JsonPropertyName("progress")] public required AttemptProgress Progress { get; set; }
    [JsonPropertyName("submitted_section_ids")] public required List<string> SubmittedSectionIds { get; set; }
    [JsonPropertyName("section_submission_reasons")] public required Dictionary<string, SubmissionReason> SectionSubmissionReasons { get; set; }
    /// <summary>ISO-8601 UTC timestamps by section ID.</summary>
    [JsonPropertyName("section_started_at")] public required Dictionary<string, string> SectionStartedAt { get; set; }
    /// <summary>ISO-8601 UTC deadlines by section ID; only timed sections of exam-mode attempts.</summary>
    [JsonPropertyName("section_deadlines")] public required Dictionary<string, string> SectionDeadlines { get; set; }
    [JsonPropertyName("assessments")] public required Dictionary<string, TaskAssessment> Assessments { get; set; }
    /// <summary>Grading of the submitted sections; <c>null</c> until the first submission.</summary>
    [JsonPropertyName("result")] public ExamResult? Result { get; set; }
    [JsonPropertyName("created_at")] public required string CreatedAt { get; set; }
    [JsonPropertyName("updated_at")] public required string UpdatedAt { get; set; }
    [JsonPropertyName("started_at")] public required string StartedAt { get; set; }
    /// <summary>Fingerprint of the creation request; detects reuse of an attempt ID for a different attempt.</summary>
    [JsonPropertyName("creation_fingerprint"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? CreationFingerprint { get; set; }
    [JsonPropertyName("server_time"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? ServerTime { get; set; }

    public ExamAttempt Clone() => JsonSerializer.Deserialize<ExamAttempt>(JsonSerializer.SerializeToUtf8Bytes(this, ExamJson.Options), ExamJson.Options)!;
}

public sealed class AttemptProgress
{
    [JsonPropertyName("section_id")] public required string SectionId { get; set; }
    [JsonPropertyName("task_id")] public required string TaskId { get; set; }
    [JsonPropertyName("audio_cursor_ms")] public required int AudioCursorMs { get; set; }
    /// <summary>Elapsed time by section ID.</summary>
    [JsonPropertyName("elapsed_ms")] public required Dictionary<string, int> ElapsedMs { get; set; }
}

/// <summary>Who produced a task assessment (<c>origin</c>).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<AssessmentOrigin>))]
public enum AssessmentOrigin
{
    [JsonStringEnumMemberName("server_provider")] ServerProvider,
    [JsonStringEnumMemberName("client_personal_key")] ClientPersonalKey,
}

/// <summary>Credential route of an assessment (<c>provenance.mode</c>).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<AssessmentMode>))]
public enum AssessmentMode
{
    [JsonStringEnumMemberName("personalKey")] PersonalKey,
    [JsonStringEnumMemberName("subscription")] Subscription,
    [JsonStringEnumMemberName("operator")] Operator,
}

/// <summary>An AI task assessment recorded in <see cref="ExamAttempt.Assessments"/>.</summary>
public sealed record TaskAssessment
{
    [JsonPropertyName("score_units")] public required int ScoreUnits { get; init; }
    [JsonPropertyName("rationale")] public required string Rationale { get; init; }
    [JsonPropertyName("task_id")] public required string TaskId { get; init; }
    [JsonPropertyName("origin")] public required AssessmentOrigin Origin { get; init; }
    [JsonPropertyName("provenance")] public required AssessmentProvenance Provenance { get; init; }
    /// <summary>
    /// The contract's evidence references, copied verbatim from the package (open package schema: <c>source_id</c>, <c>page</c>
    /// and whatever else the source reference carries).
    /// </summary>
    [JsonPropertyName("source_refs")] public required IReadOnlyList<JsonElement>? SourceRefs { get; init; }
}

/// <summary>How an assessment was produced. Every field is a string of at most 500 characters.</summary>
public sealed record AssessmentProvenance
{
    [JsonPropertyName("provider")] public required string Provider { get; init; }
    [JsonPropertyName("mode")] public required AssessmentMode Mode { get; init; }
    [JsonPropertyName("model")] public required string Model { get; init; }
    [JsonPropertyName("reasoning_effort")] public required string ReasoningEffort { get; init; }
    [JsonPropertyName("revision")] public required string? Revision { get; init; }
    [JsonPropertyName("contract_sha256")] public required string? ContractSha256 { get; init; }
    [JsonPropertyName("request_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? RequestId { get; init; }
    [JsonPropertyName("request_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? RequestSha256 { get; init; }
    [JsonPropertyName("prompt_version"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? PromptVersion { get; init; }
}

[JsonConverter(typeof(JsonStringEnumConverter<SectionGradeStatus>))]
public enum SectionGradeStatus
{
    [JsonStringEnumMemberName("pending")] Pending,
    [JsonStringEnumMemberName("graded")] Graded,
}

[JsonConverter(typeof(JsonStringEnumConverter<ItemGradeStatus>))]
public enum ItemGradeStatus
{
    [JsonStringEnumMemberName("assessed_at_task_level")] AssessedAtTaskLevel,
    [JsonStringEnumMemberName("pending_ai")] PendingAi,
    [JsonStringEnumMemberName("pending_manual")] PendingManual,
    [JsonStringEnumMemberName("correct")] Correct,
    [JsonStringEnumMemberName("partial")] Partial,
    [JsonStringEnumMemberName("incorrect")] Incorrect,
}

/// <summary>Grading of the submitted sections (<c>result</c>).</summary>
public sealed record ExamResult
{
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("ai_integration")] public string AiIntegration { get; init; } = "pending_or_completed";
    [JsonPropertyName("sections")] public required IReadOnlyList<SectionResult> Sections { get; init; }
}

public sealed record SectionResult
{
    [JsonPropertyName("section_id")] public required string SectionId { get; init; }
    [JsonPropertyName("status")] public required SectionGradeStatus Status { get; init; }
    /// <summary>Total score; <c>null</c> while any item awaits AI or manual grading.</summary>
    [JsonPropertyName("score_units")] public required int? ScoreUnits { get; init; }
    [JsonPropertyName("objective_score_units")] public required int ObjectiveScoreUnits { get; init; }
    [JsonPropertyName("max_score_units")] public required int MaxScoreUnits { get; init; }
    [JsonPropertyName("items")] public required IReadOnlyList<ItemResult> Items { get; init; }
    [JsonPropertyName("task_assessments")] public required IReadOnlyList<TaskAssessment> TaskAssessments { get; init; }
}

public sealed record ItemResult
{
    [JsonPropertyName("item_id")] public required string ItemId { get; init; }
    [JsonPropertyName("task_id")] public required string TaskId { get; init; }
    [JsonPropertyName("max_score_units")] public required int? MaxScoreUnits { get; init; }
    /// <summary>Only for <c>token_membership</c> items.</summary>
    [JsonPropertyName("matched_token_count"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MatchedTokenCount { get; init; }
    [JsonPropertyName("status")] public required ItemGradeStatus Status { get; init; }
    /// <summary><c>null</c> for items graded at task level or still pending.</summary>
    [JsonPropertyName("awarded_score_units")] public required int? AwardedScoreUnits { get; init; }
}
