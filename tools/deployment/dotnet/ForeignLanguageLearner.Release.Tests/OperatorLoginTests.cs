using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class OperatorLoginTests
{
    [Fact]
    public void CognitoRequestKeepsAwsFieldNames()
    {
        var body = OperatorLogin.Body(new { ClientId = "client", AuthFlow = "USER_PASSWORD_AUTH", AuthParameters = new { USERNAME = "operator" } });
        Assert.Equal("""{"ClientId":"client","AuthFlow":"USER_PASSWORD_AUTH","AuthParameters":{"USERNAME":"operator"}}""", body);
    }

    [Fact]
    public void SessionFileHoldsOnlyClientAndRefreshToken() =>
        Assert.Equal("""{"client_id":"client","refresh_token":"refresh"}""", OperatorLogin.Session("client", "refresh"));
}
