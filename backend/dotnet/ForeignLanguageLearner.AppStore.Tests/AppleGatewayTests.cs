using System.Security.Cryptography;
using Xunit;

namespace ForeignLanguageLearner.AppStore.Tests;

public sealed class AppleGatewayTests : IDisposable
{
    private static readonly PurchaseChain Chain = new(AppleApplication.Sandbox, "100");
    private readonly FakeAppStore store = new();
    private readonly Guid account = Guid.NewGuid();

    private long Now => store.Apple.Clock.GetUtcNow().ToUnixTimeSeconds();
    private static long Hours(int hours) => hours * 3600L;

    [Fact]
    public async Task PurchaseAndNestedNotificationUseBothCertificateRevocationChecks()
    {
        store.Apple.UseDelegate = true;
        Assert.Equal(new PurchaseBinding(Chain, account.ToString()), await store.Gateway.Purchase(store.Buy("100", account)));
        Assert.Equal(Chain, await store.Gateway.Notification(store.Notification("DID_RENEW", "100")));
        Assert.Equal(new[] { "intermediate", "leaf" }, store.Apple.CheckedSerials);
        var forged = store.Apple.Sign(new
        {
            notificationType = "DID_RENEW",
            data = new { bundleId = store.Apple.Application.BundleId, environment = "Sandbox", signedTransactionInfo = "bad.signature.parts" },
        });
        Assert.Equal("INVALID_APPLE_SIGNATURE", await Refusal(() => store.Gateway.Notification(forged)));
    }

    [Fact]
    public async Task StatusFollowsTheSubscription()
    {
        store.Buy("100", account, period: TimeSpan.FromHours(10));
        await Expect(SubscriptionStatus.Subscribed, Now + Hours(10));

        store.Grace("100", TimeSpan.FromHours(16));
        await Expect(SubscriptionStatus.GracePeriod, Now + Hours(16));

        // Apple has stopped the subscription, whatever the signed expiry says.
        store.RetryBilling("100");
        await Expect(SubscriptionStatus.BillingRetry, Now);
        store.Expire("100");
        await Expect(SubscriptionStatus.Expired, Now);

        store.Renew("100", TimeSpan.FromHours(20));
        await Expect(SubscriptionStatus.Subscribed, Now + Hours(20));

        store.Refund("100");
        var refunded = Now;
        store.Apple.Clock.Advance(TimeSpan.FromHours(1));
        await Expect(SubscriptionStatus.Revoked, refunded);
    }

    [Fact]
    public async Task UnclearStatusNeverGrantsAccess()
    {
        store.Buy("100", account);
        store.Grace("100", TimeSpan.FromHours(1));
        store.Renewal("100")["originalTransactionId"] = "foreign";
        Assert.Equal("APPLE_STATUS_UNAVAILABLE", await Refusal(() => store.Gateway.Status(Chain)));
        Assert.Equal("APPLE_STATUS_UNAVAILABLE", await Refusal(() => store.Gateway.Status(Chain with { Id = "unknown" })));
        store.Renew("100", TimeSpan.FromHours(1));
        store.Down = true;
        Assert.Equal("APPLE_STATUS_UNAVAILABLE", await Refusal(() => store.Gateway.Status(Chain)));
    }

    [Theory]
    [InlineData("productId", "unknown", "UNSUPPORTED_PRODUCT")]
    [InlineData("inAppOwnershipType", "FAMILY_SHARED", "UNSUPPORTED_OWNERSHIP")]
    [InlineData("appAccountToken", "invalid", "ACCOUNT_BINDING_REQUIRED")]
    public async Task PurchaseRequiresASoldProductItsBuyerAndAnAccount(string field, string value, string errorCode)
    {
        store.Buy("100", account);
        store.Transaction("100")[field] = value;
        Assert.Equal(errorCode, await Refusal(() => store.Gateway.Purchase(store.Signed("100"))));
        // Refusing the notification would only make Apple repeat it.
        Assert.Null(await store.Gateway.Notification(store.Notification("SUBSCRIBED", "100")));
    }

    [Fact]
    public async Task NotificationWithoutATransactionConcernsNoSubscription() =>
        Assert.Null(await store.Gateway.Notification(store.Notification("TEST", null)));

    [Fact]
    public void EmbeddedRootIsAppleRootCaG3() => Assert.Equal("63343abfb89a6a03ebb57e9b3f5fa7be7c4f5c756f3017b3a8c488c3653e9179",
        Convert.ToHexStringLower(SHA256.HashData(Assert.Single(AppleTrustRoots.Load()))));

    private async Task Expect(SubscriptionStatus status, long expires) =>
        Assert.Equal(new Subscription(Chain, FakeAppStore.Monthly, account.ToString(), status, expires), await store.Gateway.Status(Chain));

    private static async Task<string> Refusal(Func<Task> action) => (await Assert.ThrowsAsync<AppStoreException>(action)).Code;

    public void Dispose() => store.Dispose();
}
