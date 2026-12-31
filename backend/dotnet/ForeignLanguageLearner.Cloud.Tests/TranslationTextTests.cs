using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.Cloud.Tests;

public sealed class TranslationTextTests
{
    [Fact]
    public void Utf16SelectionAndOrderedRepeatedWordsMatchTheSource()
    {
        var payload = Request();
        var input = JsonSerializer.SerializeToElement(payload);
        TranslationText.ValidateInput("context", input);
        var provider = TranslationText.ProviderBody("context", input, "gpt-6.1-terra", 2048, "none");
        Assert.Equal("gpt-6.1-terra", provider.Model);
        Assert.Equal(TranslationPrompts.Context, provider.Instructions);
        Assert.Equal("kot kot pies", JsonSerializer.Deserialize<TranslationInput>(provider.Input)!.SelectedText);
        Assert.False(provider.Store);
        payload["selection_location_utf16"] = 1;
        Assert.Equal("INVALID_SELECTION", Assert.Throws<CloudException>(() => TranslationText.ValidateInput("context", JsonSerializer.SerializeToElement(payload))).Code);
        payload["selection_location_utf16"] = 3;
        payload["words_to_explain"] = new JsonArray("pies", "kot");
        Assert.Equal("INVALID_WORDS", Assert.Throws<CloudException>(() => TranslationText.ValidateInput("context", JsonSerializer.SerializeToElement(payload))).Code);
    }

    [Fact]
    public void ClientCannotChooseTheModel()
    {
        var payload = Request();
        payload["model"] = "gpt-6.1-sol";
        payload["reasoning_effort"] = "max";
        Assert.Equal("INVALID_REQUEST", Assert.Throws<CloudException>(() => TranslationText.ValidateInput("context", JsonSerializer.SerializeToElement(payload))).Code);
    }

    [Fact]
    public void APreciseTranslationIsTheContextRequestForThirtyUnits()
    {
        var input = JsonSerializer.SerializeToElement(Request());
        TranslationText.ValidateInput("precise", input);
        var effort = TranslationProtocol.DefaultEffort(TranslationText.PreciseModel);
        var precise = TranslationText.ProviderBody("precise", input, TranslationText.PreciseModel, 2048, effort);
        var context = TranslationText.ProviderBody("context", input, TranslationText.PreciseModel, 2048, effort);
        Assert.Equal(JsonSerializer.Serialize(context), JsonSerializer.Serialize(precise));
        Assert.Equal(("gpt-6.1-sol", "low"), (precise.Model, effort));
        Assert.Equal(30, TranslationText.Units("precise", input));
        Assert.Equal("INVALID_OUTPUT", Assert.Throws<CloudException>(() =>
            TranslationText.ValidateOutput("precise", JsonSerializer.SerializeToElement(new { phrase_translation = "кот", word_explanations = Array.Empty<object>() }), input)).Code);
    }

    [Fact]
    public void ListeningKeepsTheDictionaryAnswerAndRejectsDuplicateChoices()
    {
        var input = JsonSerializer.SerializeToElement(new
        {
            schema_version = 1, phrase = "Mały Książę", dictionary_translation = "Маленький принц", source_language = "pl", target_language = "ru",
        });
        TranslationText.ValidateInput("listening", input);
        var provider = TranslationText.ProviderBody("listening", input, "gpt-6.1-terra", 2048, "none");
        Assert.Equal(TranslationPrompts.Listening, provider.Instructions);
        Assert.Equal("listening_choices", provider.Text.Format.Name);
        TranslationText.ValidateOutput("listening", Choices("Большой принц", "Маленький король", "Большой король", "Маленький герцог"), input);
        Assert.Throws<CloudException>(() => TranslationText.ValidateOutput("listening", Choices("маленький  ПРИНЦ", "a", "b", "c"), input));
        Assert.Throws<CloudException>(() => TranslationText.ValidateOutput("listening", Choices("Ёлка", "ёлка", "b", "c"), input));
        Assert.Throws<CloudException>(() => TranslationText.ValidateOutput("listening", Choices("a", "b", "c"), input));
        Assert.Equal("INVALID_LANGUAGE", Assert.Throws<CloudException>(() => TranslationText.ValidateInput("listening", JsonSerializer.SerializeToElement(new
        {
            schema_version = 1, phrase = "x", dictionary_translation = "y", source_language = "pl", target_language = "en",
        }))).Code);

        static JsonElement Choices(params string[] values) => JsonSerializer.SerializeToElement(new { distractors = values });
    }

