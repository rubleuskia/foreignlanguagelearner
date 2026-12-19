using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Exams.Packages;

namespace ForeignLanguageLearner.Exams.Authoring;

// Wire and storage models of the admin mode (docs/EXAM_ADMIN_API.md). Every property names its JSON field, so the host's naming
// policy never applies. Fields written as explicit null keep their key; optional fields that are omitted say so.

// ---- Site database records -------------------------------------------------------------------

public sealed record CanonicalPin(string ExamId, string Revision, string PinnedBy, DateTimeOffset PinnedAt);

[JsonConverter(typeof(JsonStringEnumConverter<NoteKind>))]
public enum NoteKind
{
    [JsonStringEnumMemberName("question")] Question,
    [JsonStringEnumMemberName("info")] Info,
    [JsonStringEnumMemberName("issue")] Issue,
}

[JsonConverter(typeof(JsonStringEnumConverter<NoteStatus>))]
public enum NoteStatus
{
    [JsonStringEnumMemberName("open")] Open,
    [JsonStringEnumMemberName("resolved")] Resolved,
}

/// <summary>A review note on an element of a revision; stored as the note's <c>data_json</c> and returned as is.</summary>
public sealed record AdminNote
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("target")] public required string Target { get; init; }
    [JsonPropertyName("kind")] public required NoteKind Kind { get; init; }
    [JsonPropertyName("text")] public required string Text { get; init; }
    [JsonPropertyName("status")] public required NoteStatus Status { get; init; }
    [JsonPropertyName("author")] public required string Author { get; init; }
    [JsonPropertyName("created_at")] public required string CreatedAt { get; init; }
    [JsonPropertyName("updated_at")] public required string UpdatedAt { get; init; }
}

[JsonConverter(typeof(JsonStringEnumConverter<DraftState>))]
public enum DraftState
{
    [JsonStringEnumMemberName("open")] Open,
    [JsonStringEnumMemberName("discarded")] Discarded,
    [JsonStringEnumMemberName("published")] Published,
}

/// <summary>
/// An edit of a revision. The metadata is stored as <c>meta_json</c> (the record without <see cref="Content"/>); the content separately.
/// </summary>
public sealed record AdminDraft
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("base_revision")] public required string BaseRevision { get; init; }
    [JsonPropertyName("base_variant")] public required string BaseVariant { get; init; }
    [JsonPropertyName("version")] public required int Version { get; init; }
    [JsonPropertyName("state")] public required DraftState State { get; init; }
    /// <summary>
    /// The JSON Patch target <c>{"exam": …, "audio": …}</c>: the package documents being edited, of open shape (RFC 6902 operations
    /// may put any JSON anywhere in them). Absent in draft lists and in the discard response.
    /// </summary>
    [JsonPropertyName("content"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public JsonObject? Content { get; init; }
    [JsonPropertyName("validation")] public required DraftValidationReport Validation { get; init; }
    [JsonPropertyName("published_revision")] public string? PublishedRevision { get; init; }
    [JsonPropertyName("created_by")] public required string CreatedBy { get; init; }
    [JsonPropertyName("created_at")] public required string CreatedAt { get; init; }
    [JsonPropertyName("updated_at")] public required string UpdatedAt { get; init; }

    /// <summary>The draft's exam document.</summary>
    [JsonIgnore] public JsonObject Exam => Content?["exam"] as JsonObject ?? throw new ExamException("INVALID_DRAFT");
    /// <summary>The draft's audio document, if it is an object.</summary>
    [JsonIgnore] public JsonObject? Audio => Content?["audio"] as JsonObject;

    /// <summary>A new draft document: detached copies of the package's exam and audio.</summary>
    public static JsonObject NewContent(JsonObject exam, JsonObject? audio) => new() { ["exam"] = exam.DeepClone(), ["audio"] = audio?.DeepClone() };
}

/// <summary>Result of running the schema and import rules on draft content.</summary>
public sealed record DraftValidationReport(
    [property: JsonPropertyName("valid")] bool Valid,
    [property: JsonPropertyName("errors")] IReadOnlyList<ValidationIssue> Errors);

/// <summary>An audit log entry; <see cref="Details"/> depends on the action.</summary>
public sealed record AuditEntry
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("at")] public required string At { get; init; }
    [JsonPropertyName("actor")] public required string Actor { get; init; }
    [JsonPropertyName("action")] public required string Action { get; init; }
    [JsonPropertyName("target")] public required string Target { get; init; }
    [JsonPropertyName("details")] public required AuditDetails Details { get; init; }
}

