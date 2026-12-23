using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using static ForeignLanguageLearner.AppStore.AppleSignedDataVerifier;

namespace ForeignLanguageLearner.AppStore;

/// <summary>An App Store Connect API key with the In-App Purchase role.</summary>
public sealed record AppleServerCredentials(string PrivateKey, string KeyId, string IssuerId);

internal sealed class AppleServerApi(AppleApplication app, AppleServerCredentials credentials, HttpClient http, TimeProvider clock)
{
    public async Task<AppleSubscriptionStatus> Status(PurchaseChain chain, CancellationToken cancellation)
    {
        var host = chain.Environment == AppleApplication.Sandbox ? "api.storekit-sandbox.apple.com" : "api.storekit.apple.com";
        using var request = new HttpRequestMessage(HttpMethod.Get,
            $"https://{host}/inApps/v1/subscriptions/{Uri.EscapeDataString(chain.Id)}");
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", CreateToken());
        request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        deadline.CancelAfter(TimeSpan.FromSeconds(10));
        try
        {
            using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            response.EnsureSuccessStatusCode();
            var bytes = await CloudHttp.ReadBounded(response.Content, 1024 * 1024, deadline.Token);
            return CloudJson.ReadObject<AppleSubscriptionStatus>(bytes) ?? throw new JsonException("The status response is not an object");
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested)
        {
            throw new AppStoreException("APPLE_STATUS_UNAVAILABLE", 503);
        }
        catch (Exception error) when (error is HttpRequestException or IOException or JsonException or InvalidDataException)
        {
            throw new AppStoreException("APPLE_STATUS_UNAVAILABLE", 503);
        }
    }

    private string CreateToken()
    {
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var header = Encode(JsonSerializer.SerializeToUtf8Bytes(new AppleApiTokenHeader { KeyId = credentials.KeyId }, CloudJsonOptions.Wire));
        var claims = Encode(JsonSerializer.SerializeToUtf8Bytes(new AppleApiTokenClaims
        {
            Issuer = credentials.IssuerId, IssuedAt = now, ExpiresAt = now + 300, BundleId = app.BundleId,
        }, CloudJsonOptions.Wire));
        var token = $"{header}.{claims}";
        using var key = ECDsa.Create();
        key.ImportFromPem(credentials.PrivateKey);
        return token + "." + Encode(key.SignData(Encoding.ASCII.GetBytes(token), HashAlgorithmName.SHA256,
            DSASignatureFormat.IeeeP1363FixedFieldConcatenation));
    }
}
