using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using static ForeignLanguageLearner.Billing.AppleSignedDataVerifier;

namespace ForeignLanguageLearner.Billing;

public sealed record AppleServerCredentials(string PrivateKey, string KeyId, string IssuerId);

internal sealed class AppleServerApi(AppleApplication app, AppleServerCredentials credentials, HttpClient http, TimeProvider clock)
{
    public async Task<JsonElement> Status(string chainId, CancellationToken cancellation)
    {
        var host = app.Environment == "Sandbox" ? "api.storekit-sandbox.apple.com" : "api.storekit.apple.com";
        using var request = new HttpRequestMessage(HttpMethod.Get,
            $"https://{host}/inApps/v1/subscriptions/{Uri.EscapeDataString(chainId)}");
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", CreateToken());
        request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        deadline.CancelAfter(TimeSpan.FromSeconds(30));
        try
        {
            using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            response.EnsureSuccessStatusCode();
            var bytes = await CloudHttp.ReadBounded(response.Content, 1024 * 1024, deadline.Token);
            using var json = JsonDocument.Parse(bytes);
            if (json.RootElement.ValueKind != JsonValueKind.Object) throw new JsonException();
            return json.RootElement.Clone();
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested)
        {
            throw new BillingException("BILLING_TEMPORARILY_UNAVAILABLE", 503);
        }
        catch (Exception error) when (error is HttpRequestException or IOException or JsonException or InvalidDataException)
        {
            throw new BillingException("BILLING_TEMPORARILY_UNAVAILABLE", 503);
        }
    }

    private string CreateToken()
    {
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var header = Encode(JsonSerializer.SerializeToUtf8Bytes(new { alg = "ES256", kid = credentials.KeyId, typ = "JWT" }));
        var claims = Encode(JsonSerializer.SerializeToUtf8Bytes(new
        {
            iss = credentials.IssuerId, iat = now, exp = now + 300, aud = "appstoreconnect-v1", bid = app.BundleId,
        }));
        var token = $"{header}.{claims}";
        using var key = ECDsa.Create();
        key.ImportFromPem(credentials.PrivateKey);
        return token + "." + Encode(key.SignData(Encoding.ASCII.GetBytes(token), HashAlgorithmName.SHA256,
            DSASignatureFormat.IeeeP1363FixedFieldConcatenation));
    }
}
