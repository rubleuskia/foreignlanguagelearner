using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.GooglePlay;

// Google payloads, as Google defines them. Fields are read without failing on an unexpected JSON type (such a field reads as null)
// because each one is validated afterwards with its own error code.

/// <summary><c>SubscriptionState</c> of the Google Play Developer API.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<SubscriptionState>))]
public enum SubscriptionState
{
    [JsonStringEnumMemberName("SUBSCRIPTION_STATE_UNSPECIFIED")] Unspecified,
    /// <summary>Bought, but not paid yet.</summary>
    [JsonStringEnumMemberName("SUBSCRIPTION_STATE_PENDING")] Pending,
    [JsonStringEnumMemberName("SUBSCRIPTION_STATE_ACTIVE")] Active,
    [JsonStringEnumMemberName("SUBSCRIPTION_STATE_PAUSED")] Paused,
    [JsonStringEnumMemberName("SUBSCRIPTION_STATE_IN_GRACE_PERIOD")] GracePeriod,
    [JsonStringEnumMemberName("SUBSCRIPTION_STATE_ON_HOLD")] OnHold,
    /// <summary>Renewal is off; the paid time still runs.</summary>
    [JsonStringEnumMemberName("SUBSCRIPTION_STATE_CANCELED")] Canceled,
    /// <summary>Ended, also by a revocation.</summary>
    [JsonStringEnumMemberName("SUBSCRIPTION_STATE_EXPIRED")] Expired,
    [JsonStringEnumMemberName("SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED")] PendingPurchaseCanceled,
}

/// <summary>SubscriptionPurchaseV2 (<c>purchases.subscriptionsv2.get</c>).</summary>
internal sealed record GoogleSubscriptionPurchase
{
    [JsonPropertyName("subscriptionState"), JsonConverter(typeof(LooseStringConverter))] public string? State { get; init; }
    [JsonPropertyName("acknowledgementState"), JsonConverter(typeof(LooseStringConverter))] public string? AcknowledgementState { get; init; }
    /// <summary>The purchase this one replaces after a change of plan or a new subscription before the old one ended.</summary>
    [JsonPropertyName("linkedPurchaseToken"), JsonConverter(typeof(LooseStringConverter))] public string? LinkedPurchaseToken { get; init; }
    [JsonPropertyName("lineItems"), JsonConverter(typeof(LooseListConverter<GoogleLineItem>))] public IReadOnlyList<GoogleLineItem?>? LineItems { get; init; }
    [JsonPropertyName("externalAccountIdentifiers"), JsonConverter(typeof(LooseObjectConverter<GoogleAccountIdentifiers>))]
    public GoogleAccountIdentifiers? Account { get; init; }
    /// <summary>Present until acknowledgement when an ended subscription was bought again in Google Play, outside the app.</summary>
    [JsonPropertyName("outOfAppPurchaseContext"), JsonConverter(typeof(LooseObjectConverter<GoogleOutOfAppPurchase>))]
    public GoogleOutOfAppPurchase? OutOfApp { get; init; }
}

internal sealed record GoogleLineItem
{
    [JsonPropertyName("productId"), JsonConverter(typeof(LooseStringConverter))] public string? ProductId { get; init; }
    /// <summary>RFC 3339; Google extends it during a grace period.</summary>
    [JsonPropertyName("expiryTime"), JsonConverter(typeof(LooseStringConverter))] public string? ExpiryTime { get; init; }
}

internal sealed record GoogleAccountIdentifiers
{
    [JsonPropertyName("obfuscatedExternalAccountId"), JsonConverter(typeof(LooseStringConverter))] public string? ObfuscatedAccountId { get; init; }
}

internal sealed record GoogleOutOfAppPurchase
{
    [JsonPropertyName("expiredExternalAccountIdentifiers"), JsonConverter(typeof(LooseObjectConverter<GoogleAccountIdentifiers>))]
    public GoogleAccountIdentifiers? ExpiredAccount { get; init; }
}

