using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.AppStore;

/// <summary>State of an auto-renewable subscription, as the App Store Server API reports it.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<SubscriptionStatus>))]
public enum SubscriptionStatus
{
    [JsonStringEnumMemberName("subscribed")] Subscribed,
    [JsonStringEnumMemberName("expired")] Expired,
    [JsonStringEnumMemberName("billing_retry")] BillingRetry,
    [JsonStringEnumMemberName("grace_period")] GracePeriod,
    [JsonStringEnumMemberName("revoked")] Revoked,
}

/// <summary>One subscription of one Apple ID: renewals keep the original transaction id. Ids are unique only within an environment.</summary>
public sealed record PurchaseChain(string Environment, string Id);

/// <summary>A verified purchase and the <c>appAccountToken</c> the app attached to it.</summary>
public sealed record PurchaseBinding(PurchaseChain Chain, string AppAccountToken);

/// <summary>The current state of a subscription. <paramref name="AccessExpiresAt"/> (Unix seconds) already reflects a grace period,
/// a refund and an ended subscription.</summary>
public sealed record Subscription(PurchaseChain Chain, string ProductId, string AppAccountToken, SubscriptionStatus Status, long AccessExpiresAt);

/// <summary>Everything the backend asks of the App Store. Tests replace Apple here or one level lower, at the HTTP client.</summary>
public interface IAppStore
{
    /// <summary>Verifies a transaction signed by StoreKit on the device.</summary>
    Task<PurchaseBinding> Purchase(string signed, CancellationToken cancellation = default);

    /// <summary>Verifies an App Store Server Notification V2 and returns the subscription it is about, or <c>null</c> when it concerns
    /// none that is sold here.</summary>
    Task<PurchaseChain?> Notification(string signed, CancellationToken cancellation = default);

    /// <summary>Asks the App Store for the current state of a subscription.</summary>
    Task<Subscription> Status(PurchaseChain chain, CancellationToken cancellation = default);
}

public sealed class AppleGateway : IAppStore, IDisposable
{
    private readonly AppleApplication app;
    private readonly AppleSignedDataVerifier verifier;
    private readonly HashSet<string> products;
    private readonly AppleServerApi api;
    private readonly HttpClient http;
    private readonly TimeProvider clock;

    /// <param name="roots">Trust anchors of App Store signatures, normally <see cref="AppleTrustRoots.Load"/>.</param>
    /// <param name="http">Reaches Apple's OCSP responder and the App Store Server API; owned by the gateway.</param>
    public AppleGateway(AppleApplication app, IEnumerable<string> products, AppleServerCredentials credentials, IReadOnlyList<byte[]> roots,
        HttpClient http, TimeProvider clock)
    {
        this.app = app;
        this.products = new HashSet<string>(products, StringComparer.Ordinal);
        this.http = http;
        this.clock = clock;
        verifier = new AppleSignedDataVerifier(app, roots, http, clock);
        api = new AppleServerApi(app, credentials, http, clock);
    }

    public async Task<PurchaseBinding> Purchase(string signed, CancellationToken cancellation = default)
    {
        var transaction = await Transaction(signed, cancellation);
        return new PurchaseBinding(transaction.Chain, transaction.AppAccountToken);
    }

    public async Task<PurchaseChain?> Notification(string signed, CancellationToken cancellation = default)
    {
        var notification = await verifier.Notification(signed, cancellation);
        if (notification.Data?.SignedTransactionInfo is not { Length: > 0 } transaction) return null;
        try { return (await Transaction(transaction, cancellation)).Chain; }
        catch (AppStoreException error) when (error.Code is "UNSUPPORTED_PRODUCT" or "UNSUPPORTED_OWNERSHIP" or "ACCOUNT_BINDING_REQUIRED")
        {
            // Apple repeats a refused notification for days, and repeating cannot make this one ours.
            return null;
        }
    }

    public async Task<Subscription> Status(PurchaseChain chain, CancellationToken cancellation = default)
    {
        var live = await api.Status(chain, cancellation);
        if (live.Environment != chain.Environment || live.BundleId != app.BundleId) throw new AppStoreException("WRONG_APPLE_APPLICATION");
        var matches = (live.Data ?? []).SelectMany(group => group?.LastTransactions ?? [])
            .Where(item => item is not null && item.OriginalTransactionId == chain.Id).Take(2).ToArray();
        if (matches is not [{ } match]) throw StatusUnavailable();
        var transaction = await Transaction(match.SignedTransactionInfo ?? "", cancellation);
        if (transaction.Chain != chain) throw new AppStoreException("INVALID_TRANSACTION");
        var status = match.Status switch
        {
            1 => SubscriptionStatus.Subscribed, 2 => SubscriptionStatus.Expired, 3 => SubscriptionStatus.BillingRetry,
            4 => SubscriptionStatus.GracePeriod, 5 => SubscriptionStatus.Revoked,
            _ => throw StatusUnavailable(),
        };
        if (transaction.RevokedAt is not null) status = SubscriptionStatus.Revoked;
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var expires = status switch
        {
            SubscriptionStatus.Subscribed => transaction.ExpiresAt,
            SubscriptionStatus.GracePeriod => await GraceEnd(match.SignedRenewalInfo, transaction, cancellation),
            SubscriptionStatus.Revoked => Math.Min(transaction.ExpiresAt, transaction.RevokedAt ?? now),
            _ => Math.Min(transaction.ExpiresAt, now),
        };
        return new Subscription(chain, transaction.ProductId, transaction.AppAccountToken, status, expires);
    }

    private async Task<long> GraceEnd(string? signed, TransactionData transaction, CancellationToken cancellation)
    {
        if (string.IsNullOrEmpty(signed)) throw StatusUnavailable();
        var renewal = await verifier.Renewal(signed, transaction.Chain.Environment, cancellation);
        return renewal.OriginalTransactionId == transaction.Chain.Id && renewal.ProductId == transaction.ProductId &&
            renewal.GracePeriodExpiresDate is > 0 and var end ? end / 1000 : throw StatusUnavailable();
    }

    private async Task<TransactionData> Transaction(string signed, CancellationToken cancellation)
    {
        var payload = await verifier.Transaction(signed, cancellation);
        var product = payload.ProductId;
        if (product is null || !products.Contains(product) || payload.Type != "Auto-Renewable Subscription")
            throw new AppStoreException("UNSUPPORTED_PRODUCT");
        if (payload.InAppOwnershipType != "PURCHASED") throw new AppStoreException("UNSUPPORTED_OWNERSHIP", 409);
        var revoked = payload.RevocationDate;
        if (payload.OriginalTransactionId is not { Length: > 0 } chain || payload.ExpiresDate is not (> 0 and var expires) ||
            (revoked.Kind is not (JsonValueKind.Undefined or JsonValueKind.Null) && revoked.Integer is not > 0))
            throw new AppStoreException("INVALID_TRANSACTION");
        if (!Guid.TryParse(payload.AppAccountToken, out var token)) throw new AppStoreException("ACCOUNT_BINDING_REQUIRED", 409);
        return new TransactionData(new PurchaseChain(payload.Environment!, chain), product, token.ToString("D"), expires / 1000, revoked.Integer / 1000);
    }

    private static AppStoreException StatusUnavailable() => new("APPLE_STATUS_UNAVAILABLE", 503);

    private sealed record TransactionData(PurchaseChain Chain, string ProductId, string AppAccountToken, long ExpiresAt, long? RevokedAt);

    public void Dispose()
    {
        verifier.Dispose();
        http.Dispose();
    }
}
