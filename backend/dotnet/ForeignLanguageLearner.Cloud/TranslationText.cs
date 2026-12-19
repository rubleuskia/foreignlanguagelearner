using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Cloud;

public static class TranslationText
{
    private static readonly HashSet<string> Languages = ["en", "fr", "es", "de", "it", "pl"];
    private static readonly string[] CommonFields =
        ["schema_version", "selected_text", "context", "selection_location_utf16", "selection_length_utf16", "source_language", "target_language"];
    private static readonly UTF8Encoding StrictUtf8 = new(false, true);

    /// <summary>The model and reasoning effort requested by a raw request body; absent fields take the defaults.</summary>
    public static (string Model, string ReasoningEffort) InferenceSettings(JsonElement value, string defaultModel = "gpt-5-mini") =>
        InferenceSettings(value.Child("model").ValueKind != JsonValueKind.Undefined, value.Text("model"),
            value.Child("reasoning_effort").ValueKind != JsonValueKind.Undefined, value.Text("reasoning_effort"), defaultModel);

    /// <summary>The model and reasoning effort of a validated input; absent fields take the defaults.</summary>
    public static (string Model, string ReasoningEffort) InferenceSettings(TranslationInput input, string defaultModel = "gpt-5-mini") =>
        InferenceSettings(input.Model is not null, input.Model, input.ReasoningEffort is not null, input.ReasoningEffort, defaultModel);

    private static (string Model, string ReasoningEffort) InferenceSettings(bool hasModel, string? requestedModel, bool hasEffort,
        string? requestedEffort, string defaultModel)
    {
        var model = hasModel ? requestedModel : defaultModel;
        if (model is null || !TranslationProtocol.ModelReasoning.TryGetValue(model, out var efforts)) throw new CloudException("INVALID_MODEL");
        var defaultEffort = model switch { "gpt-5-mini" or "gpt-5-nano" => "minimal", "gpt-6-luna" => "none", _ => "medium" };
        var effort = hasEffort ? requestedEffort : defaultEffort;
        if (effort is null || !efforts.Contains(effort, StringComparer.Ordinal)) throw new CloudException("INVALID_REASONING");
        return (model, effort);
    }

    public static void ValidateInput(string kind, JsonElement value) => ParseInput(kind, value);

    /// <summary>Validates a raw request body of a translation kind (<c>context</c> or <c>word</c>) and returns it typed. The body is
    /// checked field by field because each failure has its own public error code.</summary>
    public static TranslationInput ParseInput(string kind, JsonElement value)
    {
        if (kind is not ("context" or "word")) throw new CloudException("INVALID_REQUEST");
        var required = CommonFields.Append(kind == "context" ? "words_to_explain" : "lemma").ToArray();
        var flags = new[] { value.Child("model").ValueKind, value.Child("reasoning_effort").ValueKind };
        if (flags.Any(flag => flag != JsonValueKind.Undefined)) required = [.. required, "model", "reasoning_effort"];
        if (!HasFields(value, required)) throw new CloudException("INVALID_REQUEST");
        InferenceSettings(value);
        if (value.Integer("schema_version") != 1) throw new CloudException("UNSUPPORTED_SCHEMA");
        var words = value.Child("words_to_explain");
        var phraseOnly = kind == "context" && words.ValueKind == JsonValueKind.Array && words.GetArrayLength() == 0;
        var selected = Text(value.Child("selected_text"), phraseOnly ? 1400 : 256);
        var surrounding = Text(value.Child("context"), 1400);
        var location = value.Integer("selection_location_utf16");
        var length = value.Integer("selection_length_utf16");
        if (location is null or < 0 || length != selected.Length || location > surrounding.Length - selected.Length ||
            !surrounding.AsSpan((int)location.Value, selected.Length).SequenceEqual(selected))
            throw new CloudException("INVALID_SELECTION");
        if (value.Text("source_language") is not { } language || !Languages.Contains(language) || value.Text("target_language") != "ru")
            throw new CloudException("INVALID_LANGUAGE");
        var input = new TranslationInput
        {
            SchemaVersion = 1, SelectedText = selected, Context = surrounding, SelectionLocationUtf16 = (int)location.Value,
            SelectionLengthUtf16 = (int)length.Value, SourceLanguage = language, TargetLanguage = "ru",
            Model = value.Text("model"), ReasoningEffort = value.Text("reasoning_effort"),
        };
        if (kind == "word") return input with { Lemma = Text(value.Child("lemma"), 256) };
        if (words.ValueKind != JsonValueKind.Array || words.GetArrayLength() > 128)
            throw new CloudException("INVALID_WORDS");
        var tokens = selected.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
        var next = 0;
        var explained = new List<string>();
        foreach (var item in words.EnumerateArray())
        {
            var word = Text(item, 256);
            var index = System.Array.IndexOf(tokens, word, next);
            if (index < 0) throw new CloudException("INVALID_WORDS");
            next = index + 1;
            explained.Add(word);
        }
        return input with { WordsToExplain = explained };
    }

