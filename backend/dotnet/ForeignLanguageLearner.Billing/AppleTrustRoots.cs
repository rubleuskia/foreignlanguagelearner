using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace ForeignLanguageLearner.Billing;

public static class AppleTrustRoots
{
    /// <summary>Packages are built with externally reviewed DER SHA-256 fingerprints.</summary>
    public static IReadOnlyList<byte[]> Load(string directory, IReadOnlySet<string>? reviewedSha256 = null)
    {
        var roots = Directory.EnumerateFiles(directory, "*.cer").Order(StringComparer.Ordinal).Select(File.ReadAllBytes).ToArray();
        if (roots.Length == 0) throw new InvalidOperationException("No reviewed Apple trust anchors packaged");
        if (reviewedSha256 is not null)
        {
            var actual = roots.Select(der => Convert.ToHexStringLower(SHA256.HashData(der))).ToHashSet(StringComparer.OrdinalIgnoreCase);
            if (!actual.SetEquals(reviewedSha256)) throw new InvalidOperationException("Apple root fingerprints do not match the reviewed allowlist");
        }
        foreach (var der in roots)
        {
            using var certificate = X509CertificateLoader.LoadCertificate(der);
            if (!der.AsSpan().SequenceEqual(certificate.RawData))
                throw new InvalidOperationException("Apple trust anchors must be DER certificates");
        }
        return roots;
    }
}