    [Fact]
    public void SentenceQuestionsRequireTheSelectionTheirKindNeedsAndAnswerInOneField()
    {
        var input = JsonSerializer.SerializeToElement(Question());
        TranslationText.ValidateInput("question", input);
        var provider = TranslationText.ProviderBody("question", input, "gpt-6-luna", 2048, "none");
        Assert.Equal(TranslationPrompts.Question, provider.Instructions);
        Assert.Equal("sentence_question", provider.Text.Format.Name);
        Assert.Equal("""{"answer":{"type":"string"}}""", JsonSerializer.Serialize(provider.Text.Format.Schema.Properties));
        var typed = JsonSerializer.Deserialize<QuestionInput>(provider.Input)!;
        Assert.Equal((QuestionKind.WhyThisForm, "schodzili się", (string?)null), (typed.QuestionKind, typed.SelectedText, typed.Question));
        Assert.Contains("\"question\":null", provider.Input, StringComparison.Ordinal);
        // The grammar and simpler kinds need no selection; custom needs its question, the others must leave it null.
        TranslationText.ValidateInput("question", JsonSerializer.SerializeToElement(Question(kind: "grammar", selected: null)));
        TranslationText.ValidateInput("question", JsonSerializer.SerializeToElement(Question(kind: "custom", question: "Czy to pytanie?")));
        Assert.Equal("INVALID_SELECTION", Code(Question(kind: "why_this_form", selected: null)));
        Assert.Equal("INVALID_SELECTION", Code(Question(kind: "other_meanings", selected: null)));
        Assert.Equal("INVALID_SELECTION", Code(Question(selected: "schodzili sie")));
        Assert.Equal("INVALID_REQUEST", Code(Question(kind: "grammar", question: "Dlaczego?")));
        Assert.Equal("INVALID_REQUEST", Code(Question(kind: "custom")));
        Assert.Equal("INVALID_REQUEST", Code(Question(kind: "translate")));
        Assert.Equal("INVALID_TEXT", Code(Question(sentence: new string('a', 1401))));
        Assert.Equal("INVALID_TEXT", Code(Question(sentence: new string('a', 300), selected: new string('a', 257))));
        Assert.Equal("INVALID_TEXT", Code(Question(kind: "custom", question: new string('?', 301))));
        Assert.Equal("INVALID_TEXT", Code(Question(sentence: "   ")));
        Assert.Equal("INVALID_LANGUAGE", Code(Question(source: "ru")));
        Assert.Equal("UNSUPPORTED_SCHEMA", Code(Question(schema: 2)));
        var withoutSelection = Question();
        withoutSelection.Remove("selected_text");
        Assert.Equal("INVALID_REQUEST", Code(withoutSelection));
        var withModel = Question();
        withModel["model"] = "gpt-6.1-sol";
        Assert.Equal("INVALID_REQUEST", Code(withModel));

        TranslationText.ValidateOutput("question", Answer("Это форма прошедшего времени."), input);
        Assert.Throws<CloudException>(() => TranslationText.ValidateOutput("question", Answer(new string('я', 1501)), input));
        Assert.Throws<CloudException>(() => TranslationText.ValidateOutput("question", Answer(""), input));
        Assert.Equal("INVALID_OUTPUT", Assert.Throws<CloudException>(() => TranslationText.ValidateOutput("question",
            JsonSerializer.SerializeToElement(new { answer = "a", note = "b" }), input)).Code);
        Assert.Equal("INVALID_OUTPUT", Assert.Throws<CloudException>(() => TranslationText.ValidateOutput("question",
            JsonSerializer.SerializeToElement(new { text = "a" }), input)).Code);
        Assert.Throws<ArgumentException>(() => TranslationProtocol.Schema("unknown"));

        static string Code(JsonObject body) => Assert.Throws<CloudException>(() => TranslationText.ValidateInput("question", JsonSerializer.SerializeToElement(body))).Code;
        static JsonElement Answer(string text) => JsonSerializer.SerializeToElement(new { answer = text });
    }

