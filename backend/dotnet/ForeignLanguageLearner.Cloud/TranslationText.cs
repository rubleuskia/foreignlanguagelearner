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

    /// <summary>The model every translation, word explanation and listening request runs on unless the deployment names another (the trial model).</summary>
    public const string DefaultModel = "gpt-6.1-terra";

    /// <summary>The model of a <c>precise</c> request, for everyone: the only one that understood the hard sentences of
    /// docs/TRANSLATION_MODEL_BENCHMARK.md.</summary>
    public const string PreciseModel = "gpt-6.1-sol";
    /// <summary>What a <c>precise</c> request costs of the trial or the Premium month: its model is about 24 times dearer than the cheapest.</summary>
    public const int PreciseUnits = 30;

    /// <summary>The model and reasoning effort requested by a raw exam assessment body; absent fields take the defaults. Translation
    /// kinds never carry inference settings: the server chooses them (<see cref="DefaultModel"/>, <see cref="TranslationProtocol.DefaultEffort"/>).</summary>
    public static (string Model, string ReasoningEffort) InferenceSettings(JsonElement value, string defaultModel = DefaultModel)
    {
        var model = value.Child("model").ValueKind != JsonValueKind.Undefined ? value.Text("model") : defaultModel;
        if (model is null || !TranslationProtocol.ModelReasoning.TryGetValue(model, out var efforts)) throw new CloudException("INVALID_MODEL");
        var effort = value.Child("reasoning_effort").ValueKind != JsonValueKind.Undefined ? value.Text("reasoning_effort")
            : model switch { "gpt-6-luna" or "gpt-6.1-terra" => "none", _ => "medium" };
        if (effort is null || !efforts.Contains(effort, StringComparer.Ordinal)) throw new CloudException("INVALID_REASONING");
        return (model, effort);
    }

    /// <summary>Validates a raw request body of a translation kind: <c>context</c>, <c>word</c>, <c>listening</c>, <c>question</c>,
    /// <c>page</c> or <c>precise</c>.</summary>
    public static void ValidateInput(string kind, JsonElement value)
    {
        switch (kind)
        {
            case "listening": ParseListening(value); break;
            case "question": ParseQuestion(value); break;
            case "page": ParsePage(value); break;
            default: ParseInput(kind, value); break;
        }
    }

    /// <summary>Most sentences in one page request.</summary>
    public const int PageSentenceLimit = 24;
    /// <summary>Most UTF-16 units of all sentences of one page request together, so the translations fit the output limit.</summary>
    public const int PageTextLimit = 2000;
    /// <summary>Sentences of a page request that cost one unit of the trial or the Premium month.</summary>
    public const int PageSentencesPerUnit = 3;

    /// <summary>What a validated request costs of the trial or the Premium month: one unit, <see cref="PreciseUnits"/> for
    /// <c>precise</c>, and for a <c>page</c> one unit for every
    /// <see cref="PageSentencesPerUnit"/> sentences begun. A page is one call of the model with several times the output of a phrase,
    /// so it is counted by its size and still costs a third of the same sentences sent one by one.</summary>
    public static int Units(string kind, JsonElement value) => kind switch
    {
        "page" => (value.Child("sentences").GetArrayLength() + PageSentencesPerUnit - 1) / PageSentencesPerUnit,
        "precise" => PreciseUnits,
        _ => 1,
    };

    /// <summary>Validates a raw page body (<c>POST /v1/page-translations</c>, docs/PARALLEL_TEXT.md): consecutive sentences of one page,
    /// translated together and returned one by one in the same order.</summary>
    public static PageInput ParsePage(JsonElement value)
    {
        if (!HasFields(value, ["schema_version", "sentences", "source_language", "target_language"])) throw new CloudException("INVALID_REQUEST");
        if (value.Integer("schema_version") != 1) throw new CloudException("UNSUPPORTED_SCHEMA");
        var items = value.Child("sentences");
        if (items.ValueKind != JsonValueKind.Array || items.GetArrayLength() is < 1 or > PageSentenceLimit) throw new CloudException("INVALID_SENTENCES");
        var sentences = items.EnumerateArray().Select(item => Text(item, 1400)).ToArray();
        if (sentences.Sum(sentence => sentence.Length) > PageTextLimit) throw new CloudException("INVALID_SENTENCES");
        return new PageInput { SchemaVersion = 1, Sentences = sentences, SourceLanguage = Language(value), TargetLanguage = "ru" };
    }


    /// <summary>Validates a raw request body of a translation kind (<c>context</c>, <c>precise</c> with the same body,
    /// or <c>word</c>) and returns it typed. The body is checked field by field because each failure has its own public error code.</summary>
    public static TranslationInput ParseInput(string kind, JsonElement value)
    {
        if (kind == "precise") kind = "context";
        if (kind is not ("context" or "word")) throw new CloudException("INVALID_REQUEST");
        var required = CommonFields.Append(kind == "context" ? "words_to_explain" : "lemma").ToArray();
        if (!HasFields(value, required)) throw new CloudException("INVALID_REQUEST");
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
        var language = Language(value);
        var input = new TranslationInput
        {
            SchemaVersion = 1, SelectedText = selected, Context = surrounding, SelectionLocationUtf16 = (int)location.Value,
            SelectionLengthUtf16 = (int)length.Value, SourceLanguage = language, TargetLanguage = "ru",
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

    /// <summary>Validates a raw listening body: the phrase heard and its dictionary translation, which the model must keep as the
    /// correct answer while writing four wrong choices.</summary>
    public static ListeningInput ParseListening(JsonElement value)
    {
        if (!HasFields(value, ["schema_version", "phrase", "dictionary_translation", "source_language", "target_language"]))
            throw new CloudException("INVALID_REQUEST");
        if (value.Integer("schema_version") != 1) throw new CloudException("UNSUPPORTED_SCHEMA");
        return new ListeningInput
        {
            SchemaVersion = 1, Phrase = Text(value.Child("phrase"), 1400),
            DictionaryTranslation = Text(value.Child("dictionary_translation"), ListeningChoiceLimit),
            SourceLanguage = Language(value), TargetLanguage = "ru",
        };
    }

    private const int ListeningChoiceLimit = 4000;
    private const int AnswerLimit = 1500;

    /// <summary>Validates a raw sentence question body (<c>POST /v1/sentence-questions</c>, docs/PARALLEL_TEXT.md section 4): the
    /// sentence, an optional selection that must occur in it, the question kind and, for <c>custom</c> only, the question itself.
    /// Nullable fields must be present (as <c>null</c>) like every other field.</summary>
    public static QuestionInput ParseQuestion(JsonElement value)
    {
        if (!HasFields(value, ["schema_version", "sentence", "selected_text", "question_kind", "question", "source_language", "target_language"]))
            throw new CloudException("INVALID_REQUEST");
        if (value.Integer("schema_version") != 1) throw new CloudException("UNSUPPORTED_SCHEMA");
        var sentence = Text(value.Child("sentence"), 1400);
        var selected = Optional(value.Child("selected_text"), 256);
        if (selected is not null && !sentence.Contains(selected, StringComparison.Ordinal)) throw new CloudException("INVALID_SELECTION");
        var kind = value.Text("question_kind") switch
        {
            "why_this_form" => QuestionKind.WhyThisForm, "grammar" => QuestionKind.Grammar, "other_meanings" => QuestionKind.OtherMeanings,
            "simpler" => QuestionKind.Simpler, "custom" => QuestionKind.Custom, _ => throw new CloudException("INVALID_REQUEST"),
        };
        if (kind is QuestionKind.WhyThisForm or QuestionKind.OtherMeanings && selected is null) throw new CloudException("INVALID_SELECTION");
        var question = Optional(value.Child("question"), 300);
        if ((kind == QuestionKind.Custom) != (question is not null)) throw new CloudException("INVALID_REQUEST");
        return new QuestionInput
        {
            SchemaVersion = 1, Sentence = sentence, SelectedText = selected, QuestionKind = kind, Question = question,
            SourceLanguage = Language(value), TargetLanguage = "ru",
        };
    }

    private static string Language(JsonElement value) =>
        value.Text("source_language") is { } language && Languages.Contains(language) && value.Text("target_language") == "ru"
            ? language : throw new CloudException("INVALID_LANGUAGE");

    /// <summary>Validates structured model output against the raw input. The output stays a JSON document: it is returned to the app as
    /// it is, and its shape is fixed by the request's JSON schema rather than by a model here.</summary>
    public static void ValidateOutput(string kind, JsonElement value, JsonElement input)
    {
        if (kind == "question")
        {
            if (!HasFields(value, ["answer"]) || value.Child("answer").ValueKind != JsonValueKind.String) throw new CloudException("INVALID_OUTPUT");
            Text(value.Child("answer"), AnswerLimit);
            return;
        }
        if (kind == "page")
        {
            var translations = value.Child("translations");
            if (!HasFields(value, ["translations"]) || translations.ValueKind != JsonValueKind.Array ||
                translations.GetArrayLength() != input.Child("sentences").GetArrayLength())
                throw new CloudException("INVALID_OUTPUT");
            foreach (var item in translations.EnumerateArray()) Text(item, 2800);
            return;
        }
        if (kind == "listening")
        {
            var distractors = value.Child("distractors");
            if (!HasFields(value, ["distractors"]) || distractors.ValueKind != JsonValueKind.Array || distractors.GetArrayLength() != 4)
                throw new CloudException("INVALID_OUTPUT");
            var seen = new HashSet<string>(StringComparer.Ordinal) { Fold(input.Text("dictionary_translation") ?? "") };
            foreach (var item in distractors.EnumerateArray())
                if (!seen.Add(Fold(Text(item, ListeningChoiceLimit)))) throw new CloudException("INVALID_OUTPUT");
            return;
        }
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
        if (kind is not ("context" or "precise") || !HasFields(value, ["phrase_translation", "word_explanations"]))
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

    /// <summary>The Responses API request for a raw input of a translation kind, validated again here. The input is sent as canonical
    /// JSON.</summary>
    public static OpenAiRequest ProviderBody(string kind, JsonElement input, string model, int outputTokens, string effort)
    {
        var (instructions, name, typed) = kind switch
        {
            "context" or "precise" => (TranslationPrompts.Context, "contextual_translation", JsonSerializer.SerializeToElement(ParseInput(kind, input), CloudJsonOptions.Wire)),
            "word" => (TranslationPrompts.Word, "word_explanation", JsonSerializer.SerializeToElement(ParseInput(kind, input), CloudJsonOptions.Wire)),
            "listening" => (TranslationPrompts.Listening, "listening_choices", JsonSerializer.SerializeToElement(ParseListening(input), CloudJsonOptions.Wire)),
            "question" => (TranslationPrompts.Question, "sentence_question", JsonSerializer.SerializeToElement(ParseQuestion(input), CloudJsonOptions.Wire)),
            "page" => (TranslationPrompts.Page, "page_translation", JsonSerializer.SerializeToElement(ParsePage(input), CloudJsonOptions.Wire)),
            _ => throw new CloudException("INVALID_REQUEST"),
        };
        // The schema of a page fixes the number of translations, so the model cannot merge or drop a sentence.
        var schema = kind == "page" ? TranslationProtocol.PageSchema(typed.GetProperty("sentences").GetArrayLength()) : TranslationProtocol.Schema(kind);
        return new OpenAiRequest
        {
            Model = model, MaxOutputTokens = outputTokens, Reasoning = new OpenAiReasoning(effort), Instructions = instructions,
            Input = CanonicalJson.Serialize(typed),
            Text = new OpenAiText(new OpenAiTextFormat { Name = name, Schema = schema }),
        };
    }

    /// <summary>Case, diacritic and whitespace insensitive form, so near-identical listening choices count as one.</summary>
    private static string Fold(string text)
    {
        var decomposed = text.Normalize(NormalizationForm.FormD);
        var letters = decomposed.Where(ch => System.Globalization.CharUnicodeInfo.GetUnicodeCategory(ch) != System.Globalization.UnicodeCategory.NonSpacingMark);
        return string.Join(' ', new string(letters.ToArray()).ToLowerInvariant().Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));
    }

    private static bool HasFields(JsonElement value, string[] fields) => value.ValueKind == JsonValueKind.Object &&
        value.EnumerateObject().Count() == fields.Length && fields.All(field => value.TryGetProperty(field, out _));

    /// <summary>A text field that may be JSON <c>null</c>; present text follows the rules of <see cref="Text"/>.</summary>
    private static string? Optional(JsonElement value, int limit) => value.ValueKind == JsonValueKind.Null ? null : Text(value, limit);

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

/// <summary>Validated input of a translation request (<c>POST /v1/context-analyses</c> or <c>/v1/word-explanations</c>), as sent to
/// the model. <c>words_to_explain</c> belongs to <c>context</c>, <c>lemma</c> to <c>word</c>.</summary>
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
}

/// <summary>Validated input of a page translation (<c>POST /v1/page-translations</c>), as sent to the model.</summary>
public sealed record PageInput
{
    [JsonPropertyName("schema_version")] public required int SchemaVersion { get; init; }
    [JsonPropertyName("sentences")] public required IReadOnlyList<string> Sentences { get; init; }
    [JsonPropertyName("source_language")] public required string SourceLanguage { get; init; }
    [JsonPropertyName("target_language")] public required string TargetLanguage { get; init; }
}

/// <summary>Validated input of a sentence question (<c>POST /v1/sentence-questions</c>), as sent to the model. <c>selected_text</c> and
/// <c>question</c> are written as <c>null</c> when absent, as in the request body.</summary>
public sealed record QuestionInput
{
    [JsonPropertyName("schema_version")] public required int SchemaVersion { get; init; }
    [JsonPropertyName("sentence")] public required string Sentence { get; init; }
    [JsonPropertyName("selected_text")] public required string? SelectedText { get; init; }
    [JsonPropertyName("question_kind")] public required QuestionKind QuestionKind { get; init; }
    [JsonPropertyName("question")] public required string? Question { get; init; }
    [JsonPropertyName("source_language")] public required string SourceLanguage { get; init; }
    [JsonPropertyName("target_language")] public required string TargetLanguage { get; init; }
}

/// <summary>What a sentence question asks (<c>question_kind</c>). <see cref="WhyThisForm"/> and <see cref="OtherMeanings"/> need a
/// selection; <see cref="Custom"/> carries the learner's own question.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<QuestionKind>))]
public enum QuestionKind
{
    [JsonStringEnumMemberName("why_this_form")] WhyThisForm,
    [JsonStringEnumMemberName("grammar")] Grammar,
    [JsonStringEnumMemberName("other_meanings")] OtherMeanings,
    [JsonStringEnumMemberName("simpler")] Simpler,
    [JsonStringEnumMemberName("custom")] Custom,
}

/// <summary>Validated input of a listening request (<c>POST /v1/listening-choices</c>), as sent to the model.</summary>
public sealed record ListeningInput
{
    [JsonPropertyName("schema_version")] public required int SchemaVersion { get; init; }
    [JsonPropertyName("phrase")] public required string Phrase { get; init; }
    [JsonPropertyName("dictionary_translation")] public required string DictionaryTranslation { get; init; }
    [JsonPropertyName("source_language")] public required string SourceLanguage { get; init; }
    [JsonPropertyName("target_language")] public required string TargetLanguage { get; init; }
}
