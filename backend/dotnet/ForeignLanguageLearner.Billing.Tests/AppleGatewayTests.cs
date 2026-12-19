using System.Security.Cryptography;
using System.Text.Json;
using Xunit;

namespace ForeignLanguageLearner.Billing.Tests;

public sealed class AppleGatewayTests
{
    [Theory]
    [InlineData(1, "subscribed")]
    [InlineData(2, "expired")]
    [InlineData(3, "billing_retry")]
    [InlineData(4, "grace_period")]
    [InlineData(5, "revoked")]
    public async Task ReconcileUsesTheCurrentStatusAndSignedExpiry(int status, string expected)
    {
        using var fixture = new AppleCertificateFixture();
        using var verifier = fixture.Verifier();
        var transaction = fixture.Transaction();
        var renewal = new { originalTransactionId = "100", productId = "monthly", environment = "Sandbox", gracePeriodExpiresDate = 3000000 };
        using var gateway = new AppleGateway(fixture.Application, verifier, ["monthly"], (id, _) =>
        {
            Assert.Equal("100", id);
            return Task.FromResult(Status(fixture, fixture.Sign(transaction), status, fixture.Sign(renewal)));
        });
        var projection = await gateway.Reconcile("100", 1000);
        Assert.Equal(expected, JsonSerializer.Serialize(projection.Status).Trim('"'));
        Assert.Equal(status == 4 ? 3000 : (long)transaction["expiresDate"] / 1000, projection.AccessExpiresAt);
        Assert.Equal(1000L, projection.VerifiedAt);
        transaction["revocationDate"] = 1500000L;
        projection = await gateway.Reconcile("100", 1000);
        Assert.Equal(SubscriptionStatus.Revoked, projection.Status);
        Assert.Equal(1500L, projection.AccessExpiresAt);
    }

    [Fact]
    public async Task ForeignRenewalOrMissingCurrentStatusNeverGrantsAccess()
    {
        using var fixture = new AppleCertificateFixture();
        using var verifier = fixture.Verifier();
        var badRenewal = fixture.Sign(new { originalTransactionId = "foreign", productId = "monthly", environment = "Sandbox", gracePeriodExpiresDate = 3000000 });
        var status = Status(fixture, fixture.Sign(fixture.Transaction()), 4, badRenewal);
        using var gateway = new AppleGateway(fixture.Application, verifier, ["monthly"], (_, _) => Task.FromResult(status));
        Assert.Equal("APPLE_STATUS_UNAVAILABLE", (await Assert.ThrowsAsync<BillingException>(() => gateway.Reconcile("100", 1000))).Code);
        status = JsonSerializer.SerializeToElement(new { bundleId = fixture.Application.BundleId, environment = "Sandbox", data = Array.Empty<object>() })
            .Deserialize<AppleSubscriptionStatus>()!;
        Assert.Equal("APPLE_STATUS_UNAVAILABLE", (await Assert.ThrowsAsync<BillingException>(() => gateway.Reconcile("100", 1000))).Code);
    }

    [Theory]
    [InlineData("productId", "unknown", "UNSUPPORTED_PRODUCT")]
    [InlineData("inAppOwnershipType", "FAMILY_SHARED", "UNSUPPORTED_OWNERSHIP")]
    [InlineData("appAccountToken", "invalid", "ACCOUNT_BINDING_REQUIRED")]
    public async Task PurchaseRequiresAnApprovedProductOwnerAndBinding(string field, string value, string errorCode)
    {
        using var fixture = new AppleCertificateFixture();
        using var verifier = fixture.Verifier();
        using var gateway = new AppleGateway(fixture.Application, verifier, ["monthly"]);
        var transaction = fixture.Transaction();
        transaction[field] = value;
        Assert.Equal(errorCode, (await Assert.ThrowsAsync<BillingException>(() => gateway.Purchase(fixture.Sign(transaction)))).Code);
    }

    [Fact]
    public void RootPackageRequiresReviewedDerFingerprints()
    {
        using var fixture = new AppleCertificateFixture();
        var directory = Directory.CreateTempSubdirectory("fll-apple-roots-test-");
        try
        {
            Assert.Throws<InvalidOperationException>(() => AppleTrustRoots.Load(directory.FullName));
            File.WriteAllBytes(Path.Combine(directory.FullName, "root.cer"), fixture.Root);
            Assert.Throws<InvalidOperationException>(() => AppleTrustRoots.Load(directory.FullName, new HashSet<string> { new('0', 64) }));
            var digest = Convert.ToHexStringLower(SHA256.HashData(fixture.Root));
            Assert.Equal(fixture.Root, Assert.Single(AppleTrustRoots.Load(directory.FullName, new HashSet<string> { digest })));
        }
        finally { directory.Delete(recursive: true); }
    }

    private static AppleSubscriptionStatus Status(AppleCertificateFixture fixture, string signedTransactionInfo, int status, string signedRenewalInfo) =>
        JsonSerializer.SerializeToElement(new
        {
            bundleId = fixture.Application.BundleId, environment = fixture.Application.Environment,
            data = new[] { new { lastTransactions = new[] { new { originalTransactionId = "100", signedTransactionInfo, signedRenewalInfo, status } } } },
        }).Deserialize<AppleSubscriptionStatus>()!;
}