/// <summary>Details of an audit entry: only the fields of its action are written.</summary>
public sealed record AuditDetails
{
    public static readonly AuditDetails None = new();

    [JsonPropertyName("note_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? NoteId { get; init; }
    [JsonPropertyName("kind"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public NoteKind? Kind { get; init; }
    [JsonPropertyName("status"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public NoteStatus? Status { get; init; }
    [JsonPropertyName("draft_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? DraftId { get; init; }
    [JsonPropertyName("version"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Version { get; init; }
    [JsonPropertyName("paths"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<string>? Paths { get; init; }
    [JsonPropertyName("revision"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Revision { get; init; }
    [JsonPropertyName("variant"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Variant { get; init; }
    [JsonPropertyName("base_revision"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? BaseRevision { get; init; }
    [JsonPropertyName("retired_ids"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? RetiredIds { get; init; }
}

// ---- Requests. Fields are JsonField<T> so that a missing or mistyped field is reported with the contract's error code; unknown
// ---- fields are collected in Extra and rejected as INVALID_EXAM_REQUEST.

/// <summary>Common checks of admin request bodies.</summary>
public abstract record AdminRequest
{
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }

    /// <summary>Rejects unknown fields and missing required ones.</summary>
    internal void RequireFields(params bool[] required)
    {
        if (Extra is { Count: > 0 } || required.Any(present => !present)) throw new ExamException("INVALID_EXAM_REQUEST");
    }

    /// <summary>A required string field; any other JSON value is reported with the field name.</summary>
    internal static string Required(JsonField<string> value, string field) =>
        value.TryGet(out var text) ? text : throw new ExamException("INVALID_EXAM_REQUEST", 400, new FieldErrorDetails(field));
}

/// <summary>Body of <c>POST /v1/admin/exams/{id}/notes</c>.</summary>
public sealed record CreateNoteRequest : AdminRequest
{
    [JsonPropertyName("revision")] public JsonField<string> Revision { get; init; }
    [JsonPropertyName("target")] public JsonField<string> Target { get; init; }
    [JsonPropertyName("kind")] public JsonField<string> Kind { get; init; }
    [JsonPropertyName("text")] public JsonField<string> Text { get; init; }
}

/// <summary>Body of <c>PATCH /v1/admin/exams/{id}/notes/{note_id}</c>: at least one of the fields.</summary>
public sealed record UpdateNoteRequest : AdminRequest
{
    [JsonPropertyName("status")] public JsonField<string> Status { get; init; }
    [JsonPropertyName("text")] public JsonField<string> Text { get; init; }
}

/// <summary>Body of <c>PUT /v1/admin/exams/{id}/canonical</c>.</summary>
public sealed record PinRequest : AdminRequest
{
    [JsonPropertyName("revision")] public JsonField<string> Revision { get; init; }
}

/// <summary>Body of <c>POST /v1/admin/exams/{id}/drafts</c>.</summary>
public sealed record CreateDraftRequest : AdminRequest
{
    [JsonPropertyName("base_revision")] public JsonField<string> BaseRevision { get; init; }
}

/// <summary>Body of <c>PUT /v1/admin/exams/{id}/drafts/{draft_id}</c>.</summary>
public sealed record UpdateDraftRequest : AdminRequest
{
    [JsonPropertyName("expected_version")] public JsonField<int> ExpectedVersion { get; init; }
    /// <summary>RFC 6902 operations; their values are arbitrary JSON put into the open draft document.</summary>
    [JsonPropertyName("operations")] public JsonField<JsonArray> Operations { get; init; }
}

/// <summary>Body of <c>POST /v1/admin/exams/{id}/drafts/{draft_id}/publish</c>: empty for the dry-run, all fields for the commit.</summary>
public sealed record PublishRequest : AdminRequest
{
    [JsonPropertyName("import_id")] public JsonField<string> ImportId { get; init; }
    [JsonPropertyName("manifest_digest")] public JsonField<string> ManifestDigest { get; init; }
    [JsonPropertyName("transaction_id")] public JsonField<string> TransactionId { get; init; }

    [JsonIgnore] public bool IsEmpty => Extra is not { Count: > 0 } && !ImportId.IsPresent && !ManifestDigest.IsPresent && !TransactionId.IsPresent;
}

// ---- Responses -------------------------------------------------------------------------------

public sealed record AdminSession(
    [property: JsonPropertyName("admin")] bool Admin,
    [property: JsonPropertyName("user")] string User);

public sealed record NoteList([property: JsonPropertyName("notes")] IReadOnlyList<AdminNote> Notes);

public sealed record DraftList([property: JsonPropertyName("drafts")] IReadOnlyList<AdminDraft> Drafts);

public sealed record AuditLogView([property: JsonPropertyName("events")] IReadOnlyList<AuditEntry> Events);

/// <summary>A revision's package as the admin sees it.</summary>
public sealed record AdminPackageView
{
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("variant")] public required string Variant { get; init; }
    [JsonPropertyName("origin")] public required VariantOrigin Origin { get; init; }
    [JsonPropertyName("based_on")] public required string? BasedOn { get; init; }
    /// <summary>The package's exam document as stored.</summary>
    [JsonPropertyName("exam")] public required JsonObject Exam { get; init; }
    /// <summary>The package's audio document as stored.</summary>
    [JsonPropertyName("audio")] public required JsonObject? Audio { get; init; }
    [JsonPropertyName("files")] public required IReadOnlyList<string> Files { get; init; }
    [JsonPropertyName("system_notes")] public required IReadOnlyList<SystemNote> SystemNotes { get; init; }
    [JsonPropertyName("summary")] public required PackageSummaryDocument Summary { get; init; }
}

/// <summary>What a student would receive: the public projections of the package documents.</summary>
public sealed record StudentView(
    [property: JsonPropertyName("exam")] JsonObject Exam,
    [property: JsonPropertyName("audio")] JsonObject? Audio);

/// <summary>A signed, short-lived link to a package file.</summary>
public sealed record AssetLink(
    [property: JsonPropertyName("url")] string Url,
    [property: JsonPropertyName("media_type")] string MediaType,
    [property: JsonPropertyName("bytes")] long? Bytes,
    [property: JsonPropertyName("expires_in")] int ExpiresIn);

/// <summary>The <c>exam-admin-export/1</c> document of a revision.</summary>
public sealed record AdminExport
{
    [JsonPropertyName("format")] public string Format { get; init; } = "exam-admin-export/1";
    [JsonPropertyName("exported_at")] public required string ExportedAt { get; init; }
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("variant")] public required string Variant { get; init; }
    [JsonPropertyName("based_on")] public required string? BasedOn { get; init; }
    /// <summary>The package documents as stored.</summary>
    [JsonPropertyName("exam")] public required JsonObject Exam { get; init; }
    [JsonPropertyName("audio")] public required JsonObject? Audio { get; init; }
    [JsonPropertyName("artifact_manifest")] public required JsonObject ArtifactManifest { get; init; }
    [JsonPropertyName("notes")] public required IReadOnlyList<AdminNote> Notes { get; init; }
    [JsonPropertyName("canonical")] public required PinView? Canonical { get; init; }
}

public sealed record PinView(
    [property: JsonPropertyName("revision")] string Revision,
    [property: JsonPropertyName("pinned_by")] string PinnedBy,
    [property: JsonPropertyName("pinned_at")] string PinnedAt);

/// <summary>Dry-run report of an admin publication: the import preview of the built package plus the draft it comes from.</summary>
public sealed record AdminDryRunReport
{
    [JsonPropertyName("import_id")] public required string ImportId { get; init; }
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("manifest_digest")] public required string ManifestDigest { get; init; }
    [JsonPropertyName("content_digest")] public required string ContentDigest { get; init; }
    [JsonPropertyName("summary")] public required ImportSummary Summary { get; init; }
    [JsonPropertyName("action")] public required string Action { get; init; }
    [JsonPropertyName("errors")] public required string[] Errors { get; init; }
    [JsonPropertyName("warnings")] public required string[] Warnings { get; init; }
    [JsonPropertyName("base_revision")] public required string BaseRevision { get; init; }
    [JsonPropertyName("draft_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? DraftId { get; init; }
    [JsonPropertyName("draft_version"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? DraftVersion { get; init; }

    public static AdminDryRunReport From(ImportPreview preview, string baseRevision) => new()
    {
        ImportId = preview.ImportId ?? throw new ExamException("EXAM_IMPORT_NOT_FOUND", 404), ExamId = preview.ExamId, Revision = preview.Revision,
        ManifestDigest = preview.ManifestDigest, ContentDigest = preview.ContentDigest, Summary = preview.Summary, Action = preview.Action,
        Errors = preview.Errors, Warnings = preview.Warnings, BaseRevision = baseRevision,
    };
}

/// <summary>Commit result of an admin publication: the import result plus the admin variant and its base revision.</summary>
public sealed record AdminPublishResult
{
    [JsonPropertyName("import_id")] public required string ImportId { get; init; }
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("manifest_digest")] public required string ManifestDigest { get; init; }
    [JsonPropertyName("state")] public required string State { get; init; }
    [JsonPropertyName("content_unchanged")] public required bool ContentUnchanged { get; init; }
    [JsonPropertyName("variant")] public required string Variant { get; init; }
    [JsonPropertyName("based_on")] public required string BasedOn { get; init; }
}

// ---- Dashboard index ---------------------------------------------------------------------------

[JsonConverter(typeof(JsonStringEnumConverter<VariantOrigin>))]
public enum VariantOrigin
{
    /// <summary>A digitizer package from ExamSources.</summary>
    [JsonStringEnumMemberName("sources")] Sources,
    /// <summary>A revision imported into the site database.</summary>
    [JsonStringEnumMemberName("store")] Store,
    /// <summary>A revision published from an admin draft.</summary>
    [JsonStringEnumMemberName("admin")] Admin,
}

[JsonConverter(typeof(JsonStringEnumConverter<CanonicalMode>))]
public enum CanonicalMode
{
    [JsonStringEnumMemberName("pinned")] Pinned,
    [JsonStringEnumMemberName("auto")] Auto,
}

/// <summary>The dashboard index (<c>GET /v1/admin/exams</c>, <c>admin-index</c>).</summary>
public sealed record AdminIndexDocument
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("generated_at")] public required string GeneratedAt { get; init; }
    [JsonPropertyName("exams")] public required IReadOnlyList<AdminIndexEntry> Exams { get; init; }
    /// <summary>Number of exams before filtering; only in the HTTP response.</summary>
    [JsonPropertyName("total"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Total { get; init; }
}

/// <summary>One exam of the dashboard with its canonical package.</summary>
public sealed record AdminIndexEntry
{
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("title")] public required string? Title { get; init; }
    [JsonPropertyName("level")] public required string? Level { get; init; }
    [JsonPropertyName("audience")] public required string? Audience { get; init; }
    /// <summary>The exam's <c>session</c> object copied from the package as it is.</summary>
    [JsonPropertyName("session")] public required JsonElement? Session { get; init; }
    [JsonPropertyName("deferred")] public required bool Deferred { get; init; }
    [JsonPropertyName("variants")] public required IReadOnlyList<VariantDescription> Variants { get; init; }
    [JsonPropertyName("canonical")] public required CanonicalState Canonical { get; init; }
    [JsonPropertyName("published_revision")] public required string? PublishedRevision { get; init; }
    [JsonPropertyName("receipt_revision")] public required string? ReceiptRevision { get; init; }
    [JsonPropertyName("published_variant")] public required string? PublishedVariant { get; init; }
    [JsonPropertyName("progress_divergence")] public required bool ProgressDivergence { get; init; }
    [JsonPropertyName("review")] public required PackageReview Review { get; init; }
    [JsonPropertyName("sections")] public required IReadOnlyList<SectionSummary> Sections { get; init; }
    [JsonPropertyName("counts")] public required IndexCounts Counts { get; init; }
    [JsonPropertyName("audio")] public required AudioSummary Audio { get; init; }
    [JsonPropertyName("open_drafts")] public required int OpenDrafts { get; init; }

    /// <summary>The session's <c>label</c> as text, for the free-text filter.</summary>
    [JsonIgnore] public string SessionLabel => Session is { ValueKind: JsonValueKind.Object } session && session.TryGetProperty("label", out var label)
        && label.ValueKind != JsonValueKind.Null ? ExamJson.Display(label) : "";
}

public sealed record VariantDescription
{
    [JsonPropertyName("variant")] public required string Variant { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("origin")] public required VariantOrigin Origin { get; init; }
    [JsonPropertyName("date")] public required string? Date { get; init; }
    [JsonPropertyName("modified_at")] public required string? ModifiedAt { get; init; }
    [JsonPropertyName("review_state")] public required string? ReviewState { get; init; }
    [JsonPropertyName("published")] public required bool Published { get; init; }
    [JsonPropertyName("based_on")] public required string? BasedOn { get; init; }
}

public sealed record VariantReference(
    [property: JsonPropertyName("variant")] string Variant,
    [property: JsonPropertyName("revision")] string Revision,
    [property: JsonPropertyName("origin")] VariantOrigin Origin);

/// <summary>Which package is canonical, why, and whether a newer one exists.</summary>
public sealed record CanonicalState
{
    [JsonPropertyName("variant")] public required string Variant { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("origin")] public required VariantOrigin Origin { get; init; }
    [JsonPropertyName("mode")] public required CanonicalMode Mode { get; init; }
    [JsonPropertyName("pinned_by")] public required string? PinnedBy { get; init; }
    [JsonPropertyName("pinned_at")] public required string? PinnedAt { get; init; }
    /// <summary>The revision of a pin that names no existing variant.</summary>
    [JsonPropertyName("stale_pin")] public required string? StalePin { get; init; }
    [JsonPropertyName("auto_variant")] public required string AutoVariant { get; init; }
    [JsonPropertyName("auto_revision")] public required string AutoRevision { get; init; }
    [JsonPropertyName("newer")] public required VariantReference? Newer { get; init; }
}

/// <summary>Package counters plus the exam's open notes.</summary>
public sealed record IndexCounts
{
    [JsonPropertyName("items")] public required int Items { get; init; }
    [JsonPropertyName("manual")] public required int Manual { get; init; }
    [JsonPropertyName("ai")] public required int Ai { get; init; }
    [JsonPropertyName("ambiguous")] public required int Ambiguous { get; init; }
    [JsonPropertyName("unresolved_source_notes")] public required int UnresolvedSourceNotes { get; init; }
    [JsonPropertyName("system_blockers")] public required int SystemBlockers { get; init; }
    [JsonPropertyName("system_warnings")] public required int SystemWarnings { get; init; }
    [JsonPropertyName("open_questions")] public required int OpenQuestions { get; init; }
    [JsonPropertyName("open_info")] public required int OpenInfo { get; init; }
    [JsonPropertyName("open_issues")] public required int OpenIssues { get; init; }
}

// ---- Package summary (stored as the revision's admin_summary_json in AWS) --------------------------

[JsonConverter(typeof(JsonStringEnumConverter<Severity>))]
public enum Severity
{
    [JsonStringEnumMemberName("blocker")] Blocker,
    [JsonStringEnumMemberName("warning")] Warning,
    [JsonStringEnumMemberName("info")] Info,
}

/// <summary>Dashboard summary of one package: header, review, sections, counters, audio.</summary>
public sealed record PackageSummaryDocument
{
    [JsonPropertyName("exam_id")] public required string? ExamId { get; init; }
    [JsonPropertyName("title")] public required string? Title { get; init; }
    [JsonPropertyName("level")] public required string? Level { get; init; }
    [JsonPropertyName("audience")] public required string? Audience { get; init; }
    /// <summary>The exam's <c>session</c> object copied from the package as it is.</summary>
    [JsonPropertyName("session")] public required JsonElement? Session { get; init; }
    [JsonPropertyName("review")] public required PackageReview Review { get; init; }
    [JsonPropertyName("sections")] public required IReadOnlyList<SectionSummary> Sections { get; init; }
    [JsonPropertyName("counts")] public required PackageCounts Counts { get; init; }
    [JsonPropertyName("audio")] public required AudioSummary Audio { get; init; }
}

public sealed record PackageReview
{
    [JsonPropertyName("state")] public required string? State { get; init; }
    [JsonPropertyName("state_title")] public required string StateTitle { get; init; }
    [JsonPropertyName("ready_for_import")] public required bool ReadyForImport { get; init; }
    [JsonPropertyName("human_listening_review_performed")] public required bool HumanListeningReviewPerformed { get; init; }
    [JsonPropertyName("flags")] public required IReadOnlyList<FlagReference> Flags { get; init; }
}

public sealed record FlagReference(
    [property: JsonPropertyName("code")] string Code,
    [property: JsonPropertyName("severity")] Severity Severity,
    [property: JsonPropertyName("title")] string Title);

public sealed record SectionSummary
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("title")] public required string? Title { get; init; }
    [JsonPropertyName("status")] public required string? Status { get; init; }
    [JsonPropertyName("note")] public required string? Note { get; init; }
    [JsonPropertyName("max_score_source_status")] public required string? MaxScoreSourceStatus { get; init; }
    [JsonPropertyName("interactive")] public required bool Interactive { get; init; }
    [JsonPropertyName("task_count")] public required int TaskCount { get; init; }
    [JsonPropertyName("item_count")] public required int ItemCount { get; init; }
    [JsonPropertyName("blockers")] public required int Blockers { get; init; }
    [JsonPropertyName("warnings")] public required int Warnings { get; init; }
}

public sealed record PackageCounts
{
    [JsonPropertyName("items")] public required int Items { get; init; }
    [JsonPropertyName("manual")] public required int Manual { get; init; }
    [JsonPropertyName("ai")] public required int Ai { get; init; }
    [JsonPropertyName("ambiguous")] public required int Ambiguous { get; init; }
    [JsonPropertyName("unresolved_source_notes")] public required int UnresolvedSourceNotes { get; init; }
    [JsonPropertyName("system_blockers")] public required int SystemBlockers { get; init; }
    [JsonPropertyName("system_warnings")] public required int SystemWarnings { get; init; }
}

public sealed record AudioSummary(
    [property: JsonPropertyName("review_status")] string? ReviewStatus,
    [property: JsonPropertyName("task_count")] int TaskCount);

/// <summary>A review state recorded in a package, shown to the admin as a system note.</summary>
public sealed record SystemNote(
    [property: JsonPropertyName("target")] string Target,
    [property: JsonPropertyName("code")] string Code,
    [property: JsonPropertyName("severity")] Severity Severity,
    [property: JsonPropertyName("title")] string Title,
    [property: JsonPropertyName("description")] string Description,
    [property: JsonPropertyName("source")] string Source);
