using System.Buffers.Text;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ForeignLanguageLearner.GooglePlay;

/// <summary>RS256 JSON Web Tokens, the only kind Google uses for service accounts and Pub/Sub.</summary>
internal static class GoogleJwt
{
    private const string Algorithm = "RS256";

    public static string Sign<T>(T claims, string privateKey)
    {
        var token = $"{Encode(new GoogleJwtHeader { Algorithm = Algorithm, Type = "JWT" })}.{Encode(claims)}";
        using var key = RSA.Create();
        key.ImportFromPem(privateKey);
        return $"{token}.{Base64Url.EncodeToString(key.SignData(Encoding.ASCII.GetBytes(token), HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1))}";
    }

    /// <summary>The id of the key that must have signed the token.</summary>
    public static string KeyId(string token) =>
        Decode<GoogleJwtHeader>(Parts(token)[0]) is { Algorithm: Algorithm, KeyId: { Length: > 0 } id } ? id : throw new FormatException("Unsupported token");

    /// <summary>The claims, if <paramref name="key"/> signed them.</summary>
    public static T Verify<T>(string token, RSAParameters key) where T : class
    {
        var parts = Parts(token);
        using var rsa = RSA.Create(key);
        if (!rsa.VerifyData(Encoding.ASCII.GetBytes($"{parts[0]}.{parts[1]}"), Base64Url.DecodeFromChars(parts[2]), HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1))
            throw new CryptographicException("Invalid token signature");
        return Decode<T>(parts[1]);
    }

    private static string[] Parts(string token) => token.Split('.') is { Length: 3 } parts ? parts : throw new FormatException("Not a signed token");
    private static string Encode<T>(T value) => Base64Url.EncodeToString(JsonSerializer.SerializeToUtf8Bytes(value, CloudJsonOptions.Wire));
    private static T Decode<T>(string part) where T : class =>
        CloudJson.ReadObject<T>(Base64Url.DecodeFromChars(part)) ?? throw new FormatException("Not a JSON object");
}
