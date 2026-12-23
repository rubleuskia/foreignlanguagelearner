using System.Buffers.Text;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.GooglePlay.Tests;

/// <summary>
/// Google as the backend sees it: sells subscriptions, issues access tokens, answers the Play Developer API and pushes signed
/// notifications. The real <see cref="GooglePlayGateway"/> works against it, only the network and the signing keys are replaced. It exists
/// only in test projects; the deployed code trusts Google's published keys alone.
/// </summary>
internal sealed class FakeGooglePlay : IDisposable
{
    public const string Premium = "premium";
    private const string AccessToken = "access-token";
    private const string PushKeyId = "push-key";

    private readonly Dictionary<string, Dictionary<string, object?>> sales = [];
    private readonly RSA serviceKey = RSA.Create(2048);
    private readonly RSA pushKey = RSA.Create(2048);

    public GooglePlayApplication Application { get; } = new()
    {
        PackageName = "com.example.reader", Products = [Premium], PushServiceAccount = "push@example.iam.gserviceaccount.com",
    };
    public GooglePlayGateway Gateway { get; }
    public StoppedClock Clock { get; } = new();
    /// <summary>Makes the Developer API fail, as during a Google outage.</summary>
    public bool Down { get; set; }
    public bool AcknowledgementsDown { get; set; }
    public int StatusRequests { get; private set; }
    public int KeyRequests { get; private set; }
    public int TokenRequests { get; private set; }
    /// <summary>Acknowledged purchase tokens and the account each acknowledgement attached.</summary>
    public List<(string Token, string? Account)> Acknowledged { get; } = [];

    public FakeGooglePlay() => Gateway = new GooglePlayGateway(Application,
        new GoogleServiceAccount("backend@example.iam.gserviceaccount.com", serviceKey.ExportPkcs8PrivateKeyPem()), new HttpClient(new Network(Answer)), Clock);

    /// <summary>Buys a subscription and returns the purchase token Play gives the app.</summary>
    public string Buy(string token, Guid? account, TimeSpan period, string product = Premium, string? replaces = null)
    {
        sales[token] = new()
        {
            ["kind"] = "androidpublisher#subscriptionPurchaseV2", ["subscriptionState"] = "SUBSCRIPTION_STATE_ACTIVE",
            ["acknowledgementState"] = "ACKNOWLEDGEMENT_STATE_PENDING", ["linkedPurchaseToken"] = replaces, ["testPurchase"] = new { },
            ["externalAccountIdentifiers"] = account is null ? null : new { obfuscatedExternalAccountId = account.Value.ToString("D") },
            ["lineItems"] = new[] { Line(product, period) },
        };
        return token;
    }

    /// <summary>An ended subscription is bought again on its page in Google Play: the account is known only from the earlier purchase.</summary>
    public string BuyOutsideApp(string token, Guid account, TimeSpan period)
    {
        Buy(token, null, period);
        sales[token]["outOfAppPurchaseContext"] = new { expiredExternalAccountIdentifiers = new { obfuscatedExternalAccountId = account.ToString("D") } };
        return token;
    }

    public void Renew(string token, TimeSpan period) => Set(token, "ACTIVE", period);
    public void Set(string token, string state, TimeSpan? period = null)
    {
        sales[token]["subscriptionState"] = $"SUBSCRIPTION_STATE_{state}";
        if (period is { } time) sales[token]["lineItems"] = new[] { Line(Premium, time) };
    }
    public void Forget(string token) => sales.Remove(token);
    public Dictionary<string, object?> Purchase(string token) => sales[token];

    private object Line(string product, TimeSpan period) => new
    {
        productId = product, expiryTime = Clock.GetUtcNow().Add(period).ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'"), offerDetails = new { basePlanId = "monthly" },
    };

    /// <summary>What Pub/Sub posts when a subscription changes.</summary>
    public JsonElement Notification(string token, string kind = "subscriptionNotification", string? package = null) => Push(JsonSerializer.Serialize(
        new Dictionary<string, object>
        {
            ["version"] = "1.0", ["packageName"] = package ?? Application.PackageName, ["eventTimeMillis"] = "1",
            [kind] = new { version = "1.0", notificationType = 2, purchaseToken = token },
        }));

    public static JsonElement Push(string data) => JsonSerializer.SerializeToElement(new
    {
        message = new { data = Convert.ToBase64String(Encoding.UTF8.GetBytes(data)), messageId = "1" }, subscription = "projects/p/subscriptions/s",
    });

