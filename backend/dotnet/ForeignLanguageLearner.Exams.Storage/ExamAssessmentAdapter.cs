using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Exams.Aws;

public interface IExamAssessment
{
    Task<JsonElement> Prepare(string owner, JsonElement input, CancellationToken cancellation);
    void ValidatePrepared(JsonElement input);
    JsonObject ProviderBody(JsonElement input, string model, int outputTokens, string effort);
    JsonElement ValidateResult(JsonElement output, JsonElement input);
    JsonObject Receipt(JsonElement input);
    Task Store(string owner, JsonObject receipt, JsonNode result, CancellationToken cancellation);
}

public sealed class ExamAssessmentAdapter(Func<ExamApplicationService> exams, string mode) : IExamAssessment
{
    private static readonly string[] PreparedFields =
        ["schema_version", "attempt_id", "task_id", "model", "reasoning_effort", "assessment_request", "assessment_contract"];

    public async Task<JsonElement> Prepare(string owner, JsonElement input, CancellationToken cancellation)
    {
        var required = new[] { "attempt_id", "task_id", "model", "reasoning_effort" };
        if (input.Child("feedback_language").ValueKind != JsonValueKind.Undefined) required = [.. required, "feedback_language"];
        if (!Fields(input, required)) throw new CloudException("INVALID_REQUEST");
        var attempt = input.Text("attempt_id");
        var task = input.Text("task_id");
        if (string.IsNullOrEmpty(attempt) || attempt.EnumerateRunes().Count() > 160 || string.IsNullOrEmpty(task) || task.EnumerateRunes().Count() > 160)
            throw new CloudException("INVALID_REQUEST");
        var language = input.Child("feedback_language").ValueKind == JsonValueKind.Undefined ? "pl" :
            input.Text("feedback_language") ?? throw new CloudException("INVALID_ASSESSMENT");
        var (model, effort) = TranslationText.InferenceSettings(input);
        var source = await exams().AssessmentInput(owner, attempt, task, language, cancellation);
        return JsonSerializer.SerializeToElement(new JsonObject
        {
            ["schema_version"] = 1, ["attempt_id"] = attempt, ["task_id"] = task, ["model"] = model, ["reasoning_effort"] = effort,
            ["assessment_request"] = source["request"]?.DeepClone(), ["assessment_contract"] = source["contract"]?.DeepClone(),
        });
    }

    public void ValidatePrepared(JsonElement input)
    {
        if (!Fields(input, PreparedFields) || input.Integer("schema_version") != 1) throw new CloudException("INVALID_REQUEST");
        TranslationText.InferenceSettings(input);
        try
        {
            var contract = Object(input.Child("assessment_contract"));
            AssessmentContract.Grade(contract, new JsonObject { ["score_units"] = 0, ["rationale"] = "Validation" });
            var request = Object(input.Child("assessment_request"));
            var material = (JsonObject)request.DeepClone();
            material.Remove("request_sha256");
            if (!JsonNode.DeepEquals(request["contract_sha256"], contract["contract_sha256"]) || request["task_id"]?.ToString() != input.Text("task_id") ||
                request["request_sha256"]?.ToString() != ExamApplicationService.Fingerprint(material) ||
                !JsonNode.DeepEquals(request["provider_body_template"]?["text"]?["format"], contract["response_format"]))
                throw new InvalidAssessmentException("Assessment request differs from the prepared material");
        }
        catch (Exception error) when (error is InvalidAssessmentException or InvalidOperationException or JsonException or EncoderFallbackException)
        {
            throw new CloudException("INVALID_ASSESSMENT");
        }
    }

    public JsonObject ProviderBody(JsonElement input, string model, int outputTokens, string effort)
    {
        ValidatePrepared(input);
        var template = Object(input.Child("assessment_request").Child("provider_body_template"));
        return new JsonObject
        {
            ["model"] = model, ["store"] = false, ["max_output_tokens"] = outputTokens, ["reasoning"] = new JsonObject { ["effort"] = effort },
            ["instructions"] = template["instructions"]?.DeepClone(), ["input"] = template["input"]?.DeepClone(), ["text"] = template["text"]?.DeepClone(),
        };
    }

    public JsonElement ValidateResult(JsonElement output, JsonElement input)
    {
        try { return JsonSerializer.SerializeToElement(AssessmentContract.Grade(Object(input.Child("assessment_contract")), Object(output))); }
        catch (InvalidAssessmentException) { throw new CloudException("INVALID_OUTPUT"); }
    }

    public JsonObject Receipt(JsonElement input) => new()
    {
        ["attempt_id"] = input.Text("attempt_id"), ["task_id"] = input.Text("task_id"), ["provenance"] = new JsonObject
        {
            ["provider"] = "openai", ["mode"] = mode, ["model"] = input.Text("model"), ["reasoning_effort"] = input.Text("reasoning_effort"),
            ["revision"] = input.Child("assessment_request").Text("revision"), ["contract_sha256"] = input.Child("assessment_contract").Text("contract_sha256"),
        },
    };

    public Task Store(string owner, JsonObject receipt, JsonNode result, CancellationToken cancellation) => exams().RecordAssessment(owner,
        receipt.Text("attempt_id"), receipt.Text("task_id"), result.AsObject(), receipt["provenance"]!.AsObject(), serverVerified: true, cancellation);

    private static JsonObject Object(JsonElement value) => value.ValueKind == JsonValueKind.Object
        ? JsonNode.Parse(value.GetRawText())!.AsObject() : throw new InvalidAssessmentException("Expected assessment object");

    private static bool Fields(JsonElement value, string[] fields) => value.ValueKind == JsonValueKind.Object &&
        value.EnumerateObject().Count() == fields.Length && fields.All(field => value.TryGetProperty(field, out _));
}
