using System.Net;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using Org.BouncyCastle.Crypto.Operators;
using Org.BouncyCastle.Ocsp;
using Org.BouncyCastle.Security;
using Org.BouncyCastle.X509;
using Xunit;
using static ForeignLanguageLearner.AppStore.AppleSignedDataVerifier;

namespace ForeignLanguageLearner.AppStore.Tests;

internal enum OcspResult
{
    Good, Revoked, Unknown, WrongSerial, Stale, Future, NoNextUpdate, BadSignature, UnauthorizedDelegate, RetryLater, HttpFailure,
}

/// <summary>Stands in for Apple's certificate authority: signs App Store payloads and answers revocation checks, so tests run the real
/// verifier. It exists only in test projects; the deployed code trusts the embedded Apple root alone.</summary>
internal sealed class AppleCertificateFixture : IDisposable
{
    private const string SigningExtension = "1.2.840.113635.100.6.11.1";
    private const string IntermediateExtension = "1.2.840.113635.100.6.2.1";
    private readonly ECDsa rootKey = ECDsa.Create(ECCurve.NamedCurves.nistP256);
    private readonly ECDsa intermediateKey = ECDsa.Create(ECCurve.NamedCurves.nistP256);
    private readonly ECDsa leafKey = ECDsa.Create(ECCurve.NamedCurves.nistP256);
    private readonly ECDsa delegateKey = ECDsa.Create(ECCurve.NamedCurves.nistP256);
    private readonly X509Certificate2 root;
    private readonly X509Certificate2 intermediate;
    private readonly X509Certificate2 leaf;
    private readonly X509Certificate2 responder;
    private readonly X509Certificate2 unauthorizedResponder;

    public MutableClock Clock { get; } = new(DateTimeOffset.FromUnixTimeSeconds(DateTimeOffset.UtcNow.ToUnixTimeSeconds()));
    public AppleApplication Application { get; } = new([AppleApplication.Sandbox], "com.example.billing");
    public Uri Endpoint { get; }
    public byte[] Root => root.RawData;
    public OcspResult LeafStatus { get; set; }
    public OcspResult IntermediateStatus { get; set; }
    public bool UseDelegate { get; set; }
    public List<string> CheckedSerials { get; } = [];
    public TimeSpan TimeToNextUpdate { get; set; } = TimeSpan.FromMinutes(10);

    public AppleCertificateFixture(Uri? endpoint = null, bool hasStoreKitExtension = true)
    {
        Endpoint = endpoint ?? new Uri("http://ocsp.example.test/ocsp");
        var now = Clock.GetUtcNow();
        var rootRequest = CreateRequest("Test Apple Root", rootKey, 1, null);
        root = rootRequest.Create(rootRequest.SubjectName, X509SignatureGenerator.CreateForECDsa(rootKey),
            now.AddDays(-1), now.AddDays(1), RandomNumberGenerator.GetBytes(16));
        intermediate = Issue("Test Apple Intermediate", intermediateKey, root, rootKey, 0, IntermediateExtension);
        leaf = Issue("Test App Store Signing", leafKey, intermediate, intermediateKey, null, hasStoreKitExtension ? SigningExtension : null);
        responder = Issue("Test delegated responder", delegateKey, intermediate, intermediateKey, null, null, true);
        unauthorizedResponder = Issue("Test responder without extended key usage", delegateKey, intermediate, intermediateKey, null, null);
    }

