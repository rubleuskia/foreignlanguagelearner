using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Billing;

// Wire contracts of the billing service and its stored records. Property names and whether a null field is written or omitted are
// part of the contract with the iOS app, the maintenance queue, translation and alignment (which read the same tables) and existing
// DynamoDB items; change them only together.

/// <summary>State of a paid account (<c>state</c> attribute of the accounts table).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<AccountState>))]
public enum AccountState
{
    [JsonStringEnumMemberName("active")] Active,
    /// <summary>Sign in with Apple consent was revoked; sessions issued before <c>valid_after</c> are rejected.</summary>
    [JsonStringEnumMemberName("revoked")] Revoked,
    [JsonStringEnumMemberName("deleted")] Deleted,
}

/// <summary>App Store status of a subscription chain (<c>status</c> attribute and public field).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<SubscriptionStatus>))]
public enum SubscriptionStatus
{
    [JsonStringEnumMemberName("subscribed")] Subscribed,
    [JsonStringEnumMemberName("expired")] Expired,
    [JsonStringEnumMemberName("billing_retry")] BillingRetry,
    [JsonStringEnumMemberName("grace_period")] GracePeriod,
    [JsonStringEnumMemberName("revoked")] Revoked,
}

/// <summary>Processing state of a billing event.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<BillingEventState>))]
public enum BillingEventState
{
    [JsonStringEnumMemberName("pending")] Pending,
    [JsonStringEnumMemberName("processed")] Processed,
}

/// <summary>Kind of a billing event; App Store notifications carry no kind.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<BillingEventKind>))]
public enum BillingEventKind
{
    [JsonStringEnumMemberName("apple_identity")] AppleIdentity,
}

/// <summary>Type of a Sign in with Apple server-to-server notification.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<AppleIdentityEventType>))]
public enum AppleIdentityEventType
{
    [JsonStringEnumMemberName("consent-revoked")] ConsentRevoked,
    [JsonStringEnumMemberName("account-deleted")] AccountDeleted,
    [JsonStringEnumMemberName("email-enabled")] EmailEnabled,
    [JsonStringEnumMemberName("email-disabled")] EmailDisabled,
}

internal static class BillingStates
{
    public static bool GrantsAccess(this SubscriptionStatus status) => status is SubscriptionStatus.Subscribed or SubscriptionStatus.GracePeriod;

    /// <summary>The enum member whose wire name is <paramref name="name"/>.</summary>
    public static T Parse<T>(string name) where T : struct, Enum =>
        System.Text.Json.JsonSerializer.Deserialize<T>(System.Text.Json.JsonSerializer.Serialize(name));
}

#region HTTP

/// <summary><c>GET /v1/me</c>; null fields are written.</summary>
internal sealed record AccountResponse
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("user_id")] public required string UserId { get; init; }
    [JsonPropertyName("app_account_token")] public required string? AppAccountToken { get; init; }
    [JsonPropertyName("apple_subject")] public required string? AppleSubject { get; init; }
}

/// <summary>
/// Entitlements (<c>GET /v1/me/entitlements</c>, purchase sync). Null fields are written: <c>access_expires_at</c> without fresh
/// access and <c>allowance</c> when no cloud policy is configured.
/// </summary>
public sealed record EntitlementView
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    /// <summary><c>active</c>, <c>reconciliation_required</c> (access that needs a fresh verification) or <c>inactive</c>.</summary>
    [JsonPropertyName("subscription_access")] public required string SubscriptionAccess { get; init; }
    [JsonPropertyName("access_expires_at")] public required long? AccessExpiresAt { get; init; }
    [JsonPropertyName("subscriptions")] public required IReadOnlyList<EntitlementSubscription> Subscriptions { get; init; }
    [JsonPropertyName("features")] public required EntitlementFeatures Features { get; init; }
    [JsonPropertyName("allowance")] public EntitlementAllowances? Allowance { get; init; }
    [JsonPropertyName("policy_version")] public required string PolicyVersion { get; init; }
}

public sealed record EntitlementSubscription
{
    [JsonPropertyName("product_id")] public required string ProductId { get; init; }
    [JsonPropertyName("status")] public required SubscriptionStatus Status { get; init; }
    [JsonPropertyName("access_expires_at")] public required long AccessExpiresAt { get; init; }
    [JsonPropertyName("verified_at")] public required long VerifiedAt { get; init; }
}

public sealed record EntitlementFeatures
{
    [JsonPropertyName("context_analysis")] public required bool ContextAnalysis { get; init; }
    [JsonPropertyName("word_explanation")] public required bool WordExplanation { get; init; }
    [JsonPropertyName("alignment")] public required bool Alignment { get; init; }
}

public sealed record EntitlementAllowances
{
    [JsonPropertyName("translations")] public required EntitlementAllowance Translations { get; init; }
    [JsonPropertyName("alignments")] public required EntitlementAllowance Alignments { get; init; }
}

