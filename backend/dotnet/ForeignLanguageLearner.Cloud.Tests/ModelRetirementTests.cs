using System.Net;
using System.Text.Json;
using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.Cloud.Tests;

public sealed class ModelRetirementTests
{
    private const string Models = """
        {"object":"list","data":[{"id":"gpt-6-luna","object":"model","created":1,"owned_by":"openai","shutdown_date":null},
        {"id":"gpt-6.1-terra","object":"model","created":1,"owned_by":"openai"},
        {"id":"retiring","object":"model","created":1,"owned_by":"openai","shutdown_date":"2027-01-14"}],"has_more":false}
        """;

    [Fact]
    public async Task ModelsWithoutAnAnnouncedShutdownPassWithoutADaysLeftMetric()
    {
        var (passed, lines) = await Check(HttpStatusCode.OK, Models, "gpt-6-luna", "gpt-6.1-terra", "gpt-6-luna");
        Assert.True(passed);
        Assert.Equal(["model_checked", "model_checked", "model_check_passed"], lines.Select(line => line.GetProperty("event").GetString()));
        Assert.All(lines.Take(2), line => Assert.False(line.TryGetProperty("ModelDaysLeft", out _)));
        Assert.Equal(1, lines[0].GetProperty("dated_models").GetInt32());
    }

    [Fact]
    public async Task AnAnnouncedShutdownIsMeasuredInDays()
    {
        var (passed, lines) = await Check(HttpStatusCode.OK, Models, "retiring");
        Assert.True(passed);
        Assert.Equal(20, lines[0].GetProperty("ModelDaysLeft").GetInt32());
        Assert.Equal("2027-01-14", lines[0].GetProperty("shutdown_date").GetString());
        var metric = lines[0].GetProperty("_aws").GetProperty("CloudWatchMetrics")[0];
        Assert.Equal("ModelDaysLeft", metric.GetProperty("Metrics")[0].GetProperty("Name").GetString());
    }

    [Theory]
    [InlineData(200, Models, "model_unavailable")]
    [InlineData(401, "{}", "unauthorized")]
    [InlineData(500, "{}", "provider_error")]
    [InlineData(200, "{}", "invalid_output")]
    [InlineData(200, """{"data":[{"id":"gpt-5-nano","shutdown_date":"soon"}]}""", "invalid_output")]
    public async Task AFailureIsReportedUnderItsReasonAndTheCheckDoesNotPass(int status, string body, string reason)
    {
        var (passed, lines) = await Check((HttpStatusCode)status, body, "gpt-5-nano");
        Assert.False(passed);
        var line = Assert.Single(lines);
        Assert.Equal((reason, "check-primary"), (line.GetProperty("Reason").GetString(), line.GetProperty("Slot").GetString()));
    }

    [Fact]
    public async Task AFailedKeyDoesNotHideTheOtherOne()
    {
        using var refused = new HttpClient(new Answer(HttpStatusCode.Unauthorized, "{}"));
        using var working = new HttpClient(new Answer(HttpStatusCode.OK, Models));
        var lines = new List<string>();
        Assert.False(await new ModelRetirementCheck(new InferenceTelemetry("operator", lines.Add), new Today()).Run(
            [new("check-primary", new OpenAiModels(refused, "a"), ["gpt-6-luna"]), new("check-fallback", new OpenAiModels(working, "b"), ["retiring"])], default));
        Assert.Equal(2, lines.Count);
        Assert.Contains("\"ModelDaysLeft\":20", lines[1], StringComparison.Ordinal);
    }

    private static async Task<(bool Passed, JsonElement[] Lines)> Check(HttpStatusCode status, string body, params string[] models)
    {
        using var client = new HttpClient(new Answer(status, body));
        var lines = new List<string>();
        var passed = await new ModelRetirementCheck(new InferenceTelemetry("operator", lines.Add), new Today())
            .Run([new("check-primary", new OpenAiModels(client, "key"), models)], default);
        return (passed, lines.Select(line => JsonSerializer.Deserialize<JsonElement>(line)).ToArray());
    }

    private sealed class Today : TimeProvider
    {
        public override DateTimeOffset GetUtcNow() => new(2026, 12, 25, 6, 0, 0, TimeSpan.Zero);
    }

    private sealed class Answer(HttpStatusCode status, string body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(status) { Content = new StringContent(body) });
    }
}