/// <summary>Body of <c>purchases.subscriptions.acknowledge</c>.</summary>
internal sealed record GoogleAcknowledgement
{
    /// <summary>Only for a subscription bought again outside the app: binds it to the account of the ended one.</summary>
    [JsonPropertyName("externalAccountIds"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public GoogleAcknowledgedAccount? Account { get; init; }
}

internal sealed record GoogleAcknowledgedAccount
{
    [JsonPropertyName("obfuscatedAccountId")] public required string ObfuscatedAccountId { get; init; }
}

internal sealed record GoogleAccessToken
{
    [JsonPropertyName("access_token"), JsonConverter(typeof(LooseStringConverter))] public string? Token { get; init; }
    /// <summary>Lifetime in seconds.</summary>
    [JsonPropertyName("expires_in"), JsonConverter(typeof(LooseInt64Converter))] public long? ExpiresIn { get; init; }
}

/// <summary>Protected header of a Google JWT.</summary>
internal sealed record GoogleJwtHeader
{
    [JsonPropertyName("alg"), JsonConverter(typeof(LooseStringConverter))] public string? Algorithm { get; init; }
    [JsonPropertyName("kid"), JsonConverter(typeof(LooseStringConverter))] public string? KeyId { get; init; }
    [JsonPropertyName("typ"), JsonConverter(typeof(LooseStringConverter))] public string? Type { get; init; }
}

/// <summary>Claims of our own request for an access token.</summary>
internal sealed record GoogleAssertionClaims
{
    [JsonPropertyName("iss")] public required string Issuer { get; init; }
    [JsonPropertyName("scope")] public required string Scope { get; init; }
    [JsonPropertyName("aud")] public required string Audience { get; init; }
    [JsonPropertyName("iat")] public required long IssuedAt { get; init; }
    [JsonPropertyName("exp")] public required long ExpiresAt { get; init; }
}

/// <summary>Claims of the OpenID Connect token Pub/Sub adds to a push.</summary>
internal sealed record GooglePushClaims
{
    [JsonPropertyName("iss"), JsonConverter(typeof(LooseStringConverter))] public string? Issuer { get; init; }
    [JsonPropertyName("aud"), JsonConverter(typeof(LooseStringConverter))] public string? Audience { get; init; }
    [JsonPropertyName("email"), JsonConverter(typeof(LooseStringConverter))] public string? Email { get; init; }
    [JsonPropertyName("email_verified")] public JsonScalar EmailVerified { get; init; }
    [JsonPropertyName("exp"), JsonConverter(typeof(LooseInt64Converter))] public long? ExpiresAt { get; init; }
    [JsonPropertyName("iat"), JsonConverter(typeof(LooseInt64Converter))] public long? IssuedAt { get; init; }
}

/// <summary>JSON Web Key Set with Google's current signing keys.</summary>
internal sealed record GoogleKeySet
{
    [JsonPropertyName("keys"), JsonConverter(typeof(LooseListConverter<GoogleKey>))] public IReadOnlyList<GoogleKey?>? Keys { get; init; }
}

internal sealed record GoogleKey
{
    [JsonPropertyName("kid"), JsonConverter(typeof(LooseStringConverter))] public string? Id { get; init; }
    [JsonPropertyName("kty"), JsonConverter(typeof(LooseStringConverter))] public string? Type { get; init; }
    [JsonPropertyName("n"), JsonConverter(typeof(LooseStringConverter))] public string? Modulus { get; init; }
    [JsonPropertyName("e"), JsonConverter(typeof(LooseStringConverter))] public string? Exponent { get; init; }
}

/// <summary>Body of a Pub/Sub push.</summary>
internal sealed record GooglePush
{
    [JsonPropertyName("message"), JsonConverter(typeof(LooseObjectConverter<GooglePushMessage>))] public GooglePushMessage? Message { get; init; }
}

internal sealed record GooglePushMessage
{
    /// <summary>Base64 of a <see cref="GoogleNotification"/>.</summary>
    [JsonPropertyName("data"), JsonConverter(typeof(LooseStringConverter))] public string? Data { get; init; }
}

/// <summary>Real-time developer notification. A test or one-time product notification has neither object below.</summary>
internal sealed record GoogleNotification
{
    [JsonPropertyName("packageName"), JsonConverter(typeof(LooseStringConverter))] public string? PackageName { get; init; }
    [JsonPropertyName("subscriptionNotification"), JsonConverter(typeof(LooseObjectConverter<GoogleNotifiedPurchase>))]
    public GoogleNotifiedPurchase? Subscription { get; init; }
    /// <summary>A refund or chargeback.</summary>
    [JsonPropertyName("voidedPurchaseNotification"), JsonConverter(typeof(LooseObjectConverter<GoogleNotifiedPurchase>))]
    public GoogleNotifiedPurchase? Voided { get; init; }
}

internal sealed record GoogleNotifiedPurchase
{
    [JsonPropertyName("purchaseToken"), JsonConverter(typeof(LooseStringConverter))] public string? PurchaseToken { get; init; }
}
