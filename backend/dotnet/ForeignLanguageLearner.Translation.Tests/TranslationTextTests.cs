using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.Translation.Tests;

public sealed class TranslationTextTests
{
    [Fact]
    public void Utf16SelectionAndOrderedRepeatedWordsMatchTheSource()
    {
        var payload = Request();
        var input = JsonSerializer.SerializeToElement(payload);
        TranslationText.ValidateInput("context", input);
        var provider = TranslationText.ProviderBody("context", input, "gpt-5-mini", 2048, "minimal");
        Assert.Equal("gpt-5-mini", provider.Model);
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
    public void ListeningKeepsTheDictionaryAnswerAndRejectsDuplicateChoices()
    {
        var input = JsonSerializer.SerializeToElement(new
        {
            schema_version = 1, phrase = "Mały Książę", dictionary_translation = "Маленький принц", source_language = "pl", target_language = "ru",
        });
        TranslationText.ValidateInput("listening", input);
        var provider = TranslationText.ProviderBody("listening", input, "gpt-5-mini", 2048, "minimal");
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
