using System.Security.Cryptography;

namespace ForeignLanguageLearner.AppStore;

/// <summary>The trust anchor of App Store signatures: Apple Root CA - G3, packaged with the code and checked against its published
/// SHA-256 fingerprint (https://www.apple.com/certificateauthority/).</summary>
public static class AppleTrustRoots
{
    private const string Fingerprint = "63343abfb89a6a03ebb57e9b3f5fa7be7c4f5c756f3017b3a8c488c3653e9179";

    public static IReadOnlyList<byte[]> Load()
    {
        using var resource = typeof(AppleTrustRoots).Assembly.GetManifestResourceStream("AppleRootCA-G3.cer")
            ?? throw new InvalidOperationException("The Apple root certificate is not packaged");
        using var bytes = new MemoryStream();
        resource.CopyTo(bytes);
        var root = bytes.ToArray();
        return Convert.ToHexStringLower(SHA256.HashData(root)) == Fingerprint
            ? [root] : throw new InvalidOperationException("The packaged Apple root certificate does not match its fingerprint");
    }
}