    [Fact]
    public void APageIsTranslatedSentenceBySentenceAndCostsAUnitForEveryThreeSentences()
    {
        static JsonElement Page(object sentences, int schema = 1, string source = "pl", string target = "ru") => JsonSerializer.SerializeToElement(new
        {
            schema_version = schema, sentences, source_language = source, target_language = target,
        });
        static string Code(JsonElement body) => Assert.Throws<CloudException>(() => TranslationText.ValidateInput("page", body)).Code;
        static JsonElement Translations(params string[] values) => JsonSerializer.SerializeToElement(new { translations = values });

        var input = Page(new[] { "Ala ma kota.", "Kot ma Alę.", "Pies śpi.", "Jest noc." });
        TranslationText.ValidateInput("page", input);
        var provider = TranslationText.ProviderBody("page", input, "gpt-6-luna", 2048, "none");
        Assert.Equal((TranslationPrompts.Page, "page_translation"), (provider.Instructions, provider.Text.Format.Name));
        // The schema fixes the number of translations, so the model cannot merge or drop a sentence.
        Assert.Equal("""{"translations":{"type":"array","minItems":4,"maxItems":4,"items":{"type":"string"}}}""",
            JsonSerializer.Serialize(provider.Text.Format.Schema.Properties));
        Assert.Equal(4, JsonSerializer.Deserialize<PageInput>(provider.Input)!.Sentences.Count);

        // One unit for every three sentences begun; every other kind costs one.
        foreach (var (count, units) in new[] { (1, 1), (3, 1), (4, 2), (6, 2), (7, 3), (24, 8) })
            Assert.Equal(units, TranslationText.Units("page", Page(Enumerable.Repeat("Zdanie.", count))));
        Assert.Equal(1, TranslationText.Units("context", JsonSerializer.SerializeToElement(Request())));
        Assert.Equal(1, TranslationText.Units("question", JsonSerializer.SerializeToElement(Question())));

        Assert.Equal("INVALID_SENTENCES", Code(Page(Array.Empty<string>())));
        Assert.Equal("INVALID_SENTENCES", Code(Page(Enumerable.Repeat("Zdanie.", TranslationText.PageSentenceLimit + 1))));
        Assert.Equal("INVALID_SENTENCES", Code(Page("Zdanie.")));
        TranslationText.ValidateInput("page", Page(Enumerable.Repeat(new string('a', 500), 4)));
        Assert.Equal("INVALID_SENTENCES", Code(Page(Enumerable.Repeat(new string('a', 501), 4))));
        Assert.Equal("INVALID_TEXT", Code(Page(new[] { "Zdanie.", " " })));
        Assert.Equal("INVALID_TEXT", Code(Page(new object[] { "Zdanie.", 1 })));
        Assert.Equal("INVALID_TEXT", Code(Page(new[] { new string('a', 1401) })));
        Assert.Equal("INVALID_LANGUAGE", Code(Page(new[] { "Zdanie." }, target: "en")));
        Assert.Equal("UNSUPPORTED_SCHEMA", Code(Page(new[] { "Zdanie." }, schema: 2)));
        Assert.Equal("INVALID_REQUEST", Code(JsonSerializer.SerializeToElement(new
        {
            schema_version = 1, sentences = new[] { "Zdanie." }, source_language = "pl", target_language = "ru", model = "gpt-6.1-sol",
        })));

        TranslationText.ValidateOutput("page", Translations("У Али кот.", "У кота Аля.", "Собака спит.", "Ночь."), input);
        foreach (var wrong in new[] { Translations("У Али кот.", "У кота Аля.", "Собака спит."), Translations("1", "2", "3", "4", "5"), Translations("1", "2", "3", "") })
            Assert.Throws<CloudException>(() => TranslationText.ValidateOutput("page", wrong, input));
        Assert.Equal("INVALID_OUTPUT", Assert.Throws<CloudException>(() => TranslationText.ValidateOutput("page",
            JsonSerializer.SerializeToElement(new { translations = new[] { "1", "2", "3", "4" }, note = "x" }), input)).Code);
    }

