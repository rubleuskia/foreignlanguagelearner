using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Tokens;

namespace ForeignLanguageLearner.Cloud;

public sealed record AppleIdentityEvent(string EventId, string Subject, string Type, long OccurredAt);

public sealed class AppleIdentityTokens(HttpClient http, TimeProvider clock)
{
    public const string Issuer = "https://appleid.apple.com";
    private static readonly HashSet<string> EventTypes = ["consent-revoked", "account-deleted", "email-enabled", "email-disabled"];
    private readonly JsonWebTokenHandler jwt = new() { MaximumTokenSizeInBytes = 60_000 };
    private readonly SemaphoreSlim refresh = new(1, 1);
    private JsonWebKeySet? cached;
    private DateTimeOffset cachedUntil;

    public async Task<AppleIdentityEvent> VerifyEvent(string signed, IReadOnlyList<string> audiences, CancellationToken cancellation)
    {
        var payload = await Verify(signed, audiences, requireExpiration: false, cancellation);
        var item = payload.Child("events");
        if (item.ValueKind == JsonValueKind.String)
        {
            try
            {
                using var json = JsonDocument.Parse(item.GetString()!);
                item = json.RootElement.Clone();
            }
            catch (JsonException) { throw new CloudException("INVALID_APPLE_IDENTITY"); }
        }
        var type = item.Text("type");
        if (type is null || !EventTypes.Contains(type)) throw new CloudException("UNSUPPORTED_IDENTITY_EVENT");
        var subject = item.Text("sub");
        var tokenId = payload.Text("jti");
        var occurred = item.Integer("event_time");
        if (string.IsNullOrEmpty(subject) || subject.EnumerateRunes().Count() > 256 ||
            string.IsNullOrEmpty(tokenId) || tokenId.EnumerateRunes().Count() > 512 ||
            occurred is not > 0 || occurred > clock.GetUtcNow().ToUnixTimeSeconds() + 60)
            throw new CloudException("INVALID_IDENTITY_EVENT");
        return new AppleIdentityEvent(CloudJson.UrlUuid("apple-identity:" + tokenId).ToString(), subject, type, occurred.Value);
    }

    public async Task<string> VerifySubject(string signed, string audience, CancellationToken cancellation)
    {
        var payload = await Verify(signed, [audience], requireExpiration: true, cancellation);
        return payload.Text("sub") is { Length: > 0 } subject ? subject : throw new CloudException("INVALID_APPLE_IDENTITY");
    }

    private async Task<JsonElement> Verify(string signed, IReadOnlyList<string> audiences, bool requireExpiration, CancellationToken cancellation)
    {
        try
        {
            if (!jwt.CanReadToken(signed)) throw new CloudException("INVALID_APPLE_IDENTITY");
            var token = jwt.ReadJsonWebToken(signed);
            if (token.Alg != SecurityAlgorithms.RsaSha256 || string.IsNullOrEmpty(token.Kid)) throw new CloudException("INVALID_APPLE_IDENTITY");
            var keys = await GetKeys(token.Kid, cancellation);
            var now = clock.GetUtcNow();
            var valid = await jwt.ValidateTokenAsync(signed, new TokenValidationParameters
            {
                ValidIssuer = Issuer, ValidAudiences = audiences, ValidateIssuer = true, ValidateAudience = true,
                IssuerSigningKeys = keys, ValidateIssuerSigningKey = true, RequireSignedTokens = true,
                ValidAlgorithms = [SecurityAlgorithms.RsaSha256], TryAllIssuerSigningKeys = false, RequireExpirationTime = requireExpiration,
                ValidateLifetime = true,
                LifetimeValidator = (notBefore, expires, _, _) =>
                    (!notBefore.HasValue || notBefore <= now.UtcDateTime.AddSeconds(5)) &&
                    (expires.HasValue ? expires > now.UtcDateTime.AddSeconds(-5) : !requireExpiration) &&
                    (!notBefore.HasValue || !expires.HasValue || notBefore <= expires),
            });
            if (!valid.IsValid) throw new CloudException("INVALID_APPLE_IDENTITY");
            using var json = JsonDocument.Parse(Base64UrlEncoder.DecodeBytes(token.EncodedPayload));
            if (json.RootElement.Integer("iat") is not { } issued || issued > now.ToUnixTimeSeconds() + 5)
                throw new CloudException("INVALID_APPLE_IDENTITY");
            return json.RootElement.Clone();
        }
        catch (Exception error) when (error is JsonException or FormatException or ArgumentException or SecurityTokenException)
        {
            throw new CloudException("INVALID_APPLE_IDENTITY");
        }
    }

