using System.Globalization;
using System.Text;
using System.Text.Json.Serialization;
using Amazon.SecretsManager;
using Amazon.SecretsManager.Model;
using ForeignLanguageLearner.AppStore;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.PrivateCloud.OperatorFunctions;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// The configured App Store, kept for the life of the Lambda container. Purchases are on sale only when <c>APPLE_API_SECRET_ARN</c> is
/// set; without it nothing is offered and both purchase routes answer <c>503 PURCHASES_UNAVAILABLE</c>. There is deliberately no setting
/// that accepts unsigned or locally signed purchases.
/// </summary>
internal static class PremiumSales
{
    private static AppleGateway? store;

    private static string? SecretArn => Environment.GetEnvironmentVariable("APPLE_API_SECRET_ARN") is { Length: > 0 } arn ? arn : null;

    public static PurchaseOffer? Offer(string person) => SecretArn is null ? null
        : new PurchaseOffer { AppAccountToken = Purchases.AccountToken(person), Products = List("APPLE_PRODUCTS") };

    public static async Task<Purchases> Open(IAmazonSecretsManager secrets, CancellationToken cancellation) =>
        new(store ??= await Connect(secrets, cancellation), Allowances().Premium, Clock);

    private static async Task<AppleGateway> Connect(IAmazonSecretsManager secrets, CancellationToken cancellation)
    {
        var arn = SecretArn ?? throw new CloudException("PURCHASES_UNAVAILABLE", 503);
        var value = await secrets.GetSecretValueAsync(new GetSecretValueRequest { SecretId = arn }, cancellation);
        var secret = CloudJson.ReadObject<AppleApiSecret>(Encoding.UTF8.GetBytes(value.SecretString)) ?? throw new InvalidDataException("Invalid Apple credential");
        var app = new AppleApplication(List("APPLE_ENVIRONMENTS"), Required("APPLE_BUNDLE_ID"),
            long.TryParse(Environment.GetEnvironmentVariable("APPLE_APP_ID"), NumberStyles.None, CultureInfo.InvariantCulture, out var id) ? id : null);
        return new AppleGateway(app, List("APPLE_PRODUCTS"), new AppleServerCredentials(secret.PrivateKey, secret.KeyId, secret.IssuerId),
            AppleTrustRoots.Load(), CloudHttp.CreateClient(), Clock);
    }

    private static string[] List(string name) => Required(name).Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
}

/// <summary>The App Store Connect API key secret.</summary>
internal sealed record AppleApiSecret
{
    /// <summary>The <c>.p8</c> file as PEM text.</summary>
    [JsonPropertyName("private_key"), JsonRequired] public required string PrivateKey { get; init; }
    [JsonPropertyName("key_id"), JsonRequired] public required string KeyId { get; init; }
    [JsonPropertyName("issuer_id"), JsonRequired] public required string IssuerId { get; init; }
}
