using System.Globalization;
using System.Text;
using System.Text.Json.Serialization;
using Amazon.SecretsManager;
using Amazon.SecretsManager.Model;
using ForeignLanguageLearner.AppStore;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.GooglePlay;
using static ForeignLanguageLearner.PrivateCloud.OperatorFunctions;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// The configured App Store and Google Play, kept for the life of the Lambda container. Each sells only when its secret
/// (<c>APPLE_API_SECRET_ARN</c>, <c>GOOGLE_SERVICE_ACCOUNT_SECRET_ARN</c>) is set; without it that store offers nothing and its purchase routes
/// answer <c>503 PURCHASES_UNAVAILABLE</c>. There is deliberately no setting
/// that accepts unsigned or locally signed purchases.
/// </summary>
internal static class PremiumSales
{
    private static AppleGateway? appStore;
    private static GooglePlayGateway? googlePlay;

    private static string? AppleSecretArn => Optional("APPLE_API_SECRET_ARN");
    private static string? GoogleSecretArn => Optional("GOOGLE_SERVICE_ACCOUNT_SECRET_ARN");

    public static PurchaseOffer? AppStoreOffer(string person) => AppleSecretArn is null ? null
        : new PurchaseOffer { AppAccountToken = PurchaseAccount.Token(person), Products = List("APPLE_PRODUCTS") };

    public static GooglePurchaseOffer? GooglePlayOffer(string person) => GoogleSecretArn is null ? null
        : new GooglePurchaseOffer { AccountId = PurchaseAccount.Token(person), Products = List("GOOGLE_PRODUCTS") };

    public static async Task<GooglePurchases> OpenGooglePlay(IAmazonSecretsManager secrets, CancellationToken cancellation) =>
        new(googlePlay ??= await ConnectGooglePlay(secrets, cancellation), Allowances().Premium, Clock);

    public static async Task<Purchases> OpenAppStore(IAmazonSecretsManager secrets, CancellationToken cancellation) =>
        new(appStore ??= await ConnectAppStore(secrets, cancellation), Allowances().Premium, Clock);

    private static async Task<AppleGateway> ConnectAppStore(IAmazonSecretsManager secrets, CancellationToken cancellation)
    {
        var secret = await Secret<AppleApiSecret>(secrets, AppleSecretArn, cancellation);
        var app = new AppleApplication(List("APPLE_ENVIRONMENTS"), Required("APPLE_BUNDLE_ID"),
            long.TryParse(Environment.GetEnvironmentVariable("APPLE_APP_ID"), NumberStyles.None, CultureInfo.InvariantCulture, out var id) ? id : null);
        return new AppleGateway(app, List("APPLE_PRODUCTS"), new AppleServerCredentials(secret.PrivateKey, secret.KeyId, secret.IssuerId),
            AppleTrustRoots.Load(), CloudHttp.CreateClient(), Clock);
    }

    private static async Task<GooglePlayGateway> ConnectGooglePlay(IAmazonSecretsManager secrets, CancellationToken cancellation)
    {
        var secret = await Secret<GoogleServiceAccountSecret>(secrets, GoogleSecretArn, cancellation);
        var app = new GooglePlayApplication
        {
            PackageName = Required("GOOGLE_PACKAGE_NAME"), Products = List("GOOGLE_PRODUCTS"), PushServiceAccount = Required("GOOGLE_PUSH_SERVICE_ACCOUNT"),
        };
        return new GooglePlayGateway(app, new GoogleServiceAccount(secret.Email, secret.PrivateKey), CloudHttp.CreateClient(), Clock);
    }

    private static async Task<T> Secret<T>(IAmazonSecretsManager secrets, string? arn, CancellationToken cancellation) where T : class
    {
        if (arn is null) throw new CloudException("PURCHASES_UNAVAILABLE", 503);
        var value = await secrets.GetSecretValueAsync(new GetSecretValueRequest { SecretId = arn }, cancellation);
        return CloudJson.ReadObject<T>(Encoding.UTF8.GetBytes(value.SecretString)) ?? throw new InvalidDataException("Invalid store credential");
    }

    private static string? Optional(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value ? value : null;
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

/// <summary>The Google Cloud service account secret: the key file as Google issues it, whose other fields are not read.</summary>
internal sealed record GoogleServiceAccountSecret
{
    [JsonPropertyName("client_email"), JsonRequired] public required string Email { get; init; }
    /// <summary>PKCS #8 as PEM text.</summary>
    [JsonPropertyName("private_key"), JsonRequired] public required string PrivateKey { get; init; }
}
