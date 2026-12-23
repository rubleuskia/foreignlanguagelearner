using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.AppStore;

// App Store payloads, as Apple defines them. Fields are read without failing on an unexpected JSON type (such a field reads as
// null) because each one is validated afterwards with its own error code.

/// <summary>Protected header of an App Store JWS.</summary>
internal sealed record AppleJwsHeader
{
    [JsonPropertyName("alg"), JsonConverter(typeof(LooseStringConverter))] public string? Algorithm { get; init; }
    [JsonPropertyName("x5c"), JsonConverter(typeof(LooseStringListConverter))] public IReadOnlyList<string?>? CertificateChain { get; init; }
    /// <summary>Present when the signer requires extensions this verifier does not implement.</summary>
    [JsonPropertyName("crit")] public JsonScalar Critical { get; init; }
    /// <summary>Present for an unencoded payload (RFC 7797), which is not supported.</summary>
    [JsonPropertyName("b64")] public JsonScalar UnencodedPayload { get; init; }
}

/// <summary>Registered JWT times of a signed payload, validated when present.</summary>
public abstract record AppleSignedPayload
{
    [JsonPropertyName("exp")] public JsonScalar ExpiresAt { get; init; }
    [JsonPropertyName("nbf")] public JsonScalar NotBefore { get; init; }
    [JsonPropertyName("iat")] public JsonScalar IssuedAt { get; init; }
}

/// <summary>JWSTransactionDecodedPayload. Dates are in milliseconds.</summary>
public sealed record AppleTransaction : AppleSignedPayload
{
    [JsonPropertyName("environment"), JsonConverter(typeof(LooseStringConverter))] public string? Environment { get; init; }
    [JsonPropertyName("bundleId"), JsonConverter(typeof(LooseStringConverter))] public string? BundleId { get; init; }
    [JsonPropertyName("productId"), JsonConverter(typeof(LooseStringConverter))] public string? ProductId { get; init; }
    [JsonPropertyName("type"), JsonConverter(typeof(LooseStringConverter))] public string? Type { get; init; }
    [JsonPropertyName("inAppOwnershipType"), JsonConverter(typeof(LooseStringConverter))] public string? InAppOwnershipType { get; init; }
    [JsonPropertyName("originalTransactionId"), JsonConverter(typeof(LooseStringConverter))] public string? OriginalTransactionId { get; init; }
    [JsonPropertyName("transactionId"), JsonConverter(typeof(LooseStringConverter))] public string? TransactionId { get; init; }
    [JsonPropertyName("appAccountToken"), JsonConverter(typeof(LooseStringConverter))] public string? AppAccountToken { get; init; }
    [JsonPropertyName("expiresDate"), JsonConverter(typeof(LooseInt64Converter))] public long? ExpiresDate { get; init; }
    /// <summary>Absent or <c>null</c> unless the purchase was refunded or revoked.</summary>
    [JsonPropertyName("revocationDate")] public JsonScalar RevocationDate { get; init; }
}

/// <summary>JWSRenewalInfoDecodedPayload. Dates are in milliseconds.</summary>
public sealed record AppleRenewal : AppleSignedPayload
{
    [JsonPropertyName("environment"), JsonConverter(typeof(LooseStringConverter))] public string? Environment { get; init; }
    [JsonPropertyName("originalTransactionId"), JsonConverter(typeof(LooseStringConverter))] public string? OriginalTransactionId { get; init; }
    [JsonPropertyName("productId"), JsonConverter(typeof(LooseStringConverter))] public string? ProductId { get; init; }
    [JsonPropertyName("gracePeriodExpiresDate"), JsonConverter(typeof(LooseInt64Converter))] public long? GracePeriodExpiresDate { get; init; }
}

