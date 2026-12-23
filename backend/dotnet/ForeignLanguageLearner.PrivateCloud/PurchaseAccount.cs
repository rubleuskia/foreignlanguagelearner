using System.Security.Cryptography;
using System.Text;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>The identifier that binds a store purchase to a person.</summary>
internal static class PurchaseAccount
{
    /// <summary>The UUID the app attaches to a purchase (<c>appAccountToken</c> in the App Store, <c>obfuscatedAccountId</c> in Google Play).
    /// Derived from the person, so it needs no record and survives recreating the account. It is not a secret: the store vouches for the
    /// purchase that carries it.</summary>
    public static Guid Token(string person)
    {
        var bytes = SHA256.HashData(Encoding.UTF8.GetBytes($"purchase-v1|{person}")).AsSpan(0, 16);
        bytes[6] = (byte)(bytes[6] & 0x0f | 0x80); // RFC 9562 version 8 (custom) and variant.
        bytes[8] = (byte)(bytes[8] & 0x3f | 0x80);
        return new Guid(bytes, bigEndian: true);
    }

    public static bool Owns(string person, string token) => token == Token(person).ToString("D");

    public static void RequireOwner(string person, string token)
    {
        if (!Owns(person, token)) throw new CloudException("PURCHASE_ACCOUNT_CONFLICT", 409);
    }
}
