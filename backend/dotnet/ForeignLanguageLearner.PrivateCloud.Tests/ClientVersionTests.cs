using System.Text.Json;
using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class ClientVersionTests
{
    private static readonly MinimumVersions Minimums = new(Ios: new Version("1.2.0"), Android: new Version("2.0.0"));

    internal static CloudRequest Request(string route, string? client) => new(JsonSerializer.SerializeToElement(new
    {
        routeKey = route, headers = client is null ? [] : new Dictionary<string, string> { ["x-client"] = client },
    }));

    [Theory]
    [InlineData("ios/0.1.0/4.1/release")]
    [InlineData("android/12.0.3/57/debug")]
    public void TheHeaderNamesTheBuildOfTheApp(string header) => Assert.Equal(header, ClientVersion.Of(Request("GET /v1/me", header))!.ToString());

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("ios/1.2/4/release")]
    [InlineData("web/1.2.0/4/release")]
    [InlineData("ios/1.2.0/4/release\n")]
    [InlineData("ios/1.2.0/4/release/tekst")]
    public void AnythingElseIsNotAnAppAndIsServed(string? header)
    {
        Assert.Null(ClientVersion.Of(Request("GET /v1/me", header)));
        Minimums.Require(Request("GET /v1/me", header));
    }

    [Theory]
    [InlineData("ios/1.1.9/40/release")]
    [InlineData("ios/0.10.0/40/release")]
    [InlineData("android/1.2.0/40/release")]
    public void AnOutdatedAppIsAskedToUpdate(string header)
    {
        foreach (var route in new[] { "GET /v1/me", "GET /v1/catalog/public-books", "POST /v1/context-analyses" })
        {
            var error = Assert.Throws<CloudException>(() => Minimums.Require(Request(route, header)));
            Assert.Equal(("UPDATE_REQUIRED", 426), (error.Code, error.Status));
        }
    }

    [Theory]
    [InlineData("ios/1.2.0/1/release")]
    [InlineData("ios/1.10.0/1/release")]
    [InlineData("android/2.0.0/1/release")]
    [InlineData("ios/0.1.0/1/debug")]
    public void ACurrentAppAndADebugBuildAreServed(string header) => Minimums.Require(Request("GET /v1/me", header));

    [Theory]
    [InlineData("POST /v1/purchases/apple")]
    [InlineData("POST /v1/purchases/google")]
    [InlineData("DELETE /v1/me")]
    [InlineData("POST /v1/feedback")]
    public void AnOutdatedAppStillReportsAPaidPurchaseDeletesTheAccountAndSendsFeedback(string route) =>
        Minimums.Require(Request(route, "ios/0.0.1/1/release"));

    [Fact]
    public void WithoutMinimumsEveryVersionIsServed() => new MinimumVersions(null, null).Require(Request("GET /v1/me", "ios/0.0.1/1/release"));

    [Fact]
    public void ARefusalIsLoggedWithItsCodeAndTheApp() =>
        Assert.Equal("""{"event":"api_refused","route":"POST /v1/context-analyses","status":403,"code":"TRIAL_EXHAUSTED","client":"ios/0.1.0/4.1/release"}""",
            PrivateCloudJson.Serialize(ApiRefusedLog.Of(Request("POST /v1/context-analyses", "ios/0.1.0/4.1/release"), new CloudException("TRIAL_EXHAUSTED", 403))));
}
