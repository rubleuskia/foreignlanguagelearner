using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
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
        var payload = await Verify<AppleEventToken>(signed, audiences, requireExpiration: false, cancellation);
        var item = payload.Events ?? new AppleEventClaim();
        var type = item.Type;
        if (type is null || !EventTypes.Contains(type)) throw new CloudException("UNSUPPORTED_IDENTITY_EVENT");
        var subject = item.Subject;
        var tokenId = payload.TokenId;
        var occurred = item.EventTime;
        if (string.IsNullOrEmpty(subject) || subject.EnumerateRunes().Count() > 256 ||
            string.IsNullOrEmpty(tokenId) || tokenId.EnumerateRunes().Count() > 512 ||
            occurred is not > 0 || occurred > clock.GetUtcNow().ToUnixTimeSeconds() + 60)
            throw new CloudException("INVALID_IDENTITY_EVENT");
        return new AppleIdentityEvent(CloudJson.UrlUuid("apple-identity:" + tokenId).ToString(), subject, type, occurred.Value);
    }

    public async Task<string> VerifySubject(string signed, string audience, CancellationToken cancellation)
    {
        var payload = await Verify<AppleSubjectToken>(signed, [audience], requireExpiration: true, cancellation);
        return payload.Subject is { Length: > 0 } subject ? subject : throw new CloudException("INVALID_APPLE_IDENTITY");
    }

    private async Task<T> Verify<T>(string signed, IReadOnlyList<string> audiences, bool requireExpiration, CancellationToken cancellation)
        where T : AppleIdentityToken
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
            var payload = JsonSerializer.Deserialize<T>(Base64UrlEncoder.DecodeBytes(token.EncodedPayload), CloudJsonOptions.Wire);
            if (payload?.IssuedAt is not { } issued || issued > now.ToUnixTimeSeconds() + 5)
                throw new CloudException("INVALID_APPLE_IDENTITY");
            return payload;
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
        var subject = await tokens.VerifySubject(value?.IdToken ?? "", clientId, cancellation);
        if (!CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(subject), Encoding.UTF8.GetBytes(appleSubject)))
            throw new CloudException("APPLE_ACCOUNT_CONFLICT", 409);
        var refresh = value?.RefreshToken;
        var token = string.IsNullOrEmpty(refresh) ? value?.AccessToken : refresh;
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
        // The default CryptoProviderFactory caches signature providers by the key's thumbprint, so a provider holding this ECDsa would
        // outlive it and be reused, already disposed, by the next secret signed with the same private key in a warm Lambda.
        // A factory without that cache creates and releases the provider within CreateToken, while the key is still alive.
        var signingKey = new ECDsaSecurityKey(key)
        {
            KeyId = keyId, CryptoProviderFactory = new CryptoProviderFactory { CacheSignatureProviders = false },
        };
        return new JsonWebTokenHandler().CreateToken(new SecurityTokenDescriptor
        {
            Issuer = teamId, Audience = AppleIdentityTokens.Issuer, IssuedAt = now, Expires = now.AddMinutes(5),
            Claims = new Dictionary<string, object> { ["sub"] = clientId },
            SigningCredentials = new SigningCredentials(signingKey, SecurityAlgorithms.EcdsaSha256),
        });
    }

    private async Task<AppleTokenResponse?> Post(string path, IReadOnlyDictionary<string, string> fields, CancellationToken cancellation)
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
            return raw.Length == 0 ? null : CloudJson.ReadObject<AppleTokenResponse>(raw);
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

/// <summary>Claims of an Apple-signed identity token that every verification reads.</summary>
internal abstract record AppleIdentityToken
{
    [JsonPropertyName("iat"), JsonConverter(typeof(LooseInt64Converter))] public long? IssuedAt { get; init; }
}

/// <summary>Sign in with Apple server-to-server notification token.</summary>
internal sealed record AppleEventToken : AppleIdentityToken
{
    [JsonPropertyName("jti"), JsonConverter(typeof(LooseStringConverter))] public string? TokenId { get; init; }
    /// <summary>The event, sent as an object or as a string holding its JSON.</summary>
    [JsonPropertyName("events"), JsonConverter(typeof(AppleEventClaimConverter))] public AppleEventClaim? Events { get; init; }
}

/// <summary>Identity token returned by the Apple token endpoint.</summary>
internal sealed record AppleSubjectToken : AppleIdentityToken
{
    [JsonPropertyName("sub"), JsonConverter(typeof(LooseStringConverter))] public string? Subject { get; init; }
}

internal sealed record AppleEventClaim
{
    [JsonPropertyName("type"), JsonConverter(typeof(LooseStringConverter))] public string? Type { get; init; }
    [JsonPropertyName("sub"), JsonConverter(typeof(LooseStringConverter))] public string? Subject { get; init; }
    [JsonPropertyName("event_time"), JsonConverter(typeof(LooseInt64Converter))] public long? EventTime { get; init; }
}

/// <summary>Reads the <c>events</c> claim: an object, or a string holding JSON (malformed JSON fails the token). Any other value
/// reads as an empty event.</summary>
internal sealed class AppleEventClaimConverter : JsonConverter<AppleEventClaim?>
{
    public override AppleEventClaim? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.StartObject) return JsonSerializer.Deserialize<AppleEventClaim>(ref reader, options);
        if (reader.TokenType == JsonTokenType.String)
            return CloudJson.ReadObject<AppleEventClaim>(Encoding.UTF8.GetBytes(reader.GetString()!), options) ?? new AppleEventClaim();
        reader.Skip();
        return new AppleEventClaim();
    }

    public override void Write(Utf8JsonWriter writer, AppleEventClaim? value, JsonSerializerOptions options) =>
        JsonSerializer.Serialize(writer, value, options);
}

/// <summary>Response of the Apple <c>/auth/token</c> endpoint.</summary>
internal sealed record AppleTokenResponse
{
    [JsonPropertyName("id_token"), JsonConverter(typeof(LooseStringConverter))] public string? IdToken { get; init; }
    [JsonPropertyName("refresh_token"), JsonConverter(typeof(LooseStringConverter))] public string? RefreshToken { get; init; }
    [JsonPropertyName("access_token"), JsonConverter(typeof(LooseStringConverter))] public string? AccessToken { get; init; }
}