public sealed record EntitlementAllowance
{
    [JsonPropertyName("limit")] public required long Limit { get; init; }
    [JsonPropertyName("used")] public required long Used { get; init; }
    [JsonPropertyName("remaining")] public required long Remaining { get; init; }
    [JsonPropertyName("reset_at")] public required long ResetAt { get; init; }
}

/// <summary><c>GET /v1/products</c>.</summary>
internal sealed record ProductsResponse
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("products")] public required IReadOnlyList<ProductOffer> Products { get; init; }
    [JsonPropertyName("purchases_enabled")] public required bool PurchasesEnabled { get; init; }
}

internal sealed record ProductOffer
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("translations")] public required int Translations { get; init; }
    [JsonPropertyName("alignments")] public required int Alignments { get; init; }
}

/// <summary>Response of the App Store and Sign in with Apple webhooks.</summary>
internal sealed record AcceptedResponse
{
    [JsonPropertyName("accepted")] public bool Accepted { get; init; } = true;
}

/// <summary><c>POST /v1/me/delete</c>.</summary>
internal sealed record DeleteAccountResponse
{
    [JsonPropertyName("deleted")] public bool Deleted { get; init; } = true;
    [JsonPropertyName("subscription_cancelled")] public bool SubscriptionCancelled { get; init; }
    /// <summary><c>revoked</c>, or <c>manual_required</c> when the user must revoke the Apple sign-in themselves.</summary>
    [JsonPropertyName("apple_revocation")] public required string AppleRevocation { get; init; }
    [JsonPropertyName("manage_subscription_url")] public string ManageSubscriptionUrl { get; init; } = "https://apps.apple.com/account/subscriptions";
}

#endregion

#region Queue and secrets

