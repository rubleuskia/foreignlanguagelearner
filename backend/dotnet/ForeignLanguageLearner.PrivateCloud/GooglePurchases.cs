using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.GooglePlay;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// Google Play purchases of Premium. As with the App Store, the device and Google's notifications only name a purchase; what it gives is
/// always read from Google at that moment.
/// </summary>
internal sealed class GooglePurchases(IGooglePlay store, PremiumEntitlements premium, TimeProvider clock)
{
    /// <summary>Activates a purchase or renewal the signed-in person's device reports; whether a new subscription started with it. Changing
    /// the plan replaces the purchase with another one and starts nothing.</summary>
    public async Task<bool> Sync(string person, string purchaseToken, CancellationToken cancellation)
    {
        var (subscription, verifiedAt) = await Status(purchaseToken, cancellation);
        PurchaseAccount.RequireOwner(person, subscription.AccountId);
        var first = await premium.Assign(EntitlementSource.Google, Id(purchaseToken), person, cancellation);
        await Apply(person, subscription, verifiedAt, cancellation);
        return first && subscription.ReplacedToken is null && subscription.AccessExpiresAt > clock.GetUtcNow().ToUnixTimeSeconds();
    }

    /// <summary>Handles a change reported by Google. A purchase the app has not reported yet is skipped: only the signed-in app tells whose
    /// it is, and its own report reads the same current state.</summary>
    public async Task Notify(string? authorization, JsonElement body, CancellationToken cancellation)
    {
        if (await store.Notification(authorization, body, cancellation) is not { } purchaseToken) return;
        var id = Id(purchaseToken);
        if (await premium.Owner(id, cancellation) is not { } person) return;
        try
        {
            var (subscription, verifiedAt) = await Status(purchaseToken, cancellation);
            if (PurchaseAccount.Owns(person, subscription.AccountId)) await Apply(person, subscription, verifiedAt, cancellation);
            else await premium.Remove(person, EntitlementSource.Google, id, cancellation);
        }
        catch (GooglePlayException error) when (error.Status < 500)
        {
            // Google forgot the purchase, 60 days after its end. Pub/Sub would repeat a refused message for days.
        }
    }

    private async Task<(GoogleSubscription, long)> Status(string purchaseToken, CancellationToken cancellation)
    {
        var asked = clock.GetUtcNow().ToUnixTimeMilliseconds();
        return (await store.Status(purchaseToken, cancellation), asked);
    }

    /// <summary>Records the period first and acknowledges after it: Google refunds a purchase nobody acknowledged, so a failure in between
    /// costs the buyer nothing and the next report repairs it.</summary>
    private async Task Apply(string person, GoogleSubscription subscription, long verifiedAt, CancellationToken cancellation)
    {
        await premium.Apply(person, new PremiumPeriod
        {
            Source = EntitlementSource.Google, Id = Id(subscription.PurchaseToken), ProductId = subscription.ProductId,
            ExpiresAt = subscription.AccessExpiresAt, VerifiedAtMs = verifiedAt,
        }, cancellation);
        if (subscription.ReplacedToken is { } replaced) await Retire(person, replaced, cancellation);
        if (subscription.NeedsAcknowledgement && subscription.AccessExpiresAt > clock.GetUtcNow().ToUnixTimeSeconds())
            await store.Acknowledge(subscription, cancellation);
    }

    /// <summary>Ends a purchase that another one replaced, for good: no later answer about it counts.</summary>
    private async Task Retire(string person, string purchaseToken, CancellationToken cancellation)
    {
        var id = Id(purchaseToken);
        await premium.Apply(await premium.Owner(id, cancellation) ?? person, new PremiumPeriod
        {
            Source = EntitlementSource.Google, Id = id, ExpiresAt = 0, VerifiedAtMs = long.MaxValue,
        }, cancellation);
    }

    /// <summary>A purchase token is long and lets its holder ask about the purchase, so only its hash is stored.</summary>
    private static string Id(string purchaseToken) => $"google:{Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(purchaseToken)))}";
}
