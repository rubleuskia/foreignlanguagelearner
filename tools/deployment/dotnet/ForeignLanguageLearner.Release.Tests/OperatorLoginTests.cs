using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class OperatorLoginTests
{
    private const string Login = "https://fll-operator-123456789012.auth.eu-north-1.amazoncognito.com";

    [Fact]
    public void SessionFileHoldsOnlyClientLoginUrlAndRefreshToken() =>
        Assert.Equal($$"""{"client_id":"client","login_url":"{{Login}}","refresh_token":"refresh"}""", OperatorLogin.Session("client", Login, "refresh"));

    [Fact]
    public void AuthorizeUrlGoesStraightToGoogleWithPkce()
    {
        var request = new OperatorAuthorization(Login, "client");
        var url = new Uri(request.Url());
        Assert.Equal(Login + "/oauth2/authorize", url.GetLeftPart(UriPartial.Path));
        var query = url.Query.TrimStart('?').Split('&').Select(part => part.Split('=', 2))
            .ToDictionary(pair => pair[0], pair => Uri.UnescapeDataString(pair[1]));
        Assert.Equal("Google", query["identity_provider"]);
        Assert.Equal(OperatorLogin.CallbackUrl, query["redirect_uri"]);
        Assert.Equal("S256", query["code_challenge_method"]);
        Assert.Equal(request.State, query["state"]);
        Assert.Contains("aws.cognito.signin.user.admin", query["scope"].Split(' '));
        Assert.DoesNotContain(request.Verifier, url.ToString());
    }

    [Fact]
    public void CallbackMustCarryThisStateAndOneCode()
    {
        var request = new OperatorAuthorization(Login, "client");
        Assert.Equal("a b", request.Code($"?code=a+b&state={request.State}"));
        Assert.Throws<InvalidOperationException>(() => request.Code("?code=c&state=other"));
        Assert.Throws<InvalidOperationException>(() => request.Code($"?code=c&code=d&state={request.State}"));
        Assert.Throws<InvalidOperationException>(() => request.Code($"?error=access_denied&state={request.State}"));
        Assert.Throws<InvalidOperationException>(() => request.Code($"?state={request.State}"));
    }

    [Theory]
    [InlineData("http://fll.auth.eu-north-1.amazoncognito.com")]
    [InlineData("https://fll.auth.eu-north-1.amazoncognito.com/oauth2")]
    [InlineData("https://fll.auth.eu-north-1.amazoncognito.com?x=1")]
    [InlineData("https://user@fll.auth.eu-north-1.amazoncognito.com")]
    public void LoginUrlIsOnlyAnHttpsHost(string value) => Assert.Throws<ArgumentException>(() => OperatorLogin.LoginUrl(value));

    [Fact]
    public void LoginUrlDropsATrailingSlash() => Assert.Equal(Login, OperatorLogin.LoginUrl(Login + "/"));
}
