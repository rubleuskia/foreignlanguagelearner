using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Exams.Aws;

/// <summary>
/// Exam assessment as a server inference kind. The translation request pipeline stores the prepared assessment as its request input
/// and passes it back as stored JSON (<see cref="JsonElement"/>); each method reads it into the typed models below and returns typed
/// documents.
/// </summary>
public interface IExamAssessment
{
    /// <summary>Validates the body of <c>POST /v1/exam-assessments</c> and prepares the source-bound request.</summary>
    Task<PreparedAssessment> Prepare(string owner, JsonElement body, CancellationToken cancellation);
    void ValidatePrepared(JsonElement prepared);
    ProviderRequest ProviderBody(JsonElement prepared, string model, int outputTokens, string effort);
    AssessmentScore ValidateResult(JsonElement output, JsonElement prepared);
    AssessmentReceipt Receipt(JsonElement prepared);
    Task Store(string owner, AssessmentReceipt receipt, AssessmentResultInput result, CancellationToken cancellation);
}

public sealed class ExamAssessmentAdapter(Func<ExamApplicationService> exams, string mode) : IExamAssessment
{
    public async Task<PreparedAssessment> Prepare(string owner, JsonElement body, CancellationToken cancellation)
    {
        var request = body.ValueKind == JsonValueKind.Object ? ExamJson.Read<AssessmentRequestInput>(body) : null;
        if (request is null || request.Extra is { Count: > 0 } || !request.AttemptId.IsPresent || !request.TaskId.IsPresent ||
            !request.Model.IsPresent || !request.ReasoningEffort.IsPresent)
            throw new CloudException("INVALID_REQUEST");
        var attempt = request.AttemptId.IsValid ? request.AttemptId.Value : null;
        var task = request.TaskId.IsValid ? request.TaskId.Value : null;
        if (string.IsNullOrEmpty(attempt) || attempt.EnumerateRunes().Count() > 160 || string.IsNullOrEmpty(task) || task.EnumerateRunes().Count() > 160)
            throw new CloudException("INVALID_REQUEST");
        var language = !request.FeedbackLanguage.IsPresent ? "pl" :
            request.FeedbackLanguage.IsValid ? request.FeedbackLanguage.Value : throw new CloudException("INVALID_ASSESSMENT");
        var (model, effort) = TranslationText.InferenceSettings(body);
        var source = await exams().AssessmentInput(owner, attempt, task, language, cancellation);
        return new PreparedAssessment
        {
            AttemptId = attempt, TaskId = task, Model = model, ReasoningEffort = effort,
            AssessmentRequest = source.Request, AssessmentContract = source.Contract,
        };
    }

    public void ValidatePrepared(JsonElement prepared)
    {
        var input = Prepared(prepared);
        TranslationText.InferenceSettings(prepared);
        try
        {
            var contract = Document(input.AssessmentContract);
            AssessmentContract.Grade(contract, AssessmentResultInput.Of(0, "Validation"));
            var request = Document(input.AssessmentRequest);
            if (request.ContractSha256 != contract.ContractSha256 || request.TaskId != input.TaskId.Value ||
                request.RequestSha256 != ExamApplicationService.FingerprintOf(request with { RequestSha256 = null }) ||
                Canonical(request.ProviderBodyTemplate?.Text?.Format) != Canonical(contract.ResponseFormat))
                throw new InvalidAssessmentException("Assessment request differs from the prepared material");
        }
        catch (Exception error) when (error is InvalidAssessmentException or InvalidOperationException or JsonException or EncoderFallbackException)
        {
            throw new CloudException("INVALID_ASSESSMENT");
        }
    }

    public ProviderRequest ProviderBody(JsonElement prepared, string model, int outputTokens, string effort)
    {
        ValidatePrepared(prepared);
        var template = Prepared(prepared).AssessmentRequest.Value.ProviderBodyTemplate;
        return new ProviderRequest
        {
            Model = model, MaxOutputTokens = outputTokens, Reasoning = new ProviderReasoning(effort),
            Instructions = template?.Instructions, Input = template?.Input, Text = template?.Text is { } text ? new ProviderText { Format = text.Format } : null,
        };
    }

    public AssessmentScore ValidateResult(JsonElement output, JsonElement prepared)
    {
        try
        {
            var contract = Document(ExamJson.Read<PreparedAssessmentInput>(prepared).AssessmentContract);
            return AssessmentContract.Grade(contract, AssessmentResultInput.Read(output));
        }
        catch (InvalidAssessmentException) { throw new CloudException("INVALID_OUTPUT"); }
    }

    public AssessmentReceipt Receipt(JsonElement prepared)
    {
        var input = ExamJson.Read<PreparedAssessmentInput>(prepared);
        return new AssessmentReceipt
        {
            AttemptId = Text(input.AttemptId), TaskId = Text(input.TaskId), Provenance = new ReceiptProvenance
            {
                Mode = mode, Model = Text(input.Model), ReasoningEffort = Text(input.ReasoningEffort),
                Revision = input.AssessmentRequest.IsValid ? input.AssessmentRequest.Value.Revision : null,
                ContractSha256 = input.AssessmentContract.IsValid ? input.AssessmentContract.Value.ContractSha256 : null,
            },
        };
    }

    public Task Store(string owner, AssessmentReceipt receipt, AssessmentResultInput result, CancellationToken cancellation)
    {
        // The receipt's provenance is validated as provenance input, field by field, exactly as a client-supplied one.
        var stored = ExamJson.Read<StoredReceipt>(ExamJson.ToElement(receipt));
        return exams().RecordAssessment(owner, stored.AttemptId, stored.TaskId, result, stored.Provenance, serverVerified: true, cancellation);
    }

