using System.Net;
using System.Net.Sockets;
using System.Text.Json;
using Xunit;

namespace ForeignLanguageLearner.Billing.Tests;

public sealed class AppleSignedDataVerifierTests
{
    [Fact]
    public async Task PurchaseAndNestedNotificationUseBothCertificateRevocationChecks()
    {
        using var fixture = new AppleCertificateFixture { UseDelegate = true };
        using var verifier = fixture.Verifier();
        using var gateway = new AppleGateway(fixture.Application, verifier, ["monthly"]);
        var payload = fixture.Transaction();
        var transaction = fixture.Sign(payload);
        var purchase = await gateway.Purchase(transaction);
        Assert.Equal("100", purchase.ChainId);
        Assert.Equal(payload["appAccountToken"], purchase.AppAccountToken);

        var eventId = Guid.NewGuid().ToString();
        var notification = fixture.Sign(new
        {
            notificationUUID = eventId, notificationType = "DID_RENEW",
            data = new { bundleId = fixture.Application.BundleId, environment = "Sandbox", signedTransactionInfo = transaction },
        });
        Assert.Equal(new AppleBillingEvent(eventId, "100"), await gateway.Notification(notification));
        Assert.Equal(new[] { "intermediate", "leaf" }, fixture.CheckedSerials);
        var unverifiedNested = fixture.Sign(new
        {
            notificationUUID = eventId, notificationType = "DID_RENEW",
            data = new { bundleId = fixture.Application.BundleId, environment = "Sandbox", signedTransactionInfo = "bad.signature.parts" },
        });
        Assert.Equal("INVALID_APPLE_SIGNATURE", (await Assert.ThrowsAsync<BillingException>(() => gateway.Notification(unverifiedNested))).Code);
    }

    [Theory]
    [InlineData("Revoked")]
    [InlineData("Unknown")]
    [InlineData("WrongSerial")]
    [InlineData("Stale")]
    [InlineData("Future")]
    [InlineData("NoNextUpdate")]
    [InlineData("BadSignature")]
    [InlineData("UnauthorizedDelegate")]
    public async Task InvalidRevocationResultFailsClosed(string behavior)
    {
        using var fixture = new AppleCertificateFixture { LeafStatus = Enum.Parse<OcspResult>(behavior) };
        using var verifier = fixture.Verifier();
        var signed = fixture.Sign(fixture.Transaction());
        var error = await Assert.ThrowsAsync<BillingException>(() => verifier.Transaction(signed));
        Assert.Equal("INVALID_APPLE_SIGNATURE", error.Code);
        Assert.Equal(400, error.Status);
        Assert.Equal(new[] { "intermediate", "leaf" }, fixture.CheckedSerials);
    }

    [Theory]
    [InlineData("RetryLater")]
    [InlineData("HttpFailure")]
    public async Task UnavailableRespondersAreRetryableAndNeverCached(string behavior)
    {
        using var fixture = new AppleCertificateFixture { IntermediateStatus = Enum.Parse<OcspResult>(behavior) };
        using var verifier = fixture.Verifier();
        var signed = fixture.Sign(fixture.Transaction());
        var error = await Assert.ThrowsAsync<BillingException>(() => verifier.Transaction(signed));
        Assert.Equal("APPLE_VERIFICATION_UNAVAILABLE", error.Code);
        Assert.Equal(503, error.Status);
        fixture.IntermediateStatus = OcspResult.Good;
        await verifier.Transaction(signed);
        Assert.Equal(new[] { "intermediate", "intermediate", "leaf" }, fixture.CheckedSerials);
    }

    [Fact]
    public async Task IntermediateRevocationRejectsJwsBeforeCheckingLeaf()
    {
        using var fixture = new AppleCertificateFixture { IntermediateStatus = OcspResult.Revoked };
        using var verifier = fixture.Verifier();
        await Assert.ThrowsAsync<BillingException>(() => verifier.Transaction(fixture.Sign(fixture.Transaction())));
        Assert.Equal("intermediate", Assert.Single(fixture.CheckedSerials));
    }

