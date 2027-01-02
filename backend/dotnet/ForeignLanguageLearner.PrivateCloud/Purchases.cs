using ForeignLanguageLearner.AppStore;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// App Store purchases of Premium. The device and Apple's notifications only say which subscription changed; what it gives is always
/// read from the App Store at that moment, so repeated, late and reordered messages are harmless.
/// </summary>
internal sealed class Purchases(IAppStore store, PremiumEntitlements premium, TimeProvider clock)
{
    /// <summary>Activates a purchase, renewal or restored purchase the signed-in person's device reports; whether a new subscription
    /// started with it.</summary>
    public async Task<bool> Sync(string person, string signedTransaction, CancellationToken cancellation)
    {
        var purchase = await store.Purchase(signedTransaction, cancellation);
        PurchaseAccount.RequireOwner(person, purchase.AppAccountToken);
        var (subscription, verifiedAt) = await Status(purchase.Chain, cancellation);
        // The latest transaction decides: the same Apple ID may have renewed for another account since.
        PurchaseAccount.RequireOwner(person, subscription.AppAccountToken);
        var first = await premium.Assign(EntitlementSource.Apple, Id(purchase.Chain), person, cancellation);
        await Apply(person, subscription, verifiedAt, cancellation);
        return first && subscription.AccessExpiresAt > clock.GetUtcNow().ToUnixTimeSeconds();
    }

    /// <summary>Handles a renewal, cancellation, refund or billing problem reported by Apple. A subscription the app has not reported yet is
    /// skipped: only the signed-in app tells whose it is, and its own report reads the same current state.</summary>
    public async Task Notify(string signedNotification, CancellationToken cancellation)
    {
        if (await store.Notification(signedNotification, cancellation) is not { } chain) return;
        var id = Id(chain);
        if (await premium.Owner(id, cancellation) is not { } person) return;
        var (subscription, verifiedAt) = await Status(chain, cancellation);
        if (PurchaseAccount.Owns(person, subscription.AppAccountToken)) await Apply(person, subscription, verifiedAt, cancellation);
        else await premium.Remove(person, EntitlementSource.Apple, id, cancellation);
    }

    private async Task<(Subscription, long)> Status(PurchaseChain chain, CancellationToken cancellation)
    {
        var asked = clock.GetUtcNow().ToUnixTimeMilliseconds();
        return (await store.Status(chain, cancellation), asked);
    }

    private Task Apply(string person, Subscription subscription, long verifiedAt, CancellationToken cancellation) => premium.Apply(person, new PremiumPeriod
    {
        Source = EntitlementSource.Apple, Id = Id(subscription.Chain), ProductId = subscription.ProductId,
        ExpiresAt = subscription.AccessExpiresAt, VerifiedAtMs = verifiedAt,
    }, cancellation);

    private static string Id(PurchaseChain chain) => $"{chain.Environment}:{chain.Id}";
}
