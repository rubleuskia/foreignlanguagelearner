using System.Security.Cryptography;
using System.Text.Json;
using Xunit;

namespace ForeignLanguageLearner.GooglePlay.Tests;

public sealed class GooglePlayGatewayTests : IDisposable
{
    private static readonly Guid Account = Guid.Parse("6f1c7f0e-52a7-8c5e-9d3f-0c5b7a1e2d34");
    private readonly FakeGooglePlay google = new();

    private static async Task Refused(string code, int status, Func<Task> action)
    {
        var error = await Assert.ThrowsAsync<GooglePlayException>(action);
        Assert.Equal((code, status), (error.Code, error.Status));
    }

    [Theory]
    [InlineData("ACTIVE", 5, 5)]
    [InlineData("IN_GRACE_PERIOD", 5, 5)]
    [InlineData("CANCELED", 5, 5)]
    [InlineData("CANCELED", -5, -5)]
    [InlineData("ON_HOLD", 5, 0)]
    [InlineData("PAUSED", -5, -5)]
    [InlineData("EXPIRED", 5, 0)]
    [InlineData("PENDING", 5, 0)]
    [InlineData("PENDING_PURCHASE_CANCELED", 5, 0)]
    public async Task OnlyPaidTimeGivesAccess(string state, int expiresIn, int accessFor)
    {
        google.Buy("t", Account, TimeSpan.FromHours(1));
        google.Set("t", state, TimeSpan.FromHours(expiresIn));
        var subscription = await google.Gateway.Status("t");
        Assert.Equal(google.Clock.GetUtcNow().AddHours(accessFor).ToUnixTimeSeconds(), subscription.AccessExpiresAt);
        Assert.Equal((FakeGooglePlay.Premium, Account.ToString("D"), true), (subscription.ProductId, subscription.AccountId, subscription.NeedsAcknowledgement));
    }

    [Fact]
    public async Task OnlyKnownPurchasesOfThisAppAreRead()
    {
        await Refused("INVALID_GOOGLE_PURCHASE", 400, () => google.Gateway.Status("made/up?token"));
        google.Buy("other", Account, TimeSpan.FromHours(1), product: "something");
        await Refused("UNSUPPORTED_PRODUCT", 400, () => google.Gateway.Status("other"));
        google.Buy("anonymous", null, TimeSpan.FromHours(1));
        await Refused("ACCOUNT_BINDING_REQUIRED", 409, () => google.Gateway.Status("anonymous"));
        google.Buy("future", Account, TimeSpan.FromHours(1));
        google.Set("future", "SOMETHING_NEW");
        await Refused("GOOGLE_STATUS_UNAVAILABLE", 503, () => google.Gateway.Status("future"));
        google.Set("future", "ACTIVE");
        google.Purchase("future")["lineItems"] = new[] { new { productId = FakeGooglePlay.Premium } };
        await Refused("GOOGLE_STATUS_UNAVAILABLE", 503, () => google.Gateway.Status("future"));
        google.Down = true;
        await Refused("GOOGLE_STATUS_UNAVAILABLE", 503, () => google.Gateway.Status("other"));
    }

    [Fact]
    public async Task AnUnpaidReplacementLeavesTheEarlierPurchase()
    {
        google.Buy("new", Account, TimeSpan.FromHours(1), replaces: "old");
        google.Set("new", "PENDING");
        Assert.Null((await google.Gateway.Status("new")).ReplacedToken);
        google.Set("new", "ACTIVE");
        Assert.Equal("old", (await google.Gateway.Status("new")).ReplacedToken);
    }

    [Fact]
    public async Task AccessTokenIsReusedUntilItIsAboutToExpire()
    {
        google.Buy("t", Account, TimeSpan.FromDays(1));
        await google.Gateway.Status("t");
        await google.Gateway.Status("t");
        Assert.Equal(1, google.TokenRequests);
        google.Clock.Advance(TimeSpan.FromMinutes(56));
        await google.Gateway.Status("t");
        Assert.Equal(2, google.TokenRequests);
    }

    [Fact]
    public async Task APushNamesThePurchase()
    {
        Assert.Equal("t", await google.Gateway.Notification(google.Authorization(), google.Notification("t")));
        Assert.Equal("t", await google.Gateway.Notification(google.Authorization(), google.Notification("t", "voidedPurchaseNotification")));
        Assert.Null(await google.Gateway.Notification(google.Authorization(), google.Notification("t", "oneTimeProductNotification")));
        Assert.Null(await google.Gateway.Notification(google.Authorization(), google.Notification("t", package: "com.example.other")));
        Assert.Null(await google.Gateway.Notification(google.Authorization(),
            FakeGooglePlay.Push("""{"version":"1.0","packageName":"com.example.reader","testNotification":{"version":"1.0"}}""")));
        Assert.Null(await google.Gateway.Notification(google.Authorization(), FakeGooglePlay.Push("not json")));
        Assert.Null(await google.Gateway.Notification(google.Authorization(), JsonSerializer.SerializeToElement(new[] { 1 })));
        Assert.Equal(1, google.KeyRequests);
    }

    [Fact]
    public async Task AForgedPushIsRefused()
    {
        using var stranger = RSA.Create(2048);
        string?[] forged =
        [
            null, "", "Bearer ", "Bearer a.b.c", "Basic dXNlcjpwYXNz",
            google.Authorization(signer: stranger),
            google.Authorization(algorithm: "none"),
            google.Authorization(algorithm: "HS256"),
            google.Authorization(claims => claims["aud"] = "https://example.com"),
            // Google signs a token for any service account of any project.
            google.Authorization(claims => claims["email"] = "stranger@example.iam.gserviceaccount.com"),
            google.Authorization(claims => claims["email_verified"] = false),
            google.Authorization(claims => claims["iss"] = "https://example.com"),
            google.Authorization(claims => claims["exp"] = google.Clock.GetUtcNow().AddMinutes(-2).ToUnixTimeSeconds()),
            google.Authorization(claims => claims.Remove("exp")),
        ];
        foreach (var authorization in forged)
            await Refused("INVALID_GOOGLE_NOTIFICATION", 401, () => google.Gateway.Notification(authorization, google.Notification("t")));
    }

    [Fact]
    public async Task UnknownKeysDoNotMakeUsAskGoogleEachTime()
    {
        for (var attempt = 0; attempt < 5; attempt++)
            await Refused("INVALID_GOOGLE_NOTIFICATION", 401, () => google.Gateway.Notification(google.Authorization(keyId: $"k{attempt}"), google.Notification("t")));
        Assert.Equal(1, google.KeyRequests);
        google.Clock.Advance(TimeSpan.FromMinutes(6));
        await Refused("INVALID_GOOGLE_NOTIFICATION", 401, () => google.Gateway.Notification(google.Authorization(keyId: "k"), google.Notification("t")));
        Assert.Equal(2, google.KeyRequests);
    }

    public void Dispose() => google.Dispose();
}
