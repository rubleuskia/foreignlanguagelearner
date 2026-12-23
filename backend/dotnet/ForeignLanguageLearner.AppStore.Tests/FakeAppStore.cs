using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using Xunit;

namespace ForeignLanguageLearner.AppStore.Tests;

/// <summary>
/// The App Store as the backend sees it: sells subscriptions, answers the App Store Server API and sends signed notifications. The real
/// <see cref="AppleGateway"/> works against it, only the network and the certificate authority are replaced.
/// </summary>
internal sealed class FakeAppStore : IDisposable
{
    public const string Monthly = "premium.monthly";
    public const string Yearly = "premium.yearly";

    private readonly Dictionary<string, Sale> sales = [];
    private readonly string privateKey;

    public AppleCertificateFixture Apple { get; } = new();
    public AppleGateway Gateway { get; }
    /// <summary>Makes the Server API fail, as during an App Store outage.</summary>
    public bool Down { get; set; }
    public int StatusRequests { get; private set; }

    public FakeAppStore()
    {
        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        privateKey = key.ExportPkcs8PrivateKeyPem();
        Gateway = new AppleGateway(Apple.Application, [Monthly, Yearly], new AppleServerCredentials(privateKey, "KEY", "issuer"), [Apple.Root],
            Apple.Http(Answer), Apple.Clock);
    }

    /// <summary>Buys a subscription and returns the transaction StoreKit gives the app.</summary>
    public string Buy(string id, Guid account, string product = Monthly, TimeSpan? period = null)
    {
        var transaction = Apple.Transaction();
        transaction["originalTransactionId"] = id;
        transaction["appAccountToken"] = account.ToString();
        transaction["productId"] = product;
        sales[id] = new Sale(transaction);
        Renew(id, period ?? TimeSpan.FromDays(30));
        return Signed(id);
    }

    public string Signed(string id) => Apple.Sign(sales[id].Transaction);
    public Dictionary<string, object> Transaction(string id) => sales[id].Transaction;

    public void Renew(string id, TimeSpan period) => Set(id, 1, "expiresDate", Apple.Clock.GetUtcNow().Add(period));
    public void Expire(string id) => sales[id].Status = 2;
    public void RetryBilling(string id) => sales[id].Status = 3;
    public void Refund(string id) => Set(id, 5, "revocationDate", Apple.Clock.GetUtcNow());

    public void Grace(string id, TimeSpan period)
    {
        var sale = sales[id];
        sale.Status = 4;
        sale.Renewal = new Dictionary<string, object>
        {
            ["originalTransactionId"] = id, ["productId"] = sale.Transaction["productId"], ["environment"] = "Sandbox",
            ["gracePeriodExpiresDate"] = Apple.Clock.GetUtcNow().Add(period).ToUnixTimeMilliseconds(),
        };
    }

    public Dictionary<string, object> Renewal(string id) => sales[id].Renewal!;

    /// <summary>The signed payload Apple posts when a subscription changes.</summary>
    public string Notification(string type, string? id) => Apple.Sign(new
    {
        notificationUUID = Guid.NewGuid().ToString(), notificationType = type,
        data = new { bundleId = Apple.Application.BundleId, environment = "Sandbox", signedTransactionInfo = id is null ? null : Signed(id) },
    });

    private void Set(string id, int status, string field, DateTimeOffset value)
    {
        sales[id].Status = status;
        sales[id].Transaction[field] = value.ToUnixTimeMilliseconds();
    }

    private HttpResponseMessage Answer(HttpRequestMessage request)
    {
        StatusRequests++;
        Assert.Equal("api.storekit-sandbox.apple.com", request.RequestUri!.Host);
        Assert.StartsWith("/inApps/v1/subscriptions/", request.RequestUri.AbsolutePath);
        VerifyToken(request.Headers.Authorization!.Parameter!);
        if (Down) return new HttpResponseMessage(HttpStatusCode.ServiceUnavailable);
        if (!sales.TryGetValue(request.RequestUri.Segments[^1], out var sale)) return new HttpResponseMessage(HttpStatusCode.NotFound);
        var last = new
        {
            originalTransactionId = sale.Transaction["originalTransactionId"], status = sale.Status,
            signedTransactionInfo = Apple.Sign(sale.Transaction), signedRenewalInfo = sale.Renewal is null ? null : Apple.Sign(sale.Renewal),
        };
        return new HttpResponseMessage(HttpStatusCode.OK)
        {
            Content = JsonContent.Create(new
            {
                bundleId = Apple.Application.BundleId, environment = "Sandbox", data = new[] { new { lastTransactions = new[] { last } } },
            }),
        };
    }

    private void VerifyToken(string token)
    {
        var parts = token.Split('.');
        using var key = ECDsa.Create();
        key.ImportFromPem(privateKey);
        Assert.True(key.VerifyData(System.Text.Encoding.ASCII.GetBytes($"{parts[0]}.{parts[1]}"), AppleSignedDataVerifier.Decode(parts[2]),
            HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation));
    }

    public void Dispose()
    {
        Gateway.Dispose();
        Apple.Dispose();
    }

    private sealed class Sale(Dictionary<string, object> transaction)
    {
        public Dictionary<string, object> Transaction { get; } = transaction;
        public Dictionary<string, object>? Renewal { get; set; }
        public int Status { get; set; }
    }
}
