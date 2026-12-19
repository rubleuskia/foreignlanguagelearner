using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Exams;

// ---- Package material read by the assessment contract. The contract is compiled from reviewed profiles as well as from validated
// ---- packages, so every field is a JsonField<T>: a missing or mistyped value fails with the contract's own diagnostics. Items, blocks,
// ---- assessment groups and the task grading are also copied into the contract as open evidence (package JSON whose fields the
// ---- contract does not interpret), which is taken from JsonField<T>.Raw.

/// <summary>The package fields an assessment request needs: identity, sections with their tasks, and the original sources.</summary>
public sealed record AssessmentExamSource
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("revision")] public JsonField<string> Revision { get; init; }
    [JsonPropertyName("sections")] public JsonField<List<JsonField<AssessmentSectionSource>>> Sections { get; init; }
    [JsonPropertyName("sources")] public JsonField<List<JsonField<AssessmentOriginalSource>>> Sources { get; init; }

    public static AssessmentExamSource Read(System.Text.Json.Nodes.JsonObject exam) => ExamJson.Read<AssessmentExamSource>(exam);

    /// <summary>Every task of every section, in package order.</summary>
    public IReadOnlyList<AssessmentTaskSource> Tasks() => AssessmentContract.List(Sections)
        .SelectMany(section => AssessmentContract.List(section.Value.Tasks)).Select(task => task.Value).ToArray();

    /// <summary>The task with this ID.</summary>
    public AssessmentTaskSource Task(string taskId) => Tasks().Single(task => task.Id.IsValid && task.Id.Value == taskId);
}

public sealed record AssessmentSectionSource
{
    [JsonPropertyName("tasks")] public JsonField<List<JsonField<AssessmentTaskSource>>> Tasks { get; init; }
}

/// <summary>An original source binding (<c>sources[]</c>) of the package.</summary>
public sealed record AssessmentOriginalSource
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("url")] public JsonField<string> Url { get; init; }
    [JsonPropertyName("sha256")] public JsonField<string> Sha256 { get; init; }
}

/// <summary>A package task as compiled into an assessment contract.</summary>
public sealed record AssessmentTaskSource
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("instruction")] public JsonField<string> Instruction { get; init; }
    [JsonPropertyName("max_score_units")] public JsonField<int> MaxScoreUnits { get; init; }
    [JsonPropertyName("items")] public JsonField<List<JsonField<AssessmentItemSource>>> Items { get; init; }
    [JsonPropertyName("blocks")] public JsonField<List<JsonField<AssessmentBlockSource>>> Blocks { get; init; }
    [JsonPropertyName("assessment_groups")] public JsonField<List<JsonField<AssessmentGroupSource>>> AssessmentGroups { get; init; }
    /// <summary>Task-level grading notes: copied as evidence (any JSON value) and searched for source references.</summary>
    [JsonPropertyName("grading")] public JsonField<AssessmentGradingSource> Grading { get; init; }
    [JsonPropertyName("source_refs")] public JsonField<List<JsonField<AssessmentSourceRef>>> SourceRefs { get; init; }
}

public sealed record AssessmentItemSource
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("prompt")] public JsonField<string> Prompt { get; init; }
    [JsonPropertyName("max_score_units")] public JsonField<int> MaxScoreUnits { get; init; }
    [JsonPropertyName("grading")] public JsonField<AssessmentGradingSource> Grading { get; init; }
    [JsonPropertyName("source_refs")] public JsonField<List<JsonField<AssessmentSourceRef>>> SourceRefs { get; init; }
}

/// <summary>Item or task grading: the mode, the official reference answer and rubric.</summary>
public sealed record AssessmentGradingSource
{
    [JsonPropertyName("mode")] public JsonField<string> Mode { get; init; }
    [JsonPropertyName("reference_answer")] public JsonField<string> ReferenceAnswer { get; init; }
    [JsonPropertyName("rubric")] public JsonField<AssessmentRubricSource> Rubric { get; init; }
    [JsonPropertyName("source_refs")] public JsonField<List<JsonField<AssessmentSourceRef>>> SourceRefs { get; init; }
}

