using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Tokens;
using Xunit;

namespace ForeignLanguageLearner.Billing.Tests;

public sealed class AppleConsentTests
{
    private const string ClientId = "com.example.app";
    private const string TeamId = "TEAM123456";
    private const string KeyId = "KEY1234567";
    private const string Subject = "apple-subject";

    [Fact]
    public async Task ConsentSignsAClientSecretEveryTimeWithTheSamePrivateKey()
    {
        // A warm Lambda prepares account deletion many times with one private key; each preparation must sign a fresh client secret.
        using var signing = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var privateKey = signing.ExportPkcs8PrivateKeyPem();
        using var apple = new AppleServer();
        using var http = new HttpClient(apple);
        var tokens = new AppleIdentityTokens(http, TimeProvider.System);

        var secrets = new List<string>();
        for (var attempt = 0; attempt < 2; attempt++)
        {
            var consent = new AppleConsent(http, tokens, TimeProvider.System, ClientId, TeamId, KeyId, privateKey);
            var prepared = await consent.Prepare("code", Subject, default);
            Assert.Equal("refresh_token", prepared["token_type_hint"]);
            secrets.Add(prepared["client_secret"]);
        }

        Assert.Equal(2, apple.TokenRequests);
        using var verifying = ECDsa.Create(signing.ExportParameters(includePrivateParameters: false));
        foreach (var secret in secrets)
        {
            var result = await new JsonWebTokenHandler().ValidateTokenAsync(secret, new TokenValidationParameters
            {
                ValidIssuer = TeamId, ValidAudience = AppleIdentityTokens.Issuer, IssuerSigningKey = new ECDsaSecurityKey(verifying),
                ValidAlgorithms = [SecurityAlgorithms.EcdsaSha256],
            });
            Assert.True(result.IsValid, result.Exception?.Message);
            var token = (JsonWebToken)result.SecurityToken;
            Assert.Equal(KeyId, token.Kid);
            Assert.Equal(ClientId, token.Subject);
        }
    }

    /// <summary>Apple's token and key endpoints: the authorization code is exchanged for an identity token of <see cref="Subject"/>.</summary>
    private sealed class AppleServer : HttpMessageHandler
    {
        private readonly RSA identity = RSA.Create(2048);

        public int TokenRequests { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            object body;
            switch (request.RequestUri!.AbsolutePath)
            {
                case "/auth/keys":
                    var key = identity.ExportParameters(includePrivateParameters: false);
                    body = new KeySet([new PublicKey("RSA", "identity", "sig", SecurityAlgorithms.RsaSha256,
                        Base64UrlEncoder.Encode(key.Modulus!), Base64UrlEncoder.Encode(key.Exponent!))]);
                    break;
                case "/auth/token":
                    TokenRequests++;
                    var now = DateTime.UtcNow;
                    var idToken = new JsonWebTokenHandler().CreateToken(new SecurityTokenDescriptor
                    {
                        Issuer = AppleIdentityTokens.Issuer, Audience = ClientId, IssuedAt = now, Expires = now.AddMinutes(5),
                        Claims = new Dictionary<string, object> { ["sub"] = Subject },
                        SigningCredentials = new SigningCredentials(new RsaSecurityKey(identity) { KeyId = "identity" }, SecurityAlgorithms.RsaSha256),
                    });
                    body = new TokenResponse(idToken, "refresh");
                    break;
                default:
                    return Task.FromResult(new HttpResponseMessage(HttpStatusCode.NotFound));
            }
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK)
            {
                Content = new StringContent(JsonSerializer.Serialize(body, body.GetType()), Encoding.UTF8, "application/json"),
            });
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing) identity.Dispose();
            base.Dispose(disposing);
        }
    }

    private sealed record KeySet([property: JsonPropertyName("keys")] IReadOnlyList<PublicKey> Keys);

    private sealed record PublicKey(
        [property: JsonPropertyName("kty")] string Kty, [property: JsonPropertyName("kid")] string Kid,
        [property: JsonPropertyName("use")] string Use, [property: JsonPropertyName("alg")] string Alg,
        [property: JsonPropertyName("n")] string N, [property: JsonPropertyName("e")] string E);

    private sealed record TokenResponse(
        [property: JsonPropertyName("id_token")] string IdToken, [property: JsonPropertyName("refresh_token")] string RefreshToken);
}
