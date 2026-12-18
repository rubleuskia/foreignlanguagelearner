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

    public async Task<JsonElement> Transaction(string signed, CancellationToken cancellation = default)
    {
        var payload = await Verify(signed, cancellation);
        app.ValidateTransaction(payload);
        return payload;
    }

    public async Task<JsonElement> Notification(string signed, CancellationToken cancellation = default)
    {
        var payload = await Verify(signed, cancellation);
        app.ValidateNotification(payload);
        return payload;
    }

    public async Task<JsonElement> Renewal(string signed, CancellationToken cancellation = default)
    {
        var payload = await Verify(signed, cancellation);
        if (payload.Text("environment") != app.Environment) throw BillingException.InvalidSignature();
        return payload;
    }

    private async Task<JsonElement> Verify(string signed, CancellationToken cancellation)
    {
        try
        {
            if (string.IsNullOrEmpty(signed) || signed.Length > MaxSignedLength) throw BillingException.InvalidSignature();
            var parts = signed.Split('.', 4);
            if (parts.Length != 3) throw BillingException.InvalidSignature();
            using var header = ParseObject(Decode(parts[0]));
            var claims = header.RootElement;
            if (claims.Text("alg") != "ES256" || claims.Child("crit").ValueKind != JsonValueKind.Undefined ||
                claims.Child("b64").ValueKind != JsonValueKind.Undefined)
                throw BillingException.InvalidSignature();
            var chainValues = claims.Array("x5c").ToArray();
            if (chainValues.Length != 3 || chainValues.Any(value => value.ValueKind != JsonValueKind.String))
                throw BillingException.InvalidSignature();
            // x5c cannot supply trust. Build the chain against the separately packaged roots.
            using var leaf = ParseCertificate(chainValues[0]);
            using var intermediate = ParseCertificate(chainValues[1]);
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

            using var payload = ParseObject(Decode(parts[1]));
            ValidateJwtTimes(payload.RootElement, now.ToUnixTimeSeconds());
            await CheckRevocation(leaf, intermediate, chain.ChainElements[2].Certificate, cancellation);
            return payload.RootElement.Clone();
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

    private static void ValidateJwtTimes(JsonElement payload, long now)
    {
        if (payload.Child("exp").ValueKind != JsonValueKind.Undefined && !(payload.Integer("exp") > now) ||
            payload.Child("nbf").ValueKind != JsonValueKind.Undefined && !(payload.Integer("nbf") <= now) ||
            payload.Child("iat").ValueKind != JsonValueKind.Undefined && !(payload.Integer("iat") <= now))
            throw BillingException.InvalidSignature();
    }

    private static X509Certificate2 ParseCertificate(JsonElement value)
    {
        var encoded = value.GetString()!;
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

    private static JsonDocument ParseObject(byte[] bytes)
    {
        var json = JsonDocument.Parse(bytes);
        if (json.RootElement.ValueKind == JsonValueKind.Object && HasUniqueProperties(json.RootElement)) return json;
        json.Dispose();
        throw BillingException.InvalidSignature();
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