public sealed record AssessmentRubricSource
{
    [JsonPropertyName("text")] public JsonField<string> Text { get; init; }
    [JsonPropertyName("source_text")] public JsonField<string> SourceText { get; init; }
    [JsonPropertyName("interpretation_status")] public JsonField<string> InterpretationStatus { get; init; }
    [JsonPropertyName("source_refs")] public JsonField<List<JsonField<AssessmentSourceRef>>> SourceRefs { get; init; }
}

public sealed record AssessmentBlockSource
{
    [JsonPropertyName("is_scored")] public JsonField<bool> IsScored { get; init; }
    [JsonPropertyName("source_refs")] public JsonField<List<JsonField<AssessmentSourceRef>>> SourceRefs { get; init; }
}

/// <summary>A shared official rubric over several items, scored together.</summary>
public sealed record AssessmentGroupSource
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("item_ids")] public JsonField<List<JsonField<string>>> ItemIds { get; init; }
    [JsonPropertyName("max_score_units")] public JsonField<int> MaxScoreUnits { get; init; }
    [JsonPropertyName("rubric")] public JsonField<string> Rubric { get; init; }
    [JsonPropertyName("source_refs")] public JsonField<List<JsonField<AssessmentSourceRef>>> SourceRefs { get; init; }
}

/// <summary>A source reference as evidence: an original source and its physical page (further fields are kept in the copy).</summary>
public sealed record AssessmentSourceRef
{
    [JsonPropertyName("source_id")] public JsonField<string> SourceId { get; init; }
    [JsonPropertyName("page")] public JsonField<int> Page { get; init; }
}

// ---- Compiled documents. Both are content-addressed: contract_sha256, prompt_sha256 and request_sha256 are fingerprints of their
// ---- canonical JSON, and packages embed the contract (ai_assessment). Property order is the order of the published documents.
// ---- Evidence copied from the package (source references, examples, items, groups, task grading) is open package JSON and is kept as
// ---- JsonElement; unknown fields of a stored document are kept in Extra so that its fingerprint can be verified.

