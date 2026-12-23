using System.Net;
using System.Net.Http.Headers;
using Org.BouncyCastle.Asn1;
using Org.BouncyCastle.Asn1.Nist;
using Org.BouncyCastle.Asn1.Ocsp;
using Org.BouncyCastle.Asn1.Oiw;
using Org.BouncyCastle.Asn1.X509;
using Org.BouncyCastle.Ocsp;
using Org.BouncyCastle.X509;

namespace ForeignLanguageLearner.AppStore;

internal sealed class AppleOcsp(HttpClient http, TimeProvider clock)
{
    private const int MaxResponseBytes = 256 * 1024;
    private static readonly TimeSpan ClockSkew = TimeSpan.FromMinutes(1);
    private static readonly AlgorithmIdentifier Sha256 = new(NistObjectIdentifiers.IdSha256, DerNull.Instance);

    public async Task<DateTimeOffset> Check(X509Certificate certificate, X509Certificate issuer, CancellationToken cancellation)
    {
        var authority = AuthorityInformationAccess.FromExtensions(certificate.CertificateStructure.TbsCertificate.Extensions);
        var endpoints = (authority?.GetAccessDescriptions() ?? [])
            .Where(item => item.AccessMethod.Equals(AccessDescription.IdADOcsp) &&
                item.AccessLocation.TagNo == GeneralName.UniformResourceIdentifier)
            .Select(item => Uri.TryCreate(DerIA5String.GetInstance(item.AccessLocation.Name).GetString(), UriKind.Absolute, out var url)
                ? url : null)
            .OfType<Uri>()
            .Where(url => url.Scheme is "http" or "https" && string.IsNullOrEmpty(url.UserInfo) && string.IsNullOrEmpty(url.Fragment))
            .Distinct().ToArray();
        if (endpoints.Length == 0) throw AppStoreException.InvalidSignature();

        var builder = new OcspReqGenerator();
        builder.AddRequest(new CertificateID(Sha256, issuer, certificate.SerialNumber));
        var request = builder.Generate().GetEncoded();
        foreach (var endpoint in endpoints)
        {
            var bytes = await Fetch(endpoint, request, cancellation);
            if (bytes is null) continue;
            var reply = new OcspResp(OcspResponse.GetInstance(Asn1Object.FromByteArray(bytes)));
            // RFC 6960 internalError and tryLater describe temporary service failures.
            if (reply.Status is 2 or 3) continue;
            if (reply.Status != 0 || reply.GetResponseObject() is not BasicOcspResp basic)
                throw AppStoreException.InvalidSignature();
            return Validate(basic, certificate, issuer);
        }
        throw AppStoreException.VerificationUnavailable();
    }

    private async Task<byte[]?> Fetch(Uri endpoint, byte[] request, CancellationToken cancellation)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        timeout.CancelAfter(TimeSpan.FromSeconds(10));
        try
        {
            using var message = new HttpRequestMessage(HttpMethod.Post, endpoint) { Content = new ByteArrayContent(request) };
            message.Content.Headers.ContentType = new MediaTypeHeaderValue("application/ocsp-request");
            message.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/ocsp-response"));
            using var response = await http.SendAsync(message, HttpCompletionOption.ResponseHeadersRead, timeout.Token);
            if (response.StatusCode != HttpStatusCode.OK) return null;
            return await CloudHttp.ReadBounded(response.Content, MaxResponseBytes, timeout.Token);
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested) { return null; }
        catch (HttpRequestException) { return null; }
        catch (IOException) { return null; }
    }

    private DateTimeOffset Validate(BasicOcspResp reply, X509Certificate certificate, X509Certificate issuer)
    {
        var now = clock.GetUtcNow();
        var produced = new DateTimeOffset(reply.ProducedAt.ToUniversalTime());
        if (produced > now + ClockSkew || reply.ResponseExtensions?.GetCriticalExtensionOids().Length > 0)
            throw AppStoreException.InvalidSignature();

        var responders = reply.GetCerts().Prepend(issuer);
        var authority = responders.FirstOrDefault(candidate =>
            (reply.ResponderId.Equals(new RespID(candidate.SubjectDN)) ||
             reply.ResponderId.Equals(new RespID(candidate.GetPublicKey()))) &&
            IsAuthorized(candidate, issuer, now.UtcDateTime) && reply.Verify(candidate.GetPublicKey()));
        if (authority is null) throw AppStoreException.InvalidSignature();

        var matches = reply.Responses.Where(response =>
        {
            var id = response.GetCertID();
            return id.SerialNumber.Equals(certificate.SerialNumber) &&
                (id.HashAlgOid == NistObjectIdentifiers.IdSha256.Id || id.HashAlgOid == OiwObjectIdentifiers.IdSha1.Id ||
                 id.HashAlgOid == NistObjectIdentifiers.IdSha384.Id || id.HashAlgOid == NistObjectIdentifiers.IdSha512.Id) &&
                id.MatchesIssuer(issuer);
        }).ToArray();
        if (matches.Length != 1) throw AppStoreException.InvalidSignature();
        var status = matches[0];
        if (status.GetCertStatus() is not null || status.SingleExtensions?.GetCriticalExtensionOids().Length > 0 ||
            status.NextUpdate is not { } nextUpdate)
            throw AppStoreException.InvalidSignature();
        var next = new DateTimeOffset(nextUpdate.ToUniversalTime());
        var current = new DateTimeOffset(status.ThisUpdate.ToUniversalTime());
        if (current > now + ClockSkew || next < now - ClockSkew || next <= current || produced < current - ClockSkew)
            throw AppStoreException.InvalidSignature();
        return next;
    }

    private static bool IsAuthorized(X509Certificate candidate, X509Certificate issuer, DateTime now)
    {
        if (candidate.Equals(issuer)) return true;
        if (!candidate.IsValid(now) || !candidate.IssuerDN.Equivalent(issuer.SubjectDN) ||
            candidate.GetExtendedKeyUsage()?.Contains(KeyPurposeID.id_kp_OCSPSigning) != true ||
            candidate.GetKeyUsage() is { } usage && (usage.Length == 0 || !usage[0]))
            return false;
        return candidate.IsSignatureValid(issuer.GetPublicKey());
    }
}