/// <summary>
/// Maintenance queue message: <c>event</c> and <c>chain</c> carry an <c>id</c>; the <c>events</c> and <c>subscriptions</c> sweeps
/// carry an optional DynamoDB JSON scan <c>cursor</c>.
/// </summary>
internal sealed record BillingMaintenanceTask
{
    [JsonPropertyName("kind"), JsonConverter(typeof(LooseStringConverter))] public string? Kind { get; init; }
    [JsonPropertyName("id"), JsonConverter(typeof(LooseStringConverter)), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Id { get; init; }
    [JsonPropertyName("cursor"), JsonConverter(typeof(LooseObjectConverter<BillingSweepCursor>)), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public BillingSweepCursor? Cursor { get; init; }
}

/// <summary>Scan position: <c>{"event_id":{"S":...}}</c> or <c>{"chain_key":{"S":...}}</c>.</summary>
internal sealed record BillingSweepCursor
{
    [JsonPropertyName("event_id"), JsonConverter(typeof(LooseObjectConverter<DynamoStreamValue>)), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public DynamoStreamValue? EventId { get; init; }
    [JsonPropertyName("chain_key"), JsonConverter(typeof(LooseObjectConverter<DynamoStreamValue>)), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public DynamoStreamValue? ChainKey { get; init; }
}

/// <summary>Credentials secret of the App Store Server API or of Sign in with Apple (which has only <c>private_key</c>).</summary>
internal sealed record AppleSecret
{
    [JsonPropertyName("private_key"), JsonConverter(typeof(LooseStringConverter))] public string? PrivateKey { get; init; }
    [JsonPropertyName("key_id"), JsonConverter(typeof(LooseStringConverter))] public string? KeyId { get; init; }
    [JsonPropertyName("issuer_id"), JsonConverter(typeof(LooseStringConverter))] public string? IssuerId { get; init; }
}

#endregion

#region Stored records

/// <summary>Paid account, key <c>user_id</c>, in the accounts table. Created with the first three attributes.</summary>
internal sealed record AccountRecord
{
    [JsonPropertyName("user_id"), JsonRequired] public required string UserId { get; init; }
    [JsonPropertyName("state"), JsonRequired] public required AccountState State { get; init; }
    [JsonPropertyName("app_account_token")] public string? AppAccountToken { get; init; }
    /// <summary>String set of the subscription chains bought by this account.</summary>
    [JsonPropertyName("chain_ids")] public IReadOnlyList<string>? ChainIds { get; init; }
    [JsonPropertyName("apple_subject")] public string? AppleSubject { get; init; }
    [JsonPropertyName("cognito_username")] public string? CognitoUsername { get; init; }
    [JsonPropertyName("last_auth_time")] public long? LastAuthTime { get; init; }
    /// <summary>Sessions authenticated at or before this time are rejected.</summary>
    [JsonPropertyName("valid_after")] public long? ValidAfter { get; init; }
    [JsonPropertyName("deleted_at")] public long? DeletedAt { get; init; }
}

/// <summary>An account key as projected by the <c>AppleSubject</c> index.</summary>
internal sealed record AccountKey
{
    [JsonPropertyName("user_id")] public string? UserId { get; init; }
}

/// <summary>Verified subscription chain, key <c>chain_key</c> = <c>{environment}#{chain_id}</c>, in the subscriptions table.</summary>
internal sealed record SubscriptionRecord
{
    [JsonPropertyName("chain_key")] public required string ChainKey { get; init; }
    [JsonPropertyName("chain_id"), JsonRequired] public required string ChainId { get; init; }
    [JsonPropertyName("transaction_id"), JsonRequired] public required string TransactionId { get; init; }
    [JsonPropertyName("user_id"), JsonRequired] public required string UserId { get; init; }
    [JsonPropertyName("revision")] public long Revision { get; init; }
    [JsonPropertyName("product_id"), JsonRequired] public required string ProductId { get; init; }
    [JsonPropertyName("app_account_token"), JsonRequired] public required string AppAccountToken { get; init; }
    [JsonPropertyName("status"), JsonRequired] public required SubscriptionStatus Status { get; init; }
    [JsonPropertyName("access_expires_at")] public long AccessExpiresAt { get; init; }
    [JsonPropertyName("verified_at")] public long VerifiedAt { get; init; }
}

/// <summary>
/// Billing event, key <c>event_id</c>, in the events table: an App Store notification (<c>chain_id</c>, stored as NULL for a test
/// notification) or a Sign in with Apple notification (<c>kind</c> <c>apple_identity</c> with the identity fields).
/// </summary>
internal sealed record BillingEventRecord
{
    [JsonPropertyName("event_id"), JsonRequired] public required string EventId { get; init; }
    [JsonPropertyName("state"), JsonRequired] public required BillingEventState State { get; init; }
    [JsonPropertyName("received_at")] public long ReceivedAt { get; init; }
    [JsonPropertyName("delete_after")] public long? DeleteAfter { get; init; }
    [JsonPropertyName("processed_at")] public long? ProcessedAt { get; init; }
    [JsonPropertyName("kind")] public BillingEventKind? Kind { get; init; }
    [JsonPropertyName("chain_id")] public string? ChainId { get; init; }
    [JsonPropertyName("identity_subject")] public string? IdentitySubject { get; init; }
    [JsonPropertyName("identity_type")] public AppleIdentityEventType? IdentityType { get; init; }
    [JsonPropertyName("occurred_at")] public long OccurredAt { get; init; }
}

/// <summary>A new App Store notification event; <c>chain_id</c> is written even when unknown.</summary>
internal sealed record StoreEventRecord
{
    [JsonPropertyName("event_id")] public required string EventId { get; init; }
    [JsonPropertyName("state")] public BillingEventState State { get; init; } = BillingEventState.Pending;
    [JsonPropertyName("received_at")] public required long ReceivedAt { get; init; }
    [JsonPropertyName("delete_after")] public required long DeleteAfter { get; init; }
    [JsonPropertyName("chain_id"), JsonIgnore(Condition = JsonIgnoreCondition.Never)] public required string? ChainId { get; init; }
}

/// <summary>A new Sign in with Apple notification event.</summary>
internal sealed record IdentityEventRecord
{
    [JsonPropertyName("event_id")] public required string EventId { get; init; }
    [JsonPropertyName("state")] public BillingEventState State { get; init; } = BillingEventState.Pending;
    [JsonPropertyName("received_at")] public required long ReceivedAt { get; init; }
    [JsonPropertyName("delete_after")] public required long DeleteAfter { get; init; }
    [JsonPropertyName("kind")] public BillingEventKind Kind { get; init; } = BillingEventKind.AppleIdentity;
    [JsonPropertyName("identity_subject")] public required string IdentitySubject { get; init; }
    [JsonPropertyName("identity_type")] public required AppleIdentityEventType IdentityType { get; init; }
    [JsonPropertyName("occurred_at")] public required long OccurredAt { get; init; }
}

/// <summary>The subscription attributes read by the reconciliation sweep.</summary>
internal sealed record SubscriptionSweepItem
{
    [JsonPropertyName("chain_id")] public string? ChainId { get; init; }
    [JsonPropertyName("verified_at")] public long VerifiedAt { get; init; }
}

/// <summary>The event attributes read by the retention sweep.</summary>
internal sealed record EventSweepItem
{
    [JsonPropertyName("event_id")] public string? EventId { get; init; }
    [JsonPropertyName("state")] public BillingEventState? State { get; init; }
    [JsonPropertyName("received_at")] public long ReceivedAt { get; init; }
    [JsonPropertyName("delete_after")] public long? DeleteAfter { get; init; }
}

/// <summary>A usage counter of the shared usage table.</summary>
internal sealed record UsageCounter
{
    [JsonPropertyName("value")] public long Value { get; init; }
}

#endregion