    /// <summary>The <c>Authorization</c> header of a push, with chosen claims replaced; <paramref name="signer"/> forges the signature.</summary>
    public string Authorization(Action<Dictionary<string, object>>? change = null, RSA? signer = null, string keyId = PushKeyId, string algorithm = "RS256")
    {
        var now = Clock.GetUtcNow().ToUnixTimeSeconds();
        var claims = new Dictionary<string, object>
        {
            ["iss"] = "https://accounts.google.com", ["aud"] = Application.PushAudience, ["email"] = Application.PushServiceAccount,
            ["email_verified"] = true, ["iat"] = now, ["exp"] = now + 3600,
        };
        change?.Invoke(claims);
        var token = $"{Encode(new { alg = algorithm, kid = keyId, typ = "JWT" })}.{Encode(claims)}";
        var signature = (signer ?? pushKey).SignData(Encoding.ASCII.GetBytes(token), HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        return $"Bearer {token}.{Base64Url.EncodeToString(signature)}";
    }

    private static string Encode<T>(T value) => Base64Url.EncodeToString(JsonSerializer.SerializeToUtf8Bytes(value));

    private async Task<HttpResponseMessage> Answer(HttpRequestMessage request)
    {
        var url = request.RequestUri!;
        switch (url.Host)
        {
            case "www.googleapis.com":
                Assert.Equal("/oauth2/v3/certs", url.AbsolutePath);
                KeyRequests++;
                var key = pushKey.ExportParameters(false);
                var keys = Json(new
                {
                    keys = new[] { new { kid = PushKeyId, kty = "RSA", alg = "RS256", n = Base64Url.EncodeToString(key.Modulus), e = Base64Url.EncodeToString(key.Exponent) } },
                });
                keys.Headers.CacheControl = new CacheControlHeaderValue { Public = true, MaxAge = TimeSpan.FromHours(6) };
                return keys;
            case "oauth2.googleapis.com":
                TokenRequests++;
                VerifyAssertion(await request.Content!.ReadAsStringAsync());
                return Json(new { access_token = AccessToken, expires_in = 3599, token_type = "Bearer" });
        }
        Assert.Equal("androidpublisher.googleapis.com", url.Host);
        Assert.Equal(AccessToken, request.Headers.Authorization!.Parameter);
        const string purchases = "/androidpublisher/v3/applications/com.example.reader/purchases/";
        Assert.StartsWith(purchases, url.AbsolutePath);
        var path = url.AbsolutePath[purchases.Length..];
        if (Down) return new HttpResponseMessage(HttpStatusCode.ServiceUnavailable);
        if (request.Method == HttpMethod.Get)
        {
            Assert.StartsWith("subscriptionsv2/tokens/", path);
            StatusRequests++;
            return sales.TryGetValue(Uri.UnescapeDataString(url.Segments[^1]), out var sale) ? Json(sale) : new HttpResponseMessage(HttpStatusCode.NotFound);
        }
        Assert.StartsWith("subscriptions/premium/tokens/", path);
        Assert.EndsWith(":acknowledge", path);
        if (AcknowledgementsDown) return new HttpResponseMessage(HttpStatusCode.ServiceUnavailable);
        var token = Uri.UnescapeDataString(path["subscriptions/premium/tokens/".Length..^":acknowledge".Length]);
        var body = await request.Content!.ReadFromJsonAsync<JsonElement>();
        var account = body.Child("externalAccountIds").Text("obfuscatedAccountId");
        sales[token]["acknowledgementState"] = "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED";
        if (account is not null)
        {
            sales[token]["externalAccountIdentifiers"] = new { obfuscatedExternalAccountId = account };
            sales[token].Remove("outOfAppPurchaseContext");
        }
        Acknowledged.Add((token, account));
        return new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("") };
    }

    private void VerifyAssertion(string form)
    {
        var fields = form.Split('&').Select(item => item.Split('=')).ToDictionary(item => item[0], item => Uri.UnescapeDataString(item[1].Replace('+', ' ')));
        Assert.Equal("urn:ietf:params:oauth:grant-type:jwt-bearer", fields["grant_type"]);
        var parts = fields["assertion"].Split('.');
        Assert.True(serviceKey.VerifyData(Encoding.ASCII.GetBytes($"{parts[0]}.{parts[1]}"), Base64Url.DecodeFromChars(parts[2]), HashAlgorithmName.SHA256,
            RSASignaturePadding.Pkcs1));
        var claims = JsonSerializer.Deserialize<JsonElement>(Base64Url.DecodeFromChars(parts[1]));
        Assert.Equal(("backend@example.iam.gserviceaccount.com", "https://www.googleapis.com/auth/androidpublisher", "https://oauth2.googleapis.com/token"),
            (claims.Text("iss"), claims.Text("scope"), claims.Text("aud")));
        Assert.InRange(claims.Integer("exp")!.Value - claims.Integer("iat")!.Value, 1, 3600);
    }

    private static HttpResponseMessage Json<T>(T value) => new(HttpStatusCode.OK) { Content = JsonContent.Create(value) };

    public void Dispose()
    {
        Gateway.Dispose();
        serviceKey.Dispose();
        pushKey.Dispose();
    }

    internal sealed class StoppedClock : TimeProvider
    {
        private DateTimeOffset now = DateTimeOffset.FromUnixTimeSeconds(DateTimeOffset.UtcNow.ToUnixTimeSeconds());
        public override DateTimeOffset GetUtcNow() => now;
        public void Advance(TimeSpan time) => now += time;
    }

    private sealed class Network(Func<HttpRequestMessage, Task<HttpResponseMessage>> answer) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) => answer(request);
    }
}
