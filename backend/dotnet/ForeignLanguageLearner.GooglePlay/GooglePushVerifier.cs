using System.Buffers.Text;
using System.Security.Cryptography;
using System.Text.Json;

namespace ForeignLanguageLearner.GooglePlay;

/// <summary>Proves that Google's Pub/Sub sent a push: its OpenID Connect token must be signed by Google for our service account and
/// our audience. Anyone can sign in as a service account of their own, so the signature alone proves nothing.</summary>
internal sealed class GooglePushVerifier(GooglePlayApplication app, HttpClient http, TimeProvider clock)
{
    private const string KeysUrl = "https://www.googleapis.com/oauth2/v3/certs";
    private static readonly TimeSpan MinimumKeyAge = TimeSpan.FromMinutes(5);
    private static readonly TimeSpan MaximumKeyAge = TimeSpan.FromHours(24);
    private const long ClockSkew = 60;
    private KeyCache? keys;

    public async Task Verify(string? authorization, CancellationToken cancellation)
    {
        const string scheme = "Bearer ";
        if (authorization is not { Length: > 7 and < 8192 } || !authorization.StartsWith(scheme, StringComparison.OrdinalIgnoreCase))
            throw GooglePlayException.InvalidNotification();
        var token = authorization[scheme.Length..].Trim();
        try
        {
            if (await Key(GoogleJwt.KeyId(token), cancellation) is not { } key) throw GooglePlayException.InvalidNotification();
            var claims = GoogleJwt.Verify<GooglePushClaims>(token, key);
            var now = clock.GetUtcNow().ToUnixTimeSeconds();
            if (claims.Issuer is not ("https://accounts.google.com" or "accounts.google.com") || claims.Audience != app.PushAudience ||
                claims.Email != app.PushServiceAccount || claims.EmailVerified.Kind != JsonValueKind.True ||
                !(claims.ExpiresAt > now - ClockSkew) || !(claims.IssuedAt <= now + ClockSkew))
                throw GooglePlayException.InvalidNotification();
        }
        catch (Exception error) when (error is FormatException or JsonException or CryptographicException)
        {
            throw GooglePlayException.InvalidNotification();
        }
    }

    /// <summary>Google publishes a new key before using it, so an unknown one is looked up again only after a pause: forged tokens
    /// must not make us call Google each time.</summary>
    private async Task<RSAParameters?> Key(string id, CancellationToken cancellation)
    {
        var now = clock.GetUtcNow();
        var cached = keys;
        if (cached is null || now >= cached.ExpiresAt || !cached.Keys.ContainsKey(id) && now >= cached.LoadedAt + MinimumKeyAge)
            keys = cached = await Load(now, cancellation);
        return cached.Keys.TryGetValue(id, out var key) ? key : null;
    }

    private Task<KeyCache> Load(DateTimeOffset now, CancellationToken cancellation) => GoogleHttp.Send(http, () => new HttpRequestMessage(HttpMethod.Get, KeysUrl),
        async (response, token) =>
        {
            response.EnsureSuccessStatusCode();
            var set = await GoogleHttp.Read<GoogleKeySet>(response, token);
            var found = new Dictionary<string, RSAParameters>(StringComparer.Ordinal);
            foreach (var key in set.Keys ?? [])
                if (key is { Type: "RSA", Id: { Length: > 0 } id, Modulus: { Length: > 0 } modulus, Exponent: { Length: > 0 } exponent })
                    found[id] = new RSAParameters { Modulus = Base64Url.DecodeFromChars(modulus), Exponent = Base64Url.DecodeFromChars(exponent) };
            var age = response.Headers.CacheControl?.MaxAge ?? MinimumKeyAge;
            return new KeyCache(found, now, now + TimeSpan.FromTicks(Math.Clamp(age.Ticks, MinimumKeyAge.Ticks, MaximumKeyAge.Ticks)));
        }, cancellation);

    private sealed record KeyCache(IReadOnlyDictionary<string, RSAParameters> Keys, DateTimeOffset LoadedAt, DateTimeOffset ExpiresAt);
}