/// <summary>A compiled, source-bound assessment contract (<c>ai_assessment</c>).</summary>
public sealed record AssessmentContractDocument
{
    [JsonPropertyName("schema_version")] public string? SchemaVersion { get; init; }
    [JsonPropertyName("status")] public string? Status { get; init; }
    [JsonPropertyName("exam_id")] public string? ExamId { get; init; }
    [JsonPropertyName("task_id")] public string? TaskId { get; init; }
    [JsonPropertyName("prompt_version")] public string? PromptVersion { get; init; }
    [JsonPropertyName("max_score_units")] public int MaxScoreUnits { get; init; }
    [JsonPropertyName("score_scale")] public int ScoreScale { get; init; }
    [JsonPropertyName("score_step_units")] public int ScoreStepUnits { get; init; }
    /// <summary>Copies of the package's source references (open: <c>source_id</c>, <c>page</c> and whatever else they carry).</summary>
    [JsonPropertyName("source_refs")] public IReadOnlyList<JsonElement>? SourceRefs { get; init; }
    [JsonPropertyName("official_key")] public OfficialKey? OfficialKey { get; init; }
    [JsonPropertyName("instructions_template")] public string? InstructionsTemplate { get; init; }
    [JsonPropertyName("response_schema")] public AssessmentResultSchema? ResponseSchema { get; init; }
    [JsonPropertyName("local_validation_schema")] public AssessmentResultSchema? LocalValidationSchema { get; init; }
    [JsonPropertyName("response_format")] public AssessmentResponseFormat? ResponseFormat { get; init; }
    [JsonPropertyName("transport")] public AssessmentTransport? Transport { get; init; }
    [JsonPropertyName("prompt_verification")] public PromptVerification? PromptVerification { get; init; }
    [JsonPropertyName("prompt_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? PromptSha256 { get; init; }
    [JsonPropertyName("contract_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ContractSha256 { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>The official task material given to the assessor.</summary>
public sealed record OfficialKey
{
    [JsonPropertyName("task_instruction")] public required string TaskInstruction { get; init; }
    [JsonPropertyName("task_max_score_units")] public required int TaskMaxScoreUnits { get; init; }
    /// <summary>Unscored worked examples (package blocks, copied as evidence).</summary>
    [JsonPropertyName("examples")] public required IReadOnlyList<JsonElement> Examples { get; init; }
    /// <summary>The AI-assessed items (package items copied as evidence, with <c>item_id</c>).</summary>
    [JsonPropertyName("items")] public required IReadOnlyList<JsonElement> Items { get; init; }
    [JsonPropertyName("assessment_groups")] public required JsonElement AssessmentGroups { get; init; }
    [JsonPropertyName("task_grading")] public required JsonElement TaskGrading { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>JSON schema of an assessment result: an object with exactly <c>score_units</c> and <c>rationale</c>.</summary>
public sealed record AssessmentResultSchema
{
    [JsonPropertyName("type")] public string Type { get; init; } = "object";
    [JsonPropertyName("additionalProperties")] public bool AdditionalProperties { get; init; }
    [JsonPropertyName("properties")] public required AssessmentResultProperties Properties { get; init; }
    [JsonPropertyName("required")] public IReadOnlyList<string> Required { get; init; } = ["score_units", "rationale"];
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

public sealed record AssessmentResultProperties
{
    [JsonPropertyName("score_units")] public required ValueSchema ScoreUnits { get; init; }
    [JsonPropertyName("rationale")] public required ValueSchema Rationale { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>JSON schema of one result value; the constraints present depend on the schema (strict provider format or local check).</summary>
public sealed record ValueSchema
{
    [JsonPropertyName("type")] public required string Type { get; init; }
    [JsonPropertyName("enum"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<int>? Enum { get; init; }
    [JsonPropertyName("minimum"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Minimum { get; init; }
    [JsonPropertyName("maximum"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Maximum { get; init; }
    [JsonPropertyName("multipleOf"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MultipleOf { get; init; }
    [JsonPropertyName("minLength"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MinLength { get; init; }
    [JsonPropertyName("maxLength"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MaxLength { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>The provider's structured-output format (OpenAI Responses <c>text.format</c>).</summary>
public sealed record AssessmentResponseFormat
{
    [JsonPropertyName("type")] public string Type { get; init; } = "json_schema";
    [JsonPropertyName("name")] public string Name { get; init; } = "exam_task_assessment";
    [JsonPropertyName("strict")] public bool Strict { get; init; } = true;
    [JsonPropertyName("schema")] public required AssessmentResultSchema Schema { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>How the contract is executed: through the translation request integration, inheriting its settings.</summary>
public sealed record AssessmentTransport
{
    [JsonPropertyName("integration")] public string Integration { get; init; } = "existing_translation_integration";
    [JsonPropertyName("execution_settings_source")] public string ExecutionSettingsSource { get; init; } = "TranslationRequestSettings snapshot";
    [JsonPropertyName("inherit")] public IReadOnlyList<string> Inherit { get; init; } = ["provider_mode", "model", "reasoning_effort", "credential_route"];
    [JsonPropertyName("provider_api")] public string ProviderApi { get; init; } = "responses";
    [JsonPropertyName("format_path")] public string FormatPath { get; init; } = "text.format";
    [JsonPropertyName("network_enabled")] public bool NetworkEnabled { get; init; }
    [JsonPropertyName("backend_request_kind")] public string BackendRequestKind { get; init; } = "exam_assessment_proposed_not_implemented";
    [JsonPropertyName("existing_translation_endpoint_accepts_this_payload")] public bool ExistingTranslationEndpointAcceptsThisPayload { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>What has (not) been verified about the prompt, and the source notes it must preserve.</summary>
public sealed record PromptVerification
{
    [JsonPropertyName("status")] public string Status { get; init; } = "structural_checks_only";
    [JsonPropertyName("official_material_preserved")] public bool OfficialMaterialPreserved { get; init; } = true;
    [JsonPropertyName("live_inference_performed")] public bool LiveInferencePerformed { get; init; }
    [JsonPropertyName("human_prompt_and_scoring_validation_required_before_enable")] public bool HumanValidationRequired { get; init; } = true;
    [JsonPropertyName("unresolved_source_notes")] public required IReadOnlyList<UnresolvedSourceNote> UnresolvedSourceNotes { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>A rubric marked <c>needs_review</c>; <c>item_id</c> and <c>source_refs</c> are copied from the package as they are.</summary>
public sealed record UnresolvedSourceNote
{
    [JsonPropertyName("item_id")] public required JsonElement? ItemId { get; init; }
    [JsonPropertyName("note")] public required string Note { get; init; }
    [JsonPropertyName("source_refs")] public required JsonElement? SourceRefs { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>The material hashed into <c>prompt_sha256</c>.</summary>
internal sealed record PromptMaterial(
    [property: JsonPropertyName("version")] string Version,
    [property: JsonPropertyName("instructions")] string Instructions,
    [property: JsonPropertyName("official_key")] OfficialKey OfficialKey,
    [property: JsonPropertyName("response_schema")] AssessmentResultSchema ResponseSchema);

/// <summary>A source-bound assessment request for one task of an attempt (stub: no inference is performed by building it).</summary>
public sealed record AssessmentRequestDocument
{
    [JsonPropertyName("kind")] public string? Kind { get; init; }
    [JsonPropertyName("status")] public string? Status { get; init; }
    [JsonPropertyName("exam_id")] public string? ExamId { get; init; }
    [JsonPropertyName("revision")] public string? Revision { get; init; }
    [JsonPropertyName("task_id")] public string? TaskId { get; init; }
    [JsonPropertyName("prompt_version")] public string? PromptVersion { get; init; }
    [JsonPropertyName("contract_sha256")] public string? ContractSha256 { get; init; }
    [JsonPropertyName("source_bindings")] public IReadOnlyList<SourceBinding>? SourceBindings { get; init; }
    [JsonPropertyName("payload")] public AssessmentPayload? Payload { get; init; }
    [JsonPropertyName("execution")] public AssessmentTransport? Execution { get; init; }
    [JsonPropertyName("provider_body_template")] public ProviderBodyTemplate? ProviderBodyTemplate { get; init; }
    [JsonPropertyName("request_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? RequestSha256 { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>An original source the request is bound to, with the pages its evidence cites.</summary>
public sealed record SourceBinding
{
    [JsonPropertyName("source_id")] public required string SourceId { get; init; }
    [JsonPropertyName("url")] public required string Url { get; init; }
    [JsonPropertyName("sha256")] public required string Sha256 { get; init; }
    [JsonPropertyName("pages")] public required IReadOnlyList<int> Pages { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>The assessed material: official key, bindings and the student's responses.</summary>
public sealed record AssessmentPayload
{
    [JsonPropertyName("schema_version")] public string SchemaVersion { get; init; } = "1.0";
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("task_id")] public required string TaskId { get; init; }
    [JsonPropertyName("feedback_language")] public required string FeedbackLanguage { get; init; }
    [JsonPropertyName("max_score_units")] public required int MaxScoreUnits { get; init; }
    [JsonPropertyName("score_scale")] public required int ScoreScale { get; init; }
    [JsonPropertyName("score_step_units")] public required int ScoreStepUnits { get; init; }
    [JsonPropertyName("official_key")] public required OfficialKey? OfficialKey { get; init; }
    [JsonPropertyName("source_bindings")] public required IReadOnlyList<SourceBinding> SourceBindings { get; init; }
    [JsonPropertyName("source_refs")] public required IReadOnlyList<JsonElement>? SourceRefs { get; init; }
    [JsonPropertyName("responses")] public required IReadOnlyList<AssessedResponse> Responses { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

public sealed record AssessedResponse
{
    [JsonPropertyName("item_id")] public required string ItemId { get; init; }
    [JsonPropertyName("text")] public required string Text { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

/// <summary>
/// The provider request prepared with the assessment request: <c>input</c> is the canonical JSON of the payload, <c>text.format</c> the
/// contract's response format.
/// </summary>
public sealed record ProviderBodyTemplate
{
    [JsonPropertyName("store")] public bool Store { get; init; }
    [JsonPropertyName("instructions")] public string? Instructions { get; init; }
    [JsonPropertyName("input")] public string? Input { get; init; }
    [JsonPropertyName("text")] public ProviderText? Text { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

public sealed record ProviderText
{
    [JsonPropertyName("format")] public AssessmentResponseFormat? Format { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}