    /// <summary>Validates structured model output against the raw input. The output stays a JSON document: it is returned to the app as
    /// it is, and its shape is fixed by the request's JSON schema rather than by a model here.</summary>
    public static void ValidateOutput(string kind, JsonElement value, JsonElement input)
    {
        if (kind == "word")
        {
            if (!HasFields(value, ["definition", "meaningInContext", "examples"])) throw new CloudException("INVALID_OUTPUT");
            Text(value.Child("definition"), 1200);
            Text(value.Child("meaningInContext"), 700);
            var examples = value.Child("examples");
            if (examples.ValueKind != JsonValueKind.Array || examples.GetArrayLength() is < 1 or > 2)
                throw new CloudException("INVALID_OUTPUT");
            foreach (var example in examples.EnumerateArray())
            {
                if (!HasFields(example, ["phrase", "translation"])) throw new CloudException("INVALID_OUTPUT");
                Text(example.Child("phrase"), 300);
                Text(example.Child("translation"), 400);
            }
            return;
        }
        if (kind != "context" || !HasFields(value, ["phrase_translation", "word_explanations"]))
            throw new CloudException("INVALID_OUTPUT");
        var expected = input.Array("words_to_explain").Select(item => item.GetString()).ToArray();
        Text(value.Child("phrase_translation"), expected.Length == 0 ? 2800 : 512);
        var rows = value.Child("word_explanations");
        if (rows.ValueKind != JsonValueKind.Array || rows.GetArrayLength() != expected.Length) throw new CloudException("INVALID_OUTPUT");
        var lines = new List<string>();
        for (var index = 0; index < expected.Length; index++)
        {
            var row = rows[index];
            if (!HasFields(row, ["source_word", "lemma", "meaning"]) || row.Text("source_word") != expected[index])
                throw new CloudException("INVALID_OUTPUT");
            foreach (var property in row.EnumerateObject())
            {
                var text = Text(property.Value, 2000);
                if (text.Contains('\n') || text.Contains('\r') || text.Contains(" — ", StringComparison.Ordinal))
                    throw new CloudException("INVALID_OUTPUT");
            }
            lines.Add($"{row.Text("source_word")} — {row.Text("lemma")} — {row.Text("meaning")}");
        }
        if (string.Join("\n\n", lines).Length > 2000) throw new CloudException("INVALID_OUTPUT");
    }

    /// <summary>The Responses API request for a validated input. The input is sent as canonical JSON without the inference settings.</summary>
    public static OpenAiRequest ProviderBody(string kind, TranslationInput input, string model, int outputTokens, string effort)
    {
        var context = kind == "context";
        return new OpenAiRequest
        {
            Model = model, MaxOutputTokens = outputTokens, Reasoning = new OpenAiReasoning(effort),
            Instructions = context ? TranslationPrompts.Context : TranslationPrompts.Word,
            Input = CanonicalJson.Serialize(JsonSerializer.SerializeToElement(input with { Model = null, ReasoningEffort = null }, CloudJsonOptions.Wire)),
            Text = new OpenAiText(new OpenAiTextFormat
            {
                Name = context ? "contextual_translation" : "word_explanation", Schema = TranslationProtocol.Schema(kind),
            }),
        };
    }

    private static bool HasFields(JsonElement value, string[] fields) => value.ValueKind == JsonValueKind.Object &&
        value.EnumerateObject().Count() == fields.Length && fields.All(field => value.TryGetProperty(field, out _));

    private static string Text(JsonElement value, int limit)
    {
        if (value.ValueKind != JsonValueKind.String) throw new CloudException("INVALID_TEXT");
        try
        {
            var text = value.GetString()!;
            if (string.IsNullOrWhiteSpace(text) || text.Length > limit) throw new CloudException("INVALID_TEXT");
            _ = StrictUtf8.GetByteCount(text);
            return text;
        }
        catch (Exception error) when (error is InvalidOperationException or EncoderFallbackException)
        {
            throw new CloudException("INVALID_UNICODE");
        }
    }
}

/// <summary>Validated input of a translation request (<c>POST /v1/context-analyses</c> or <c>/v1/word-explanations</c>), also
/// stored with the request until inference. <c>words_to_explain</c> belongs to <c>context</c>, <c>lemma</c> to <c>word</c>; the
/// inference settings are present only when the client chose them.</summary>
public sealed record TranslationInput
{
    [JsonPropertyName("schema_version")] public required int SchemaVersion { get; init; }
    [JsonPropertyName("selected_text")] public required string SelectedText { get; init; }
    [JsonPropertyName("context")] public required string Context { get; init; }
    [JsonPropertyName("selection_location_utf16")] public required int SelectionLocationUtf16 { get; init; }
    [JsonPropertyName("selection_length_utf16")] public required int SelectionLengthUtf16 { get; init; }
    [JsonPropertyName("source_language")] public required string SourceLanguage { get; init; }
    [JsonPropertyName("target_language")] public required string TargetLanguage { get; init; }
    [JsonPropertyName("words_to_explain"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<string>? WordsToExplain { get; init; }
    [JsonPropertyName("lemma"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Lemma { get; init; }
    [JsonPropertyName("model"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Model { get; init; }
    [JsonPropertyName("reasoning_effort"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ReasoningEffort { get; init; }
}
