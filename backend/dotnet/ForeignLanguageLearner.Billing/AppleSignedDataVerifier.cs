using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using Org.BouncyCastle.Ocsp;
using Org.BouncyCastle.Security;
using Org.BouncyCastle.X509;

namespace ForeignLanguageLearner.Billing;

/// <summary>Verifies App Store Server API and notification JWS using reviewed trust roots and online OCSP.</summary>
public sealed class AppleSignedDataVerifier : IDisposable
{
    private const int MaxSignedLength = 60_000;
    private const int MaxCacheEntries = 32;
    private const string StoreKitSigner = "1.2.840.113635.100.6.11.1";
    private const string AppleIntermediate = "1.2.840.113635.100.6.2.1";
    private const string P256 = "1.2.840.10045.3.1.7";
    private readonly AppleApplication app;
    private readonly X509Certificate2Collection trustedRoots = new();
    private readonly HttpClient http;
    private readonly TimeProvider clock;
    private readonly AppleOcsp ocsp;
    private readonly Dictionary<string, DateTimeOffset> revocationCache = new(StringComparer.Ordinal);

    public AppleSignedDataVerifier(AppleApplication app, IReadOnlyList<byte[]> reviewedRoots)
        : this(app, reviewedRoots, CloudHttp.CreateClient(), TimeProvider.System) { }

    internal AppleSignedDataVerifier(AppleApplication app, IReadOnlyList<byte[]> reviewedRoots, HttpClient http, TimeProvider clock)
    {
        if (reviewedRoots.Count == 0) throw new ArgumentException("No reviewed Apple trust anchors configured");
        this.app = app;
        this.http = http;
        this.clock = clock;
        ocsp = new AppleOcsp(http, clock);
        try
        {
            foreach (var root in reviewedRoots) trustedRoots.Add(X509CertificateLoader.LoadCertificate(root));
        }
        catch
        {
            Dispose();
            throw;
        }
    }

    public async Task<AppleTransaction> Transaction(string signed, CancellationToken cancellation = default)
    {
        var payload = await Verify<AppleTransaction>(signed, cancellation);
        app.ValidateTransaction(payload);
        return payload;
    }

    public async Task<AppleNotification> Notification(string signed, CancellationToken cancellation = default)
    {
        var payload = await Verify<AppleNotification>(signed, cancellation);
        app.ValidateNotification(payload);
        return payload;
    }

    public async Task<AppleRenewal> Renewal(string signed, CancellationToken cancellation = default)
    {
        var payload = await Verify<AppleRenewal>(signed, cancellation);
        if (payload.Environment != app.Environment) throw BillingException.InvalidSignature();
        return payload;
    }

    private async Task<T> Verify<T>(string signed, CancellationToken cancellation) where T : AppleSignedPayload
    {
        try
        {
            if (string.IsNullOrEmpty(signed) || signed.Length > MaxSignedLength) throw BillingException.InvalidSignature();
            var parts = signed.Split('.', 4);
            if (parts.Length != 3) throw BillingException.InvalidSignature();
            var header = ParseObject<AppleJwsHeader>(Decode(parts[0]));
            if (header.Algorithm != "ES256" || header.Critical.Present || header.UnencodedPayload.Present)
                throw BillingException.InvalidSignature();
            if (header.CertificateChain is not [{ } leafValue, { } intermediateValue, not null])
                throw BillingException.InvalidSignature();
            // x5c cannot supply trust. Build the chain against the separately packaged roots.
            using var leaf = ParseCertificate(leafValue);
            using var intermediate = ParseCertificate(intermediateValue);
            var signature = Decode(parts[2]);
            using var key = leaf.GetECDsaPublicKey();
            if (signature.Length != 64 || key is null || key.ExportParameters(false).Curve.Oid.Value != P256 ||
                !key.VerifyData(Encoding.ASCII.GetBytes(parts[0] + "." + parts[1]), signature, HashAlgorithmName.SHA256,
                    DSASignatureFormat.IeeeP1363FixedFieldConcatenation))
                throw BillingException.InvalidSignature();

            var now = clock.GetUtcNow();
            using var chain = new X509Chain();
            var policy = chain.ChainPolicy;
            policy.TrustMode = X509ChainTrustMode.CustomRootTrust;
            policy.CustomTrustStore.AddRange(trustedRoots);
            policy.ExtraStore.Add(intermediate);
            policy.DisableCertificateDownloads = true;
            policy.VerificationTime = now.UtcDateTime;
            // Perform revocation explicitly using Apple's OCSP endpoint for each non-root certificate.
            policy.RevocationMode = X509RevocationMode.NoCheck;
            if (!HasExtension(leaf, StoreKitSigner) || !HasExtension(intermediate, AppleIntermediate) ||
                !chain.Build(leaf) || chain.ChainElements.Count != 3 ||
                !chain.ChainElements[1].Certificate.RawData.AsSpan().SequenceEqual(intermediate.RawData))
                throw BillingException.InvalidSignature();

            var payload = ParseObject<T>(Decode(parts[1]));
            ValidateJwtTimes(payload, now.ToUnixTimeSeconds());
            await CheckRevocation(leaf, intermediate, chain.ChainElements[2].Certificate, cancellation);
            return payload;
        }
        catch (Exception error) when (error is JsonException or CryptographicException or FormatException or ArgumentException or
            IOException or InvalidDataException or OcspException or GeneralSecurityException or InvalidOperationException)
        {
            throw BillingException.InvalidSignature();
        }
    }

