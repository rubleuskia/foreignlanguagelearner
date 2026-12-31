using System.Net;
using System.Text.Json;
using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.Cloud.Tests;

public sealed class InferenceFailoverTests
{
    private const string Completed = """
        {"status":"completed","output":[{"content":[{"type":"output_text","text":"{\"ok\":true}"}]}],"usage":{"input_tokens":3,"output_tokens":2}}
        """;

    [Fact]
    public void CredentialsDefaultTheFallbackToTheCheapestModel()
    {
        var credentials = InferenceCredentials.Parse("""{"api_key":"primary","fallback_api_key":"spare"}""");
        Assert.Equal(new InferenceCredentials("primary", "spare", "gpt-6-luna"), credentials);
        Assert.Null(InferenceCredentials.Parse("""{"api_key":"primary"}""").FallbackApiKey);
        Assert.Null(InferenceCredentials.Parse("""{"api_key":"same","fallback_api_key":"same"}""").FallbackApiKey);
        Assert.Equal("gpt-6.1-terra", InferenceCredentials.Parse("""{"api_key":"a","fallback_api_key":"b","fallback_model":"gpt-6.1-terra"}""").FallbackModel);
        Assert.Throws<InvalidDataException>(() => InferenceCredentials.Parse("""{"api_key":"a","fallback_model":"gpt-unknown"}"""));
        Assert.Throws<InvalidDataException>(() => InferenceCredentials.Parse("""{"api_key":" a"}"""));
        Assert.Throws<InvalidDataException>(() => InferenceCredentials.Parse("""{}"""));
    }

    [Theory]
    [InlineData(401, "{}", "unauthorized")]
    [InlineData(429, """{"error":{"code":"insufficient_quota"}}""", "quota_exhausted")]
    [InlineData(429, "{}", "rate_limited")]
    [InlineData(404, "{}", "model_unavailable")]
    public async Task KeyFailuresAreRetriedOnceOnTheFallbackKeyWithTheFallbackModel(int status, string body, string reason)
    {
        using var transport = new KeyedTransport(new()
        {
            ["primary"] = ((HttpStatusCode)status, body), ["spare"] = (HttpStatusCode.OK, Completed),
        });
        using var client = new HttpClient(transport);
        var lines = new List<string>();
        var failover = new InferenceFailover(new OpenAiResponse(client, "primary"), new OpenAiResponse(client, "spare"), "gpt-6-luna",
            new InferenceTelemetry("operator", lines.Add));
        var (result, usage) = await failover.Generate<object>(Body(), value => value, default);
        Assert.True(result.GetProperty("ok").GetBoolean());
        Assert.Equal(new TokenUsage(3, 2), usage);
        Assert.Equal(["primary", "spare"], transport.Keys);
        Assert.Equal("gpt-6-luna", transport.Models[1]);
        Assert.Equal("none", transport.Efforts[1]);
        using var failure = JsonDocument.Parse(lines[0]);
        Assert.Equal(reason, failure.RootElement.GetProperty("Reason").GetString());
        Assert.Equal("primary", failure.RootElement.GetProperty("Slot").GetString());
        Assert.Equal(1, failure.RootElement.GetProperty("ProviderFailure").GetInt32());
        var directive = failure.RootElement.GetProperty("_aws").GetProperty("CloudWatchMetrics")[0];
        Assert.Equal("FLL/Inference", directive.GetProperty("Namespace").GetString());
        using var served = JsonDocument.Parse(lines[1]);
        Assert.Equal(1, served.RootElement.GetProperty("FallbackServed").GetInt32());
    }

    /// <summary>A precise translation is paid as one of its model: a cheaper model must not answer it.</summary>
    [Fact]
    public async Task ARequestThatKeepsItsModelIsRepeatedWithItOnTheFallbackKey()
    {
        using var transport = new KeyedTransport(new() { ["primary"] = (HttpStatusCode.TooManyRequests, "{}"), ["spare"] = (HttpStatusCode.OK, Completed) });
        using var client = new HttpClient(transport);
        var failover = new InferenceFailover(new OpenAiResponse(client, "primary"), new OpenAiResponse(client, "spare"), "gpt-6-luna",
            new InferenceTelemetry("operator", _ => { }));
        await failover.Generate<object>(Body(), value => value, default, keepModel: true);
        Assert.Equal(["primary", "spare"], transport.Keys);
        Assert.Equal((transport.Models[0], transport.Efforts[0]), (transport.Models[1], transport.Efforts[1]));
        Assert.NotEqual("gpt-6-luna", transport.Models[1]);
    }

