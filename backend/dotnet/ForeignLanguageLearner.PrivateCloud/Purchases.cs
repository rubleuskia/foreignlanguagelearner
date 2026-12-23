using System.Security.Cryptography;
using System.Text;
using ForeignLanguageLearner.AppStore;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// App Store purchases of Premium. The device and Apple's notifications only say which subscription changed; what it gives is always
/// read from the App Store at that moment, so repeated, late and reordered messages are harmless.
/// </summary>
internal sealed class Purchases(IAppStore store, PremiumEntitlements premium, TimeProvider clock)
{
    /// <summary>The UUID the app attaches to a purchase (<c>appAccountToken</c>). Derived from the person, so it needs no record and
    /// survives recreating the account. It is not a secret: Apple signs the purchase that carries it.</summary>
    public static Guid AccountToken(string person)
    {
        var bytes = SHA256.HashData(Encoding.UTF8.GetBytes($"purchase-v1|{person}")).AsSpan(0, 16);
        bytes[6] = (byte)(bytes[6] & 0x0f | 0x80); // RFC 9562 version 8 (custom) and variant.
        bytes[8] = (byte)(bytes[8] & 0x3f | 0x80);
        return new Guid(bytes, bigEndian: true);
    }

    /// <summary>Activates a purchase, renewal or restored purchase the signed-in person's device reports.</summary>
    public async Task Sync(string person, string signedTransaction, CancellationToken cancellation)
    {
        var purchase = await store.Purchase(signedTransaction, cancellation);
        RequireOwner(person, purchase.AppAccountToken);
        var (subscription, verifiedAt) = await Status(purchase.Chain, cancellation);
        // The latest transaction decides: the same Apple ID may have renewed for another account since.
        RequireOwner(person, subscription.AppAccountToken);
        var id = Id(purchase.Chain);
        if (await premium.Owner(id, cancellation) is var previous && previous != person)
        {
            if (previous is not null) await premium.Remove(previous, EntitlementSource.Apple, id, cancellation);
            await premium.SetOwner(id, person, cancellation);
        }
        await Apply(person, subscription, verifiedAt, cancellation);
    }

    /// <summary>Handles a renewal, cancellation, refund or billing problem reported by Apple. A subscription the app has not reported yet is
    /// skipped: only the signed-in app tells whose it is, and its own report reads the same current state.</summary>
    public async Task Notify(string signedNotification, CancellationToken cancellation)
    {
        if (await store.Notification(signedNotification, cancellation) is not { } chain) return;
        var id = Id(chain);
        if (await premium.Owner(id, cancellation) is not { } person) return;
        var (subscription, verifiedAt) = await Status(chain, cancellation);
        if (Owns(person, subscription.AppAccountToken)) await Apply(person, subscription, verifiedAt, cancellation);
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
    private static bool Owns(string person, string token) => token == AccountToken(person).ToString("D");

    private static void RequireOwner(string person, string token)
    {
        if (!Owns(person, token)) throw new CloudException("PURCHASE_ACCOUNT_CONFLICT", 409);
    }
}