    private async Task<IReadOnlyList<SecurityKey>> GetKeys(string keyId, CancellationToken cancellation)
    {
        await refresh.WaitAsync(cancellation);
        try
        {
            if (cachedUntil <= clock.GetUtcNow() || cached is null || !cached.Keys.Any(key => key.Kid == keyId))
            {
                using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                deadline.CancelAfter(TimeSpan.FromSeconds(5));
                using var response = await http.GetAsync(Issuer + "/auth/keys", HttpCompletionOption.ResponseHeadersRead, deadline.Token);
                response.EnsureSuccessStatusCode();
                cached = new JsonWebKeySet(Encoding.UTF8.GetString(await CloudHttp.ReadBounded(response.Content, 32_768, deadline.Token)));
                cachedUntil = clock.GetUtcNow().AddMinutes(5);
            }
            return cached.Keys.Where(key => key.Kid == keyId && key.Kty == "RSA" && (key.Use is null or "sig") &&
                (key.Alg is null or SecurityAlgorithms.RsaSha256)).Cast<SecurityKey>().ToArray();
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested) { throw Unavailable(); }
        catch (Exception error) when (error is HttpRequestException or IOException or InvalidDataException or JsonException or ArgumentException)
        {
            throw Unavailable();
        }
        finally { refresh.Release(); }
    }

    internal static CloudException Unavailable() => new("APPLE_VERIFICATION_UNAVAILABLE", 503);
}

public sealed class AppleConsent(HttpClient http, AppleIdentityTokens tokens, TimeProvider clock,
    string clientId, string teamId, string keyId, string privateKey)
{
    public async Task<IReadOnlyDictionary<string, string>> Prepare(string code, string? appleSubject, CancellationToken cancellation)
    {
        if (string.IsNullOrEmpty(appleSubject)) throw new CloudException("APPLE_ACCOUNT_NOT_LINKED", 409);
        var secret = ClientSecret();
        var value = await Post("token", new Dictionary<string, string>
        {
            ["client_id"] = clientId, ["client_secret"] = secret, ["grant_type"] = "authorization_code", ["code"] = code,
        }, cancellation);
        var subject = await tokens.VerifySubject(value.Text("id_token") ?? "", clientId, cancellation);
        if (!CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(subject), Encoding.UTF8.GetBytes(appleSubject)))
            throw new CloudException("APPLE_ACCOUNT_CONFLICT", 409);
        var refresh = value.Text("refresh_token");
        var token = string.IsNullOrEmpty(refresh) ? value.Text("access_token") : refresh;
        if (token is not { Length: > 0 and <= 8192 }) throw new CloudException("INVALID_APPLE_IDENTITY");
        return new Dictionary<string, string>
        {
            ["client_id"] = clientId, ["client_secret"] = secret, ["token"] = token,
            ["token_type_hint"] = string.IsNullOrEmpty(refresh) ? "access_token" : "refresh_token",
        };
    }

    public Task Revoke(IReadOnlyDictionary<string, string> prepared, CancellationToken cancellation) => Post("revoke", prepared, cancellation);

    private string ClientSecret()
    {
        using var key = ECDsa.Create();
        key.ImportFromPem(privateKey);
        var now = clock.GetUtcNow().UtcDateTime;
        return new JsonWebTokenHandler().CreateToken(new SecurityTokenDescriptor
        {
            Issuer = teamId, Audience = AppleIdentityTokens.Issuer, IssuedAt = now, Expires = now.AddMinutes(5),
            Claims = new Dictionary<string, object> { ["sub"] = clientId },
            SigningCredentials = new SigningCredentials(new ECDsaSecurityKey(key) { KeyId = keyId }, SecurityAlgorithms.EcdsaSha256),
        });
    }

    private async Task<JsonElement> Post(string path, IReadOnlyDictionary<string, string> fields, CancellationToken cancellation)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        deadline.CancelAfter(TimeSpan.FromSeconds(8));
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Post, $"{AppleIdentityTokens.Issuer}/auth/{path}")
                { Content = new FormUrlEncodedContent(fields) };
            using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            if (path == "token" && response.StatusCode == HttpStatusCode.BadRequest) throw new CloudException("APPLE_REAUTH_REQUIRED");
            response.EnsureSuccessStatusCode();
            var raw = await CloudHttp.ReadBounded(response.Content, 32_768, deadline.Token);
            if (raw.Length == 0) return default;
            using var json = JsonDocument.Parse(raw);
            return json.RootElement.Clone();
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested) { throw AppleIdentityTokens.Unavailable(); }
        catch (Exception error) when (error is HttpRequestException or IOException or InvalidDataException or JsonException)
        {
            throw AppleIdentityTokens.Unavailable();
        }
    }
}

public static class CloudHttp
{
    public static HttpClient CreateClient() => new(new HttpClientHandler { AllowAutoRedirect = false });

    public static async Task<byte[]> ReadBounded(HttpContent content, int maximumBytes, CancellationToken cancellation)
    {
        if (content.Headers.ContentLength > maximumBytes) throw new InvalidDataException("Provider response exceeds the maximum size");
        await using var stream = await content.ReadAsStreamAsync(cancellation);
        using var output = new MemoryStream();
        var buffer = new byte[8192];
        int read;
        while ((read = await stream.ReadAsync(buffer, cancellation)) > 0)
        {
            if (output.Length + read > maximumBytes) throw new InvalidDataException("Provider response exceeds the maximum size");
            output.Write(buffer, 0, read);
        }
        return output.ToArray();
    }
}