    [Theory]
    [InlineData(500)]
    [InlineData(400)]
    public async Task RequestFailuresAreNotRepeated(int status)
    {
        using var transport = new KeyedTransport(new() { ["primary"] = ((HttpStatusCode)status, "{}"), ["spare"] = (HttpStatusCode.OK, Completed) });
        using var client = new HttpClient(transport);
        var lines = new List<string>();
        var failover = new InferenceFailover(new OpenAiResponse(client, "primary"), new OpenAiResponse(client, "spare"), "gpt-6-luna",
            new InferenceTelemetry("translation", lines.Add));
        await Assert.ThrowsAsync<InferenceFailure>(() => failover.Generate<object>(Body(), value => value, default));
        Assert.Equal(["primary"], transport.Keys);
        Assert.Single(lines);
    }

    [Fact]
    public async Task AFailedFallbackIsReportedAndThrown()
    {
        using var transport = new KeyedTransport(new() { ["primary"] = (HttpStatusCode.Unauthorized, "{}"), ["spare"] = (HttpStatusCode.Unauthorized, "{}") });
        using var client = new HttpClient(transport);
        var lines = new List<string>();
        var failover = new InferenceFailover(new OpenAiResponse(client, "primary"), new OpenAiResponse(client, "spare"), "gpt-6-luna",
            new InferenceTelemetry("translation", lines.Add));
        var error = await Assert.ThrowsAsync<InferenceFailure>(() => failover.Generate<object>(Body(), value => value, default));
        Assert.Equal(InferenceFailureReason.Unauthorized, error.Reason);
        Assert.Equal(["primary", "fallback"], lines.Select(line => JsonDocument.Parse(line).RootElement.GetProperty("Slot").GetString()));
    }

    [Fact]
    public async Task WithoutAFallbackKeyTheFailureIsReportedOnce()
    {
        using var transport = new KeyedTransport(new() { ["primary"] = (HttpStatusCode.TooManyRequests, """{"error":{"code":"insufficient_quota"}}""") });
        using var client = new HttpClient(transport);
        var lines = new List<string>();
        var failover = new InferenceFailover(new OpenAiResponse(client, "primary"), null, "gpt-6-luna", new InferenceTelemetry("operator", lines.Add));
        var error = await Assert.ThrowsAsync<InferenceFailure>(() => failover.Generate<object>(Body(), value => value, default));
        Assert.Equal(InferenceFailureReason.QuotaExhausted, error.Reason);
        Assert.Single(lines);
    }

    private static OpenAiRequest Body() => TranslationText.ProviderBody("word", JsonSerializer.SerializeToElement(new
    {
        schema_version = 1, selected_text = "kot", context = "kot", selection_location_utf16 = 0, selection_length_utf16 = 3,
        source_language = "pl", target_language = "ru", lemma = "kot",
    }), "gpt-6.1-terra", 2048, "low");

    private sealed class KeyedTransport(Dictionary<string, (HttpStatusCode Status, string Body)> answers) : HttpMessageHandler
    {
        public List<string> Keys { get; } = [];
        public List<string?> Models { get; } = [];
        public List<string?> Efforts { get; } = [];

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var key = request.Headers.Authorization!.Parameter!;
            Keys.Add(key);
            using var body = JsonDocument.Parse(await request.Content!.ReadAsStringAsync(cancellationToken));
            Models.Add(body.RootElement.GetProperty("model").GetString());
            Efforts.Add(body.RootElement.GetProperty("reasoning").GetProperty("effort").GetString());
            var (status, text) = answers[key];
            return new HttpResponseMessage(status) { Content = new StringContent(text) };
        }
    }
}