/// <summary>App Store Server Notifications V2 responseBodyV2DecodedPayload.</summary>
public sealed record AppleNotification : AppleSignedPayload
{
    [JsonPropertyName("notificationUUID"), JsonConverter(typeof(LooseStringConverter))] public string? NotificationUuid { get; init; }
    [JsonPropertyName("notificationType"), JsonConverter(typeof(LooseStringConverter))] public string? NotificationType { get; init; }
    /// <summary>One of <c>data</c>, <c>summary</c>, <c>externalPurchaseToken</c> or <c>appData</c> identifies the app.</summary>
    [JsonPropertyName("data"), JsonConverter(typeof(LooseObjectConverter<AppleNotificationApp>))] public AppleNotificationApp? Data { get; init; }
    [JsonPropertyName("summary"), JsonConverter(typeof(LooseObjectConverter<AppleNotificationApp>))] public AppleNotificationApp? Summary { get; init; }
    [JsonPropertyName("externalPurchaseToken"), JsonConverter(typeof(LooseObjectConverter<AppleNotificationApp>))]
    public AppleNotificationApp? ExternalPurchaseToken { get; init; }
    [JsonPropertyName("appData"), JsonConverter(typeof(LooseObjectConverter<AppleNotificationApp>))] public AppleNotificationApp? AppData { get; init; }
}

/// <summary>The app-identifying object of a notification, and in <c>data</c> the signed transaction.</summary>
public sealed record AppleNotificationApp
{
    [JsonPropertyName("environment"), JsonConverter(typeof(LooseStringConverter))] public string? Environment { get; init; }
    [JsonPropertyName("bundleId"), JsonConverter(typeof(LooseStringConverter))] public string? BundleId { get; init; }
    [JsonPropertyName("appAppleId"), JsonConverter(typeof(LooseInt64Converter))] public long? AppAppleId { get; init; }
    /// <summary>External purchase token ID; a sandbox token starts with <c>SANDBOX</c>.</summary>
    [JsonPropertyName("externalPurchaseId"), JsonConverter(typeof(LooseStringConverter))] public string? ExternalPurchaseId { get; init; }
    [JsonPropertyName("signedTransactionInfo"), JsonConverter(typeof(LooseStringConverter))] public string? SignedTransactionInfo { get; init; }
}

/// <summary>App Store Server API StatusResponse (<c>GET /inApps/v1/subscriptions/{transactionId}</c>).</summary>
internal sealed record AppleSubscriptionStatus
{
    [JsonPropertyName("environment"), JsonConverter(typeof(LooseStringConverter))] public string? Environment { get; init; }
    [JsonPropertyName("bundleId"), JsonConverter(typeof(LooseStringConverter))] public string? BundleId { get; init; }
    [JsonPropertyName("data"), JsonConverter(typeof(LooseListConverter<AppleSubscriptionGroup>))] public IReadOnlyList<AppleSubscriptionGroup?>? Data { get; init; }
}

internal sealed record AppleSubscriptionGroup
{
    [JsonPropertyName("lastTransactions"), JsonConverter(typeof(LooseListConverter<AppleLastTransaction>))]
    public IReadOnlyList<AppleLastTransaction?>? LastTransactions { get; init; }
}

internal sealed record AppleLastTransaction
{
    [JsonPropertyName("originalTransactionId"), JsonConverter(typeof(LooseStringConverter))] public string? OriginalTransactionId { get; init; }
    /// <summary>1 active, 2 expired, 3 billing retry, 4 grace period, 5 revoked.</summary>
    [JsonPropertyName("status"), JsonConverter(typeof(LooseInt64Converter))] public long? Status { get; init; }
    [JsonPropertyName("signedTransactionInfo"), JsonConverter(typeof(LooseStringConverter))] public string? SignedTransactionInfo { get; init; }
    [JsonPropertyName("signedRenewalInfo"), JsonConverter(typeof(LooseStringConverter))] public string? SignedRenewalInfo { get; init; }
}

/// <summary>Header of an App Store Server API token.</summary>
internal sealed record AppleApiTokenHeader
{
    [JsonPropertyName("alg")] public string Algorithm { get; init; } = "ES256";
    [JsonPropertyName("kid")] public required string KeyId { get; init; }
    [JsonPropertyName("typ")] public string Type { get; init; } = "JWT";
}

/// <summary>Claims of an App Store Server API token.</summary>
internal sealed record AppleApiTokenClaims
{
    [JsonPropertyName("iss")] public required string Issuer { get; init; }
    [JsonPropertyName("iat")] public required long IssuedAt { get; init; }
    [JsonPropertyName("exp")] public required long ExpiresAt { get; init; }
    [JsonPropertyName("aud")] public string Audience { get; init; } = "appstoreconnect-v1";
    [JsonPropertyName("bid")] public required string BundleId { get; init; }
}