    private X509Certificate2 Issue(string subject, ECDsa key, X509Certificate2 issuer, ECDsa issuerKey, int? caDepth,
        string? oid, bool ocsp = false)
    {
        var request = CreateRequest(subject, key, caDepth, oid);
        request.CertificateExtensions.Add(new X509AuthorityKeyIdentifierExtension(
            X509AuthorityKeyIdentifierExtension.CreateFromCertificate(issuer, true, false).RawData, false));
        request.CertificateExtensions.Add(new X509AuthorityInformationAccessExtension([Endpoint.AbsoluteUri], []));
        if (ocsp) request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(new OidCollection { new("1.3.6.1.5.5.7.3.9") }, false));
        var now = Clock.GetUtcNow();
        return request.Create(issuer.SubjectName, X509SignatureGenerator.CreateForECDsa(issuerKey), now.AddHours(-12), now.AddHours(12),
            RandomNumberGenerator.GetBytes(16));
    }

    private static CertificateRequest CreateRequest(string subject, ECDsa key, int? caDepth, string? oid)
    {
        var request = new CertificateRequest($"CN={subject}", key, HashAlgorithmName.SHA256);
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(caDepth.HasValue, caDepth.HasValue, caDepth ?? 0, true));
        var usage = X509KeyUsageFlags.DigitalSignature;
        if (caDepth.HasValue) usage |= X509KeyUsageFlags.KeyCertSign | X509KeyUsageFlags.CrlSign;
        request.CertificateExtensions.Add(new X509KeyUsageExtension(usage, true));
        request.CertificateExtensions.Add(new X509SubjectKeyIdentifierExtension(request.PublicKey, false));
        if (oid is not null) request.CertificateExtensions.Add(new System.Security.Cryptography.X509Certificates.X509Extension(oid, [0x05, 0x00], false));
        return request;
    }

    public AppleSignedDataVerifier Verifier(AppleApplication? app = null, byte[]? trustAnchor = null) =>
        new(app ?? Application, [trustAnchor ?? Root], Http(), Clock);

    /// <summary>Reaches the test OCSP responder and, when given, a stub of the App Store Server API. Any other request fails the test.</summary>
    public HttpClient Http(Func<HttpRequestMessage, HttpResponseMessage>? serverApi = null) => new(new Transport(this, serverApi));

    public Dictionary<string, object> Transaction() => new()
    {
        ["bundleId"] = Application.BundleId, ["environment"] = AppleApplication.Sandbox, ["productId"] = "monthly",
        ["type"] = "Auto-Renewable Subscription", ["inAppOwnershipType"] = "PURCHASED", ["appAccountToken"] = Guid.NewGuid().ToString(),
        ["originalTransactionId"] = "100", ["transactionId"] = "101", ["signedDate"] = Clock.GetUtcNow().ToUnixTimeMilliseconds(),
        ["expiresDate"] = Clock.GetUtcNow().AddHours(1).ToUnixTimeMilliseconds(),
    };

    public string Sign(object payload, string algorithm = "ES256")
    {
        var x5c = new[] { leaf, intermediate, root }.Select(cert => Convert.ToBase64String(cert.RawData));
        var header = Encode(JsonSerializer.SerializeToUtf8Bytes(new { alg = algorithm, x5c }));
        var body = Encode(JsonSerializer.SerializeToUtf8Bytes(payload));
        var text = $"{header}.{body}";
        return text + "." + Encode(leafKey.SignData(Encoding.ASCII.GetBytes(text), HashAlgorithmName.SHA256,
            DSASignatureFormat.IeeeP1363FixedFieldConcatenation));
    }

    public (HttpStatusCode Code, byte[] Bytes) Respond(byte[] request)
    {
        var id = Assert.Single(new OcspReq(request).GetRequestList()).GetCertID();
        var parser = new X509CertificateParser();
        var rootCertificate = parser.ReadCertificate(root.RawData);
        var intermediateCertificate = parser.ReadCertificate(intermediate.RawData);
        var leafCertificate = parser.ReadCertificate(leaf.RawData);
        var isLeaf = id.SerialNumber.Equals(leafCertificate.SerialNumber);
        Assert.True(id.MatchesIssuer(isLeaf ? intermediateCertificate : rootCertificate));
        CheckedSerials.Add(isLeaf ? "leaf" : "intermediate");
        var behavior = isLeaf ? LeafStatus : IntermediateStatus;
        if (behavior == OcspResult.HttpFailure) return (HttpStatusCode.ServiceUnavailable, []);
        if (behavior == OcspResult.RetryLater) return (HttpStatusCode.OK, new OCSPRespGenerator().Generate(3, null).GetEncoded());

        var delegated = isLeaf && (UseDelegate || behavior == OcspResult.UnauthorizedDelegate);
        var signer = delegated
            ? parser.ReadCertificate((behavior == OcspResult.UnauthorizedDelegate ? unauthorizedResponder : responder).RawData)
            : (isLeaf ? intermediateCertificate : rootCertificate);
        var signerKey = behavior == OcspResult.BadSignature ? leafKey : delegated ? delegateKey : isLeaf ? intermediateKey : rootKey;
        var generator = new BasicOcspRespGenerator(signer.GetPublicKey());
        var now = Clock.GetUtcNow().UtcDateTime;
        var thisUpdate = behavior switch
        {
            OcspResult.Stale => now.AddMinutes(-20), OcspResult.Future => now.AddMinutes(2), _ => now.AddSeconds(-5),
        };
        DateTime? nextUpdate = behavior switch
        {
            OcspResult.Stale => now.AddMinutes(-10), OcspResult.NoNextUpdate => null, _ => now.Add(TimeToNextUpdate),
        };
        var status = behavior switch
        {
            OcspResult.Unknown => new UnknownStatus(),
            OcspResult.Revoked => new RevokedStatus(now.AddMinutes(-3), 0),
            _ => CertificateStatus.Good,
        };
        if (behavior == OcspResult.WrongSerial) id = CertificateID.DeriveCertificateID(id, Org.BouncyCastle.Math.BigInteger.One);
        generator.AddResponse(id, status, thisUpdate, nextUpdate, null);
        var signature = new Asn1SignatureFactory("SHA256withECDSA", PrivateKeyFactory.CreateKey(signerKey.ExportPkcs8PrivateKey()));
        var response = generator.Generate(signature, delegated ? [signer] : [], now);
        return (HttpStatusCode.OK, new OCSPRespGenerator().Generate(0, response).GetEncoded());
    }

    public void Dispose()
    {
        foreach (var cert in new[] { root, intermediate, leaf, responder, unauthorizedResponder }) cert.Dispose();
        foreach (var key in new[] { rootKey, intermediateKey, leafKey, delegateKey }) key.Dispose();
    }

    private sealed class Transport(AppleCertificateFixture fixture, Func<HttpRequestMessage, HttpResponseMessage>? serverApi) : HttpMessageHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            if (serverApi is not null && request.Method == HttpMethod.Get) return serverApi(request);
            Assert.Equal(HttpMethod.Post, request.Method);
            Assert.Equal(fixture.Endpoint, request.RequestUri);
            Assert.Equal("application/ocsp-request", request.Content!.Headers.ContentType?.MediaType);
            var (code, response) = fixture.Respond(await request.Content.ReadAsByteArrayAsync(cancellationToken));
            return new HttpResponseMessage(code) { Content = new ByteArrayContent(response) };
        }
    }
}

internal sealed class MutableClock(DateTimeOffset now) : TimeProvider
{
    public override DateTimeOffset GetUtcNow() => now;
    public void Advance(TimeSpan by) => now += by;
}