    private async Task CheckRevocation(X509Certificate2 leaf, X509Certificate2 intermediate, X509Certificate2 root,
        CancellationToken cancellation)
    {
        var now = clock.GetUtcNow();
        var key = string.Join(':', new[] { leaf, intermediate, root }.Select(cert => cert.GetCertHashString(HashAlgorithmName.SHA256)));
        lock (revocationCache)
        {
            if (revocationCache.TryGetValue(key, out var validUntil) && validUntil > now) return;
        }
        var parser = new X509CertificateParser();
        var issuer = parser.ReadCertificate(intermediate.RawData);
        var rootCertificate = parser.ReadCertificate(root.RawData);
        var intermediateExpiry = await ocsp.Check(issuer, rootCertificate, cancellation);
        var leafExpiry = await ocsp.Check(parser.ReadCertificate(leaf.RawData), issuer, cancellation);
        var expires = new[] { now.AddMinutes(15), intermediateExpiry, leafExpiry }.Min();
        lock (revocationCache)
        {
            if (!revocationCache.ContainsKey(key) && revocationCache.Count >= MaxCacheEntries)
                revocationCache.Remove(revocationCache.MinBy(entry => entry.Value).Key);
            revocationCache[key] = expires;
        }
    }

    private static void ValidateJwtTimes(AppleSignedPayload payload, long now)
    {
        if (payload.ExpiresAt.Present && !(payload.ExpiresAt.Integer > now) ||
            payload.NotBefore.Present && !(payload.NotBefore.Integer <= now) ||
            payload.IssuedAt.Present && !(payload.IssuedAt.Integer <= now))
            throw BillingException.InvalidSignature();
    }

    private static X509Certificate2 ParseCertificate(string encoded)
    {
        if (encoded.Length > 8192 || encoded.Any(c => char.IsWhiteSpace(c))) throw BillingException.InvalidSignature();
        return X509CertificateLoader.LoadCertificate(Convert.FromBase64String(encoded));
    }

    private static bool HasExtension(X509Certificate2 certificate, string oid) => certificate.Extensions[oid] is not null;

    internal static byte[] Decode(string value)
    {
        if (value.Length == 0 || value.Length % 4 == 1 ||
            value.Any(c => !(char.IsAsciiLetterOrDigit(c) || c is '-' or '_')))
            throw BillingException.InvalidSignature();
        var standard = value.Replace('-', '+').Replace('_', '/');
        return Convert.FromBase64String(standard.PadRight((standard.Length + 3) / 4 * 4, '='));
    }

    internal static string Encode(byte[] value) => Convert.ToBase64String(value).TrimEnd('=').Replace('+', '-').Replace('/', '_');

    /// <summary>Reads a signed JSON object. Duplicate member names anywhere in it are rejected first: a deserializer keeps the last
    /// duplicate, so a payload could otherwise mean different things to different readers.</summary>
    private static T ParseObject<T>(byte[] bytes) where T : class
    {
        using (var json = JsonDocument.Parse(bytes))
            if (json.RootElement.ValueKind != JsonValueKind.Object || !HasUniqueProperties(json.RootElement)) throw BillingException.InvalidSignature();
        return JsonSerializer.Deserialize<T>(bytes, CloudJsonOptions.Wire) ?? throw BillingException.InvalidSignature();
    }

    private static bool HasUniqueProperties(JsonElement element)
    {
        if (element.ValueKind == JsonValueKind.Array) return element.EnumerateArray().All(HasUniqueProperties);
        if (element.ValueKind != JsonValueKind.Object) return true;
        var keys = new HashSet<string>(StringComparer.Ordinal);
        return element.EnumerateObject().All(property => keys.Add(property.Name) && HasUniqueProperties(property.Value));
    }

    public void Dispose()
    {
        http.Dispose();
        foreach (var root in trustedRoots) root.Dispose();
    }
}