    private static PreparedAssessmentInput Prepared(JsonElement input)
    {
        var prepared = input.ValueKind == JsonValueKind.Object ? ExamJson.Read<PreparedAssessmentInput>(input) : null;
        if (prepared is null || !prepared.IsComplete || !prepared.SchemaVersion.TryGet(out var version) || version != 1)
            throw new CloudException("INVALID_REQUEST");
        return prepared;
    }

    private static T Document<T>(JsonField<T> field) =>
        field.IsValid ? field.Value : throw new InvalidAssessmentException("Expected assessment object");

    private static string? Canonical<T>(T? document) where T : class => document is null ? null : ExamApplicationService.CanonicalOf(document);

    private static string? Text(JsonField<string> field) => field.IsValid ? field.Value : null;

    /// <summary>Input of <c>POST /v1/exam-assessments</c>.</summary>
    private sealed record AssessmentRequestInput
    {
        [JsonPropertyName("attempt_id")] public JsonField<string> AttemptId { get; init; }
        [JsonPropertyName("task_id")] public JsonField<string> TaskId { get; init; }
        [JsonPropertyName("model")] public JsonField<string> Model { get; init; }
        [JsonPropertyName("reasoning_effort")] public JsonField<string> ReasoningEffort { get; init; }
        [JsonPropertyName("feedback_language")] public JsonField<string> FeedbackLanguage { get; init; }
        [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
    }

    /// <summary><see cref="PreparedAssessment"/> as read back: exactly its seven fields.</summary>
    private sealed record PreparedAssessmentInput
    {
        [JsonPropertyName("schema_version")] public JsonField<long> SchemaVersion { get; init; }
        [JsonPropertyName("attempt_id")] public JsonField<string> AttemptId { get; init; }
        [JsonPropertyName("task_id")] public JsonField<string> TaskId { get; init; }
        [JsonPropertyName("model")] public JsonField<string> Model { get; init; }
        [JsonPropertyName("reasoning_effort")] public JsonField<string> ReasoningEffort { get; init; }
        [JsonPropertyName("assessment_request")] public JsonField<AssessmentRequestDocument> AssessmentRequest { get; init; }
        [JsonPropertyName("assessment_contract")] public JsonField<AssessmentContractDocument> AssessmentContract { get; init; }
        [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }

        public bool IsComplete => Extra is not { Count: > 0 } && SchemaVersion.IsPresent && AttemptId.IsPresent && TaskId.IsPresent &&
            Model.IsPresent && ReasoningEffort.IsPresent && AssessmentRequest.IsPresent && AssessmentContract.IsPresent;
    }

    private sealed record StoredReceipt
    {
        [JsonPropertyName("attempt_id"), JsonRequired] public required string AttemptId { get; init; }
        [JsonPropertyName("task_id"), JsonRequired] public required string TaskId { get; init; }
        [JsonPropertyName("provenance"), JsonRequired] public required ProvenanceInput Provenance { get; init; }
    }
}

/// <summary>The prepared input kept with the request; the request and contract are content-addressed assessment documents.</summary>
public sealed record PreparedAssessment
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("attempt_id")] public required string AttemptId { get; init; }
    [JsonPropertyName("task_id")] public required string TaskId { get; init; }
    [JsonPropertyName("model")] public required string Model { get; init; }
    [JsonPropertyName("reasoning_effort")] public required string ReasoningEffort { get; init; }
    [JsonPropertyName("assessment_request")] public required AssessmentRequestDocument AssessmentRequest { get; init; }
    [JsonPropertyName("assessment_contract")] public required AssessmentContractDocument AssessmentContract { get; init; }
}

/// <summary>OpenAI Responses API request body.</summary>
public sealed record ProviderRequest
{
    [JsonPropertyName("model")] public required string Model { get; init; }
    [JsonPropertyName("store")] public bool Store { get; init; }
    [JsonPropertyName("max_output_tokens")] public required int MaxOutputTokens { get; init; }
    [JsonPropertyName("reasoning")] public required ProviderReasoning Reasoning { get; init; }
    [JsonPropertyName("instructions")] public string? Instructions { get; init; }
    [JsonPropertyName("input")] public string? Input { get; init; }
    /// <summary>Structured-output configuration: the contract's response format, forwarded exactly as prepared.</summary>
    [JsonPropertyName("text")] public ProviderText? Text { get; init; }
}

public sealed record ProviderReasoning([property: JsonPropertyName("effort")] string Effort);

/// <summary>What is kept to record a settled assessment.</summary>
public sealed record AssessmentReceipt
{
    [JsonPropertyName("attempt_id")] public required string? AttemptId { get; init; }
    [JsonPropertyName("task_id")] public required string? TaskId { get; init; }
    [JsonPropertyName("provenance")] public required ReceiptProvenance Provenance { get; init; }
    /// <summary>Fields of a stored receipt that this version does not write; kept so that recording validates them as before.</summary>
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}

public sealed record ReceiptProvenance
{
    [JsonPropertyName("provider")] public string Provider { get; init; } = "openai";
    [JsonPropertyName("mode")] public required string Mode { get; init; }
    [JsonPropertyName("model")] public required string? Model { get; init; }
    [JsonPropertyName("reasoning_effort")] public required string? ReasoningEffort { get; init; }
    [JsonPropertyName("revision")] public required string? Revision { get; init; }
    [JsonPropertyName("contract_sha256")] public required string? ContractSha256 { get; init; }
    /// <summary>Provenance fields of a stored receipt that this version does not write (validated when it is recorded).</summary>
    [JsonExtensionData] public Dictionary<string, JsonElement>? Extra { get; init; }
}
