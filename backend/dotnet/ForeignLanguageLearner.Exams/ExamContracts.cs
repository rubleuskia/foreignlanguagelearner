using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Exams;

// ---- Requests. Fields are JsonField<T> so that type errors surface as the contract's field-specific codes, in the order the
// ---- service validates them; unknown fields are collected in Extra and rejected as INVALID_EXAM_REQUEST.

/// <summary>Body of <c>POST /v1/exam-attempts</c>.</summary>
public sealed record CreateAttemptRequest
{
    [JsonPropertyName("attempt_id")] public JsonField<string> AttemptId { get; init; }
    [JsonPropertyName("exam_id")] public JsonField<string> ExamId { get; init; }
    [JsonPropertyName("revision")] public JsonField<string> Revision { get; init; }
    [JsonPropertyName("mode")] public JsonField<string> Mode { get; init; }
    [JsonPropertyName("device_id")] public JsonField<string> DeviceId { get; init; }
    /// <summary>Absent: the package's interactive sections.</summary>
    [JsonPropertyName("section_ids")] public JsonField<List<string>> SectionIds { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }

    public static CreateAttemptRequest Read(JsonObject body) => ExamJson.ReadRequest<CreateAttemptRequest>(body);
}

/// <summary>Body of <c>PUT /v1/exam-attempts/{id}</c> (update) and <c>POST /v1/exam-attempts/{id}/submit</c> (submit).</summary>
public sealed record AttemptChangeRequest
{
    [JsonPropertyName("base_version")] public JsonField<int> BaseVersion { get; init; }
    [JsonPropertyName("change_id")] public JsonField<string> ChangeId { get; init; }
    [JsonPropertyName("device_id")] public JsonField<string> DeviceId { get; init; }
    [JsonPropertyName("takeover")] public JsonField<bool> Takeover { get; init; }
    /// <summary>Update only: answers by item ID, applied in order.</summary>
    [JsonPropertyName("responses")] public JsonField<Dictionary<string, ExamAnswer>> Responses { get; init; }
    [JsonPropertyName("progress")] public JsonField<ProgressChange> Progress { get; init; }
    [JsonPropertyName("state")] public JsonField<string> State { get; init; }
    /// <summary>Submit only: the one section to submit; absent submits every selected section.</summary>
    [JsonPropertyName("section_id")] public JsonField<string> SectionId { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }

    /// <summary>
    /// The request body exactly as sent. The change-ID idempotency digest is defined over the canonical form of the client's
    /// payload, so it is computed from this document rather than from the typed fields.
    /// </summary>
    [JsonIgnore] public JsonObject Payload { get; private init; } = [];

    /// <summary>Reads a change; the change digest could not cover text that is not valid Unicode either.</summary>
    public static AttemptChangeRequest Read(JsonObject body) =>
        ExamJson.ReadRequest<AttemptChangeRequest>(body) with { Payload = (JsonObject)body.DeepClone() };

    internal bool HasOnly(bool submit) => Extra is not { Count: > 0 } &&
        (submit ? !Responses.IsPresent && !Progress.IsPresent && !State.IsPresent : !SectionId.IsPresent);
}

public sealed record ProgressChange
{
    [JsonPropertyName("section_id")] public JsonField<string> SectionId { get; init; }
    [JsonPropertyName("task_id")] public JsonField<string> TaskId { get; init; }
    [JsonPropertyName("audio_cursor_ms")] public JsonField<int> AudioCursorMs { get; init; }
    [JsonPropertyName("elapsed_ms")] public JsonField<Dictionary<string, JsonField<int>>> ElapsedMs { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }

    internal int Count => (SectionId.IsPresent ? 1 : 0) + (TaskId.IsPresent ? 1 : 0) + (AudioCursorMs.IsPresent ? 1 : 0) +
        (ElapsedMs.IsPresent ? 1 : 0) + (Extra?.Count ?? 0);
}

/// <summary>Body of <c>POST /v1/exam-attempts/{id}/assessment/{task_id}</c> (client personal-key assessment).</summary>
public sealed record AssessmentSubmission
{
    [JsonPropertyName("result")] public JsonField<AssessmentResultInput> Result { get; init; }
    [JsonPropertyName("provenance")] public JsonField<ProvenanceInput> Provenance { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }

    public static AssessmentSubmission Read(JsonObject body) => ExamJson.ReadRequest<AssessmentSubmission>(body);

    /// <summary>Exactly <c>result</c> and <c>provenance</c>, both objects.</summary>
    public bool IsComplete => Extra is not { Count: > 0 } && Result.IsValid && Provenance.IsValid;
}

/// <summary>An assessment result: exactly <c>score_units</c> and <c>rationale</c>.</summary>
public sealed record AssessmentResultInput
{
    [JsonPropertyName("score_units")] public JsonField<int> ScoreUnits { get; init; }
    [JsonPropertyName("rationale")] public JsonField<string> Rationale { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }

    /// <summary>A result as returned by the model or stored after validation; anything but an object is not a result.</summary>
    public static AssessmentResultInput Read(JsonElement value) => value.ValueKind == JsonValueKind.Object
        ? ExamJson.Read<AssessmentResultInput>(value) : throw new InvalidAssessmentException("Expected assessment object");

    public static AssessmentResultInput Of(int score, string rationale) =>
        Read(ExamJson.ToElement(new AssessmentScore { ScoreUnits = score, Rationale = rationale }));
}

/// <summary>Provenance as supplied with an assessment; validated into <see cref="AssessmentProvenance"/>.</summary>
public sealed record ProvenanceInput
{
    [JsonPropertyName("provider")] public JsonField<string> Provider { get; init; }
    [JsonPropertyName("mode")] public JsonField<string> Mode { get; init; }
    [JsonPropertyName("model")] public JsonField<string> Model { get; init; }
    [JsonPropertyName("reasoning_effort")] public JsonField<string> ReasoningEffort { get; init; }
    [JsonPropertyName("revision")] public JsonField<string> Revision { get; init; }
    [JsonPropertyName("contract_sha256")] public JsonField<string> ContractSha256 { get; init; }
    [JsonPropertyName("request_id")] public JsonField<string> RequestId { get; init; }
    [JsonPropertyName("request_sha256")] public JsonField<string> RequestSha256 { get; init; }
    [JsonPropertyName("prompt_version")] public JsonField<string> PromptVersion { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }

    public static ProvenanceInput From(AssessmentProvenance provenance) => ExamJson.Read<ProvenanceInput>(ExamJson.ToElement(provenance));

    internal IEnumerable<JsonField<string>> Present =>
        new[] { Provider, Mode, Model, ReasoningEffort, Revision, ContractSha256, RequestId, RequestSha256, PromptVersion }.Where(value => value.IsPresent);

    internal bool HasRequired => Extra is not { Count: > 0 } && Provider.IsPresent && Mode.IsPresent && Model.IsPresent &&
        ReasoningEffort.IsPresent && Revision.IsPresent && ContractSha256.IsPresent;

    internal AssessmentProvenance Validated(AssessmentMode mode) => new()
    {
        Provider = Provider.Value, Mode = mode, Model = Model.Value, ReasoningEffort = ReasoningEffort.Value,
        Revision = Revision.Value, ContractSha256 = ContractSha256.Value,
        RequestId = RequestId.IsPresent ? RequestId.Value : null, RequestSha256 = RequestSha256.IsPresent ? RequestSha256.Value : null,
        PromptVersion = PromptVersion.IsPresent ? PromptVersion.Value : null,
    };
}

// ---- Responses.

/// <summary><c>GET /v1/exams</c>.</summary>
public sealed record ExamCatalog
{
    [JsonPropertyName("schema_version")] public string SchemaVersion { get; init; } = "1.1";
    [JsonPropertyName("exams")] public required IReadOnlyList<ExamCatalogSummary> Exams { get; init; }
}

