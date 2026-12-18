using System.Text.Json;

namespace ForeignLanguageLearner.Billing;

public sealed record PurchaseBinding(string ChainId, string AppAccountToken);
public sealed record AppleBillingEvent(string EventId, string? ChainId);
public sealed record Subscription(string ChainId, string TransactionId, string ProductId, string AppAccountToken,
    string Status, long AccessExpiresAt, long VerifiedAt);

public sealed class AppleGateway : IAppleBillingGateway, IDisposable
{
    private readonly AppleApplication app;
    private readonly AppleSignedDataVerifier verifier;
    private readonly HashSet<string> products;
    private readonly HttpClient? http;
    private readonly Func<string, CancellationToken, Task<JsonElement>>? status;

    public AppleGateway(AppleApplication app, AppleSignedDataVerifier verifier, IEnumerable<string> products,
        AppleServerCredentials? credentials = null)
        : this(app, verifier, products, credentials is null ? null : CloudHttp.CreateClient(), credentials, TimeProvider.System) { }

    private AppleGateway(AppleApplication app, AppleSignedDataVerifier verifier, IEnumerable<string> products,
        HttpClient? http, AppleServerCredentials? credentials, TimeProvider clock)
        : this(app, verifier, products, credentials is null ? null : new AppleServerApi(app, credentials, http!, clock).Status)
    {
        this.http = http;
    }

    internal AppleGateway(AppleApplication app, AppleSignedDataVerifier verifier, IEnumerable<string> products,
        Func<string, CancellationToken, Task<JsonElement>>? status)
    {
        this.app = app;
        this.verifier = verifier;
        this.products = new HashSet<string>(products, StringComparer.Ordinal);
        this.status = status;
    }

    public async Task<PurchaseBinding> Purchase(string signed, CancellationToken cancellation = default)
    {
        var tx = await Transaction(signed, cancellation);
        return new PurchaseBinding(tx.ChainId, tx.AppAccountToken);
    }

    public async Task<AppleBillingEvent> Notification(string signed, CancellationToken cancellation = default)
    {
        var notification = await verifier.Notification(signed, cancellation);
        if (!Guid.TryParse(notification.Text("notificationUUID"), out var id))
            throw new BillingException("INVALID_NOTIFICATION");
        if (notification.Text("notificationType") == "TEST") return new AppleBillingEvent(id.ToString(), null);
        var transaction = notification.Child("data").Text("signedTransactionInfo");
        if (string.IsNullOrEmpty(transaction)) throw new BillingException("UNSUPPORTED_NOTIFICATION");
        var tx = await Transaction(transaction, cancellation);
        return new AppleBillingEvent(id.ToString(), tx.ChainId);
    }

    public async Task<Subscription> Reconcile(string chainId, long now, CancellationToken cancellation = default)
    {
        var fetch = status ?? throw new InvalidOperationException("App Store status credentials are required for reconciliation");
        var live = await fetch(chainId, cancellation);
        if (live.Text("environment") != app.Environment || live.Text("bundleId") != app.BundleId)
            throw new BillingException("WRONG_APPLE_APPLICATION");
        var matches = live.Array("data").SelectMany(group => group.Array("lastTransactions"))
            .Where(item => item.Text("originalTransactionId") == chainId).Take(2).ToArray();
        if (matches.Length != 1) throw StatusUnavailable();
        var match = matches[0];
        var tx = await Transaction(match.Text("signedTransactionInfo") ?? "", cancellation);
        if (tx.ChainId != chainId) throw new BillingException("INVALID_TRANSACTION");
        var state = match.Integer("status") switch
        {
            1 => "subscribed", 2 => "expired", 3 => "billing_retry", 4 => "grace_period", 5 => "revoked",
            _ => throw StatusUnavailable(),
        };
        var expires = tx.ExpiresAt;
        if (state == "grace_period")
        {
            var signed = match.Text("signedRenewalInfo");
            if (string.IsNullOrEmpty(signed)) throw StatusUnavailable();
            var renewal = await verifier.Renewal(signed, cancellation);
            if (renewal.Text("originalTransactionId") != chainId || renewal.Text("productId") != tx.ProductId ||
                renewal.Integer("gracePeriodExpiresDate") is not > 0)
                throw StatusUnavailable();
            expires = renewal.Integer("gracePeriodExpiresDate")!.Value / 1000;
        }
        if (tx.RevokedAt is { } revoked)
        {
            state = "revoked";
            expires = Math.Min(expires, revoked);
        }
        return new Subscription(chainId, tx.TransactionId, tx.ProductId, tx.AppAccountToken, state, expires, now);
    }

    private async Task<TransactionData> Transaction(string signed, CancellationToken cancellation)
    {
        var payload = await verifier.Transaction(signed, cancellation);
        var product = payload.Text("productId");
        if (product is null || !products.Contains(product) || payload.Text("type") != "Auto-Renewable Subscription")
            throw new BillingException("UNSUPPORTED_PRODUCT");
        if (payload.Text("inAppOwnershipType") != "PURCHASED") throw new BillingException("UNSUPPORTED_OWNERSHIP", 409);
        var chain = payload.Text("originalTransactionId");
        var id = payload.Text("transactionId");
        var expires = payload.Integer("expiresDate");
        var revoked = payload.Child("revocationDate");
        var revokedAt = payload.Integer("revocationDate");
        if (string.IsNullOrEmpty(chain) || string.IsNullOrEmpty(id) || expires is not > 0 ||
            (revoked.ValueKind is not (JsonValueKind.Undefined or JsonValueKind.Null) && revokedAt is not > 0))
            throw new BillingException("INVALID_TRANSACTION");
        return new TransactionData(chain, id, product, CanonicalToken(payload.Text("appAccountToken")),
            expires.Value / 1000, revokedAt / 1000);
    }

    internal static string CanonicalToken(string? token) => Guid.TryParse(token, out var value)
        ? value.ToString() : throw new BillingException("ACCOUNT_BINDING_REQUIRED", 409);

    private static BillingException StatusUnavailable() => new("APPLE_STATUS_UNAVAILABLE", 503);
    private sealed record TransactionData(string ChainId, string TransactionId, string ProductId, string AppAccountToken,
        long ExpiresAt, long? RevokedAt);

    public void Dispose() => http?.Dispose();
}