    [Fact]
    public void PhraseOnlySupportsLongContextAndExplicitlyOmitsWordExplanations()
    {
        var payload = Request();
        var selected = string.Join(' ', Enumerable.Repeat("długie", 50));
        payload["selected_text"] = selected;
        payload["context"] = selected;
        payload["selection_location_utf16"] = 0;
        payload["selection_length_utf16"] = selected.Length;
        payload["words_to_explain"] = new JsonArray();
        var input = JsonSerializer.SerializeToElement(payload);
        TranslationText.ValidateInput("context", input);
        TranslationText.ValidateOutput("context", JsonSerializer.SerializeToElement(new
        {
            phrase_translation = new string('я', 1800), word_explanations = Array.Empty<object>(),
        }), input);
        payload["words_to_explain"] = new JsonArray("długie");
        Assert.Equal("INVALID_TEXT", Assert.Throws<CloudException>(() => TranslationText.ValidateInput("context", JsonSerializer.SerializeToElement(payload))).Code);
    }

    [Theory]
    [InlineData(500, "{}", true, InferenceFailureReason.ProviderError)]
    [InlineData(429, "{}", false, InferenceFailureReason.RateLimited)]
    [InlineData(429, """{"error":{"type":"insufficient_quota","code":"insufficient_quota"}}""", false, InferenceFailureReason.QuotaExhausted)]
    [InlineData(401, """{"error":{"code":"invalid_api_key"}}""", false, InferenceFailureReason.Unauthorized)]
    [InlineData(403, "not json", false, InferenceFailureReason.Unauthorized)]
    [InlineData(404, "{}", false, InferenceFailureReason.ModelUnavailable)]
    [InlineData(400, """{"error":{"code":"model_not_found"}}""", false, InferenceFailureReason.ModelUnavailable)]
    [InlineData(400, "{}", false, InferenceFailureReason.Rejected)]
    [InlineData(302, "{}", false, InferenceFailureReason.Rejected)]
    public async Task ProviderFailureClassificationUsesOneExternalRequest(int status, string body, bool uncertain, InferenceFailureReason reason)
    {
        using var transport = new ResponseTransport((HttpStatusCode)status, body);
        using var client = new HttpClient(transport);
        var provider = new OpenAiResponse(client, "fake-key");
        var error = await Assert.ThrowsAsync<InferenceFailure>(() => provider.Generate(new { }, value => value, default));
        Assert.Equal(uncertain, error.Uncertain);
        Assert.Equal(reason, error.Reason);
        Assert.Equal(status, error.Status);
        Assert.Equal(1, transport.Requests);
    }

    [Fact]
    public async Task ProviderValidatesStructuredOutputAndRetainsTokenUsageOnRefusals()
    {
        const string refusal = """
            {"status":"completed","output":[{"content":[{"type":"refusal"}]}],"usage":{"input_tokens":20,"output_tokens":6}}
            """;
        using var transport = new ResponseTransport(HttpStatusCode.OK, refusal);
        using var client = new HttpClient(transport);
        var provider = new OpenAiResponse(client, "fake-key");
        var error = await Assert.ThrowsAsync<InferenceFailure>(() => provider.Generate(new { },
            value => throw new InvalidOperationException("Refusal reached result validation"), default));
        Assert.Equal(new TokenUsage(20, 6), error.Usage);
        Assert.False(error.Uncertain);
    }

    private static JsonObject Request() => new()
    {
        ["schema_version"] = 1, ["selected_text"] = "kot kot pies", ["context"] = "😀 kot kot pies!",
        ["selection_location_utf16"] = 3, ["selection_length_utf16"] = 12, ["source_language"] = "pl", ["target_language"] = "ru",
        ["words_to_explain"] = new JsonArray("kot", "kot", "pies"),
    };

    /// <summary>A sentence question body; <c>selected</c> and <c>question</c> stay in the body as <c>null</c> when not given.</summary>
    private static JsonObject Question(int schema = 1, string sentence = "Dlaczego schodzili się tak wcześnie?", string? selected = "schodzili się",
        string kind = "why_this_form", string? question = null, string source = "pl") => new()
    {
        ["schema_version"] = schema, ["sentence"] = sentence, ["selected_text"] = selected, ["question_kind"] = kind, ["question"] = question,
        ["source_language"] = source, ["target_language"] = "ru",
    };

    private sealed class ResponseTransport(HttpStatusCode status, string body) : HttpMessageHandler
    {
        public int Requests { get; private set; }
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Requests++;
            Assert.Equal(HttpMethod.Post, request.Method);
            Assert.Equal("https://api.openai.com/v1/responses", request.RequestUri!.AbsoluteUri);
            return Task.FromResult(new HttpResponseMessage(status) { Content = new StringContent(body) });
        }
    }
}