    [Fact]
    public async Task CacheNeverExceedsResponderValidity()
    {
        using var fixture = new AppleCertificateFixture { TimeToNextUpdate = TimeSpan.FromMinutes(2) };
        using var verifier = fixture.Verifier();
        var signed = fixture.Sign(fixture.Transaction());
        await verifier.Transaction(signed);
        fixture.Clock.Advance(TimeSpan.FromMinutes(1));
        await verifier.Transaction(signed);
        Assert.Equal(2, fixture.CheckedSerials.Count);
        fixture.Clock.Advance(TimeSpan.FromMinutes(2));
        fixture.LeafStatus = OcspResult.Revoked;
        await Assert.ThrowsAsync<BillingException>(() => verifier.Transaction(signed));
        Assert.Equal(4, fixture.CheckedSerials.Count);
    }

    [Fact]
    public async Task RejectsUntrustedRootsMissingAppleOidsAndBadSignaturesBeforeOnlineRequests()
    {
        using var fixture = new AppleCertificateFixture();
        using var other = new AppleCertificateFixture(hasStoreKitExtension: false);
        using var wrongRoot = fixture.Verifier(trustAnchor: other.Root);
        using var badOids = other.Verifier();
        using var verifier = fixture.Verifier();
        var transaction = fixture.Transaction();
        await Assert.ThrowsAsync<BillingException>(() => wrongRoot.Transaction(fixture.Sign(transaction)));
        await Assert.ThrowsAsync<BillingException>(() => badOids.Transaction(other.Sign(other.Transaction())));
        await Assert.ThrowsAsync<BillingException>(() => verifier.Transaction(fixture.Sign(transaction, "HS256")));
        var parts = fixture.Sign(transaction).Split('.');
        transaction["productId"] = "tampered";
        parts[1] = AppleSignedDataVerifier.Encode(JsonSerializer.SerializeToUtf8Bytes(transaction));
        await Assert.ThrowsAsync<BillingException>(() => verifier.Transaction(string.Join('.', parts)));
        Assert.Empty(fixture.CheckedSerials);
        Assert.Empty(other.CheckedSerials);
    }

    [Fact]
    public async Task RejectsWrongBundleEnvironmentAndProductionAppIdentifiers()
    {
        using var fixture = new AppleCertificateFixture();
        using var verifier = fixture.Verifier();
        var transaction = fixture.Transaction();
        transaction["bundleId"] = "com.example.other";
        await Assert.ThrowsAsync<BillingException>(() => verifier.Transaction(fixture.Sign(transaction)));
        transaction["bundleId"] = fixture.Application.BundleId;
        transaction["environment"] = "Production";
        await Assert.ThrowsAsync<BillingException>(() => verifier.Transaction(fixture.Sign(transaction)));

        using var production = fixture.Verifier(new AppleApplication("Production", fixture.Application.BundleId, 120));
        string Notification(int appleId) => fixture.Sign(new
        {
            notificationType = "TEST", data = new { bundleId = fixture.Application.BundleId, environment = "Production", appAppleId = appleId },
        });
        await Assert.ThrowsAsync<BillingException>(() => production.Notification(Notification(121)));
        Assert.Equal("TEST", (await production.Notification(Notification(120))).Text("notificationType"));
    }

    [Fact]
    public async Task OnlineVerificationUsesHttpAndParsesDerOverLoopback()
    {
        // Use the system HTTP transport on Linux as well as macOS, with a controlled OCSP responder.
        using var reservation = new TcpListener(IPAddress.Loopback, 0);
        reservation.Start();
        var endpoint = new Uri($"http://127.0.0.1:{((IPEndPoint)reservation.LocalEndpoint).Port}/");
        reservation.Stop();
        using var server = new HttpListener();
        server.Prefixes.Add(endpoint.AbsoluteUri);
        server.Start();
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        using var fixture = new AppleCertificateFixture(endpoint);
        using var verifier = new AppleSignedDataVerifier(fixture.Application, [fixture.Root]);
        var verification = verifier.Transaction(fixture.Sign(fixture.Transaction()), deadline.Token);
        for (var index = 0; index < 2; index++)
        {
            var context = await server.GetContextAsync().WaitAsync(deadline.Token);
            using var request = new MemoryStream();
            await context.Request.InputStream.CopyToAsync(request, deadline.Token);
            Assert.Equal("POST", context.Request.HttpMethod);
            Assert.Equal("application/ocsp-request", context.Request.ContentType);
            var (code, response) = fixture.Respond(request.ToArray());
            context.Response.StatusCode = (int)code;
            context.Response.ContentType = "application/ocsp-response";
            context.Response.ContentLength64 = response.Length;
            await context.Response.OutputStream.WriteAsync(response, deadline.Token);
            context.Response.Close();
        }
        Assert.Equal("monthly", (await verification).Text("productId"));
    }
}
