using System.Globalization;
using System.Text.Json;

namespace ForeignLanguageLearner.GooglePlay;

/// <summary>The current state of a subscription. <paramref name="AccessExpiresAt"/> (Unix seconds) already reflects a grace period, a
/// pause, a hold, a revocation and an unpaid purchase.</summary>
/// <param name="PurchaseToken">One purchase: renewals keep it, a change of plan or buying again after the end makes a new one.</param>
/// <param name="AccountId">The <c>obfuscatedAccountId</c> the app attached to the purchase.</param>
/// <param name="ReplacedToken">The purchase this one replaces; it gives nothing any more.</param>
public sealed record GoogleSubscription(string PurchaseToken, string ProductId, string AccountId, SubscriptionState State, long AccessExpiresAt,
    string? ReplacedToken = null)
{
    /// <summary>Google refunds a paid purchase that is not acknowledged within three days.</summary>
    public bool NeedsAcknowledgement { get; init; }
    /// <summary>Bought again in Google Play, outside the app: acknowledging must also bind it to the account.</summary>
    public bool BoughtOutsideApp { get; init; }
}

/// <summary>Everything the backend asks of Google Play. Tests replace Google one level lower, at the HTTP client.</summary>
public interface IGooglePlay
{
    /// <summary>Asks Google Play for the current state of a purchase.</summary>
    Task<GoogleSubscription> Status(string purchaseToken, CancellationToken cancellation = default);

    /// <summary>Tells Google Play that the purchase was delivered.</summary>
    Task Acknowledge(GoogleSubscription subscription, CancellationToken cancellation = default);

    /// <summary>Verifies the sender of a real-time developer notification and returns the purchase it is about, or <c>null</c> when it
    /// concerns no subscription of this app.</summary>
    /// <param name="authorization">The <c>Authorization</c> header Pub/Sub sent.</param>
    Task<string?> Notification(string? authorization, JsonElement body, CancellationToken cancellation = default);
}

public sealed class GooglePlayGateway(GooglePlayApplication app, GoogleServiceAccount account, HttpClient http, TimeProvider clock) : IGooglePlay, IDisposable
{
    private readonly GoogleServerApi api = new(app, account, http, clock);
    private readonly GooglePushVerifier push = new(app, http, clock);

    public async Task<GoogleSubscription> Status(string purchaseToken, CancellationToken cancellation = default)
    {
        var purchase = await api.Subscription(purchaseToken, cancellation);
        var sold = (purchase.LineItems ?? []).Where(item => item?.ProductId is { } id && app.Products.Contains(id)).ToArray();
        if (sold is not [{ ProductId: { } product } line]) throw new GooglePlayException("UNSUPPORTED_PRODUCT");
        var attached = purchase.Account?.ObfuscatedAccountId;
        var outside = string.IsNullOrEmpty(attached);
        if ((outside ? purchase.OutOfApp?.ExpiredAccount?.ObfuscatedAccountId : attached) is not { Length: > 0 } accountId)
            throw new GooglePlayException("ACCOUNT_BINDING_REQUIRED", 409);
        var state = State(purchase.State);
        return new GoogleSubscription(purchaseToken, product, accountId, state, AccessEnd(state, line.ExpiryTime), Replaced(state, purchase.LinkedPurchaseToken))
        {
            NeedsAcknowledgement = purchase.AcknowledgementState == "ACKNOWLEDGEMENT_STATE_PENDING", BoughtOutsideApp = outside,
        };
    }

    public Task Acknowledge(GoogleSubscription subscription, CancellationToken cancellation = default) =>
        api.Acknowledge(subscription.ProductId, subscription.PurchaseToken, subscription.BoughtOutsideApp ? subscription.AccountId : null, cancellation);

    public async Task<string?> Notification(string? authorization, JsonElement body, CancellationToken cancellation = default)
    {
        await push.Verify(authorization, cancellation);
        try
        {
            if (body.ValueKind != JsonValueKind.Object || body.Deserialize<GooglePush>(CloudJsonOptions.Wire)?.Message?.Data is not { Length: > 0 } data) return null;
            var notification = CloudJson.ReadObject<GoogleNotification>(Convert.FromBase64String(data));
            if (notification?.PackageName != app.PackageName) return null;
            return (notification.Subscription ?? notification.Voided)?.PurchaseToken is { Length: > 0 } token ? token : null;
        }
        catch (Exception error) when (error is JsonException or FormatException)
        {
            // Pub/Sub repeats a refused message for days, and repeating cannot make this one readable.
            return null;
        }
    }

    private long AccessEnd(SubscriptionState state, string? expiry)
    {
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        if (state is SubscriptionState.Pending or SubscriptionState.PendingPurchaseCanceled) return now;
        if (!DateTimeOffset.TryParse(expiry, CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out var end)) throw GooglePlayException.Unavailable();
        return state is SubscriptionState.Active or SubscriptionState.GracePeriod or SubscriptionState.Canceled
            ? end.ToUnixTimeSeconds() : Math.Min(end.ToUnixTimeSeconds(), now);
    }

    /// <summary>An unpaid replacement leaves the earlier purchase in force.</summary>
    private static string? Replaced(SubscriptionState state, string? token) =>
        state is SubscriptionState.Pending or SubscriptionState.PendingPurchaseCanceled || string.IsNullOrEmpty(token) ? null : token;

    /// <summary>A state Google added later must not be guessed.</summary>
    private static SubscriptionState State(string? value)
    {
        try
        {
            return JsonSerializer.Deserialize<SubscriptionState>(JsonSerializer.SerializeToUtf8Bytes(value)) is not SubscriptionState.Unspecified and var state
                ? state : throw GooglePlayException.Unavailable();
        }
        catch (JsonException) { throw GooglePlayException.Unavailable(); }
    }

    public void Dispose() => http.Dispose();
}