/// <summary>
/// Catalog row of one exam revision, stored as the catalog record's <c>summary_json</c>. It is read directly from the package's
/// <c>exam.json</c>, which supplies every field except <see cref="DownloadBytes"/>.
/// </summary>
public sealed record ExamCatalogSummary
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("title")] public required string Title { get; init; }
    [JsonPropertyName("language")] public required string Language { get; init; }
    [JsonPropertyName("level")] public required string Level { get; init; }
    [JsonPropertyName("audience")] public required string Audience { get; init; }
    /// <summary>Copied verbatim from the package; the schema requires label and dates and allows further fields (for example year).</summary>
    [JsonPropertyName("session")] public required JsonObject Session { get; init; }
    [JsonPropertyName("interactive_section_ids")] public required IReadOnlyList<string> InteractiveSectionIds { get; init; }
    [JsonPropertyName("sections")] public required IReadOnlyList<ExamCatalogSection> Sections { get; init; }
    [JsonPropertyName("download_bytes")] public long DownloadBytes { get; init; }

    public static ExamCatalogSummary From(JsonObject exam)
    {
        var summary = ExamJson.Read<ExamCatalogSummary>(exam);
        return summary with { DownloadBytes = ExamPaper.Read(exam).Sources.Where(source => source.IsPublic).Sum(source => source.Bytes) };
    }
}

public sealed record ExamCatalogSection
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("title")] public required string Title { get; init; }
    [JsonPropertyName("status"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Status { get; init; }
    [JsonPropertyName("max_score_units")] public required int MaxScoreUnits { get; init; }
    /// <summary>The package may omit it or set it to <c>null</c>; both are kept as given.</summary>
    [JsonPropertyName("time_limit_seconds"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)]
    public JsonOptional<int?> TimeLimitSeconds { get; init; }
}

/// <summary>The active revision of an exam.</summary>
public sealed record ActiveExam(string Id, string Revision);

/// <summary>
/// <c>GET /v1/exams/{id}</c>. <see cref="Exam"/> and <see cref="Audio"/> are the student projections of the package: an allowlist
/// copy of its open presentation fields that keeps each field exactly as present or absent in the package.
/// </summary>
public sealed record StudentPackage
{
    [JsonPropertyName("schema_version")] public string SchemaVersion { get; init; } = "1.1";
    [JsonPropertyName("exam")] public required JsonObject Exam { get; init; }
    [JsonPropertyName("audio")] public required JsonObject? Audio { get; init; }
}

/// <summary>Where a public source can be fetched: a signed S3 URL in the cloud, a local content path in the pilot host.</summary>
public sealed record ExamDownload
{
    [JsonPropertyName("bytes")] public required long Bytes { get; init; }
    [JsonPropertyName("sha256")] public required string Sha256 { get; init; }
    [JsonPropertyName("media_type")] public required string MediaType { get; init; }
    [JsonPropertyName("download_url"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? DownloadUrl { get; init; }
    [JsonPropertyName("expires_in"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? ExpiresIn { get; init; }
    [JsonPropertyName("download_path"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? DownloadPath { get; init; }
}

/// <summary><c>GET /v1/exam-attempts</c>.</summary>
public sealed record AttemptList([property: JsonPropertyName("attempts")] IReadOnlyList<ExamAttempt> Attempts);

/// <summary>
/// <c>GET /v1/exam-attempts/{id}/assessment/{task_id}</c>. Both documents are content-addressed: <c>request_sha256</c> and
/// <c>contract_sha256</c> are fingerprints of their canonical JSON.
/// </summary>
public sealed record AssessmentMaterial
{
    [JsonPropertyName("request")] public required AssessmentRequestDocument Request { get; init; }
    [JsonPropertyName("contract")] public required AssessmentContractDocument Contract { get; init; }
}

/// <summary>A validated assessment score.</summary>
public sealed record AssessmentScore
{
    [JsonPropertyName("score_units")] public required int ScoreUnits { get; init; }
    [JsonPropertyName("rationale")] public required string Rationale { get; init; }
}

/// <summary>Details of a 409 version or device conflict.</summary>
public sealed record AttemptConflictDetails : ExamErrorDetails
{
    [JsonPropertyName("current_version")] public required int CurrentVersion { get; init; }
    [JsonPropertyName("attempt")] public required ExamAttempt Attempt { get; init; }
}

/// <summary>Result of committing an import, stored as the receipt's <c>result_json</c> and returned on replay.</summary>
public sealed record ImportResult
{
    [JsonPropertyName("import_id")] public required string ImportId { get; init; }
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("manifest_digest")] public required string ManifestDigest { get; init; }
    [JsonPropertyName("state")] public string State { get; init; } = "committed";
    [JsonPropertyName("content_unchanged")] public required bool ContentUnchanged { get; init; }
}
