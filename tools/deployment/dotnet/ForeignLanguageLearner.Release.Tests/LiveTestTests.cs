using System.Net;
using System.Text;
using System.Text.Json;
using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class LiveTestTests
{
    [Fact]
    public void SelectionsPointAtTheirWords()
    {
        foreach (var body in LiveTestRequest.All.Select(request => request.Body).OfType<LiveTestRequest.SelectionBody>())
            Assert.Equal(body.SelectedText, body.Context.Substring(body.Location, body.Length));
    }

    [Fact]
    public void QuestionSendsItsNullableFields()
    {
        var question = LiveTestRequest.All.Single(request => request.Path == "v1/sentence-questions");
        using var json = JsonDocument.Parse(JsonSerializer.Serialize(question.Body, question.Body.GetType()));
        Assert.Equal(["question", "question_kind", "schema_version", "selected_text", "sentence", "source_language", "target_language"],
            json.RootElement.EnumerateObject().Select(field => field.Name).Order(StringComparer.Ordinal));
        Assert.Equal(JsonValueKind.Null, json.RootElement.GetProperty("question").ValueKind);
    }

    [Theory]
    [InlineData(200, """{"state":"succeeded","result":{"answer":"Да"}}""", true, """{"answer":"Да"}""")]
    [InlineData(200, """{"state":"failed"}""", false, """{"state":"failed"}""")]
    [InlineData(202, """{"state":"outcome_unknown"}""", false, """HTTP 202 {"state":"outcome_unknown"}""")]
    [InlineData(403, """{"error":{"code":"TRIAL_EXHAUSTED"}}""", false, """HTTP 403 {"error":{"code":"TRIAL_EXHAUSTED"}}""")]
    public async Task OnlyASucceededRequestPasses(int status, string reply, bool passed, string answer)
    {
        var handler = new Handler(status, reply);
        using var api = new LiveTestApi("https://api.example.com", "token", handler);
        Assert.Equal((passed, answer), await api.Send(LiveTestRequest.All[0]));
        Assert.Equal("Bearer token", handler.Request!.Headers.Authorization!.ToString());
        Assert.True(Guid.TryParseExact(handler.Request.Headers.GetValues("Idempotency-Key").Single(), "D", out _));
    }

    [Fact]
    public async Task AnOperatorIsNotATestUser()
    {
        using var user = new LiveTestApi("https://api.example.com", "token", new Handler(200, """{"library":{"model_requests":{"limit":100,"used":97,"remaining":3}}}"""));
        Assert.Equal(3, await user.RemainingRequests());
        using var operatorApi = new LiveTestApi("https://api.example.com", "token", new Handler(200, """{"role":"operator"}"""));
        await Assert.ThrowsAsync<InvalidOperationException>(() => operatorApi.RemainingRequests());
    }

    private sealed class Handler(int status, string reply) : HttpMessageHandler
    {
        public HttpRequestMessage? Request { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Request = request;
            return Task.FromResult(new HttpResponseMessage((HttpStatusCode)status) { Content = new StringContent(reply, Encoding.UTF8, "application/json") });
        }
    }
}
