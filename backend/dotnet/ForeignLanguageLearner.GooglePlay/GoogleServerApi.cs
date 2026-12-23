using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;

namespace ForeignLanguageLearner.GooglePlay;

/// <summary>A Google Cloud service account that Play Console allows to read and acknowledge the app's subscriptions.</summary>
public sealed record GoogleServiceAccount(string Email, string PrivateKey);

/// <summary>The Google Play Developer API.</summary>
internal sealed class GoogleServerApi(GooglePlayApplication app, GoogleServiceAccount account, HttpClient http, TimeProvider clock)
{
    private const string TokenUrl = "https://oauth2.googleapis.com/token";
    private const string Scope = "https://www.googleapis.com/auth/androidpublisher";
    private (string Token, DateTimeOffset RefreshAt)? access;

    private string Purchases => $"https://androidpublisher.googleapis.com/androidpublisher/v3/applications/{Uri.EscapeDataString(app.PackageName)}/purchases";

    public async Task<GoogleSubscriptionPurchase> Subscription(string purchaseToken, CancellationToken cancellation)
    {
        var authorization = await Authorize(cancellation);
        return await GoogleHttp.Send(http, () => Request(HttpMethod.Get, $"{Purchases}/subscriptionsv2/tokens/{Uri.EscapeDataString(purchaseToken)}", authorization),
            async (response, token) =>
            {
                // A made-up token, a purchase of another app, or one Google forgot 60 days after it ended.
                if (response.StatusCode is HttpStatusCode.BadRequest or HttpStatusCode.NotFound or HttpStatusCode.Gone)
                    throw new GooglePlayException("INVALID_GOOGLE_PURCHASE");
                response.EnsureSuccessStatusCode();
                return await GoogleHttp.Read<GoogleSubscriptionPurchase>(response, token);
            }, cancellation);
    }

    public async Task Acknowledge(string productId, string purchaseToken, string? resubscribedAccount, CancellationToken cancellation)
    {
        var authorization = await Authorize(cancellation);
        var body = new GoogleAcknowledgement
        {
            Account = resubscribedAccount is null ? null : new GoogleAcknowledgedAccount { ObfuscatedAccountId = resubscribedAccount },
        };
        await GoogleHttp.Send(http, () =>
        {
            var request = Request(HttpMethod.Post,
                $"{Purchases}/subscriptions/{Uri.EscapeDataString(productId)}/tokens/{Uri.EscapeDataString(purchaseToken)}:acknowledge", authorization);
            request.Content = JsonContent.Create(body, options: CloudJsonOptions.Wire);
            return request;
        }, (response, _) => Task.FromResult(response.EnsureSuccessStatusCode().StatusCode), cancellation);
    }

    private static HttpRequestMessage Request(HttpMethod method, string url, AuthenticationHeaderValue authorization) =>
        new(method, url) { Headers = { Authorization = authorization, Accept = { new MediaTypeWithQualityHeaderValue("application/json") } } };

    private async Task<AuthenticationHeaderValue> Authorize(CancellationToken cancellation)
    {
        var now = clock.GetUtcNow();
        if (access is not { } current || now >= current.RefreshAt)
        {
            var assertion = GoogleJwt.Sign(new GoogleAssertionClaims
            {
                Issuer = account.Email, Scope = Scope, Audience = TokenUrl, IssuedAt = now.ToUnixTimeSeconds(), ExpiresAt = now.AddMinutes(30).ToUnixTimeSeconds(),
            }, account.PrivateKey);
            access = current = await GoogleHttp.Send(http, () => new HttpRequestMessage(HttpMethod.Post, TokenUrl)
            {
                Content = new FormUrlEncodedContent([
                    KeyValuePair.Create("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer"), KeyValuePair.Create("assertion", assertion)]),
            }, async (response, token) =>
            {
                response.EnsureSuccessStatusCode();
                var answer = await GoogleHttp.Read<GoogleAccessToken>(response, token);
                if (answer is not { Token: { Length: > 0 } value, ExpiresIn: > 0 and var seconds }) throw GooglePlayException.Unavailable();
                return (value, now.AddSeconds(Math.Max(0, seconds - 300)));
            }, cancellation);
        }
        return new AuthenticationHeaderValue("Bearer", current.Token);
    }
}
