using System.Globalization;
using System.Text.Json.Serialization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>Where a Premium period comes from.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<EntitlementSource>))]
internal enum EntitlementSource
{
    [JsonStringEnumMemberName("apple")] Apple,
    [JsonStringEnumMemberName("google")] Google,
    /// <summary>Given by the owner without a purchase.</summary>
    [JsonStringEnumMemberName("grant")] Grant,
}

/// <summary>Premium from one subscription or grant.</summary>
internal sealed record PremiumPeriod
{
    [JsonPropertyName("source"), JsonRequired] public required EntitlementSource Source { get; init; }
    /// <summary>The subscription (App Store: <c>{environment}:{original transaction id}</c>, Google Play: <c>google:{hash of the purchase
    /// token}</c>) or the name of the grant.</summary>
    [JsonPropertyName("id"), JsonRequired] public required string Id { get; init; }
    /// <summary>Unix seconds until which this period gives Premium. An ended or refunded subscription is a past time.</summary>
    [JsonPropertyName("expires_at"), JsonRequired] public required long ExpiresAt { get; init; }
    /// <summary>Unix milliseconds when the source was asked. An older answer never replaces a newer one.</summary>
    [JsonPropertyName("verified_at_ms"), JsonRequired] public required long VerifiedAtMs { get; init; }
    [JsonPropertyName("product_id")] public string? ProductId { get; init; }

    public bool Same(PremiumPeriod other) => Source == other.Source && Id == other.Id;
}

/// <summary>Premium of one person, <c>id=entitlement:{person key}</c> in the account table, without a TTL. Periods are kept apart, so a
/// refund of one subscription does not end another one or a grant.</summary>
internal sealed record PremiumEntitlement
{
    [JsonPropertyName("revision"), JsonRequired] public required long Revision { get; init; }
    [JsonPropertyName("periods"), JsonRequired] public required IReadOnlyList<PremiumPeriod> Periods { get; init; }

    /// <summary>The end of Premium, or <c>null</c> when it is not active.</summary>
    public long? ActiveUntil(long now) => Periods.Where(period => period.ExpiresAt > now).Select(period => (long?)period.ExpiresAt).Max();
}

/// <summary>The person a subscription belongs to, <c>id=purchase:{subscription id}</c>: store notifications name only the
/// subscription.</summary>
internal sealed record PurchaseOwner
{
    [JsonPropertyName("person"), JsonRequired] public required string Person { get; init; }
}

/// <summary>Premium entitlements and the owners of subscriptions in the account table, keyed by the person
/// (<see cref="AccountAccess.TrialKey"/>), so a recreated account keeps its subscription.</summary>
internal sealed class PremiumEntitlements(IAmazonDynamoDB client, string table, TimeProvider clock)
{
    private const int MaximumPeriods = 20;
    private const int Attempts = 5;

    /// <summary>Unix seconds until which the person has Premium, or <c>null</c> without it.</summary>
    public async Task<long?> ActiveUntil(string person, CancellationToken cancellation) =>
        (await Read<PremiumEntitlement>(EntitlementId(person), cancellation))?.ActiveUntil(clock.GetUtcNow().ToUnixTimeSeconds());

    /// <summary>Records what a source says now, replacing its earlier answer.</summary>
    public Task Apply(string person, PremiumPeriod period, CancellationToken cancellation) => Change(person, periods =>
    {
        if (periods.Any(item => item.Same(period) && item.VerifiedAtMs > period.VerifiedAtMs)) return null;
        // Only long-finished periods can be dropped: a person has very few active ones.
        return [.. periods.Where(item => !item.Same(period)).Append(period).OrderByDescending(item => item.ExpiresAt).Take(MaximumPeriods)];
    }, cancellation);

    /// <summary>Takes away a subscription that now belongs to another person.</summary>
    public Task Remove(string person, EntitlementSource source, string id, CancellationToken cancellation) => Change(person, periods =>
        periods.Any(item => item.Source == source && item.Id == id)
            ? [.. periods.Where(item => item.Source != source || item.Id != id)] : null, cancellation);

    public async Task<string?> Owner(string subscription, CancellationToken cancellation) =>
        (await Read<PurchaseOwner>(OwnerId(subscription), cancellation))?.Person;

    /// <summary>Records whose subscription it is, taking it away from its earlier owner; whether nobody had it before.</summary>
    public async Task<bool> Assign(EntitlementSource source, string subscription, string person, CancellationToken cancellation)
    {
        if (await Owner(subscription, cancellation) is null)
        {
            try
            {
                await SetOwner(subscription, person, "attribute_not_exists(id)", cancellation);
                return true;
            }
            catch (ConditionalCheckFailedException) { } // A parallel report of the same purchase was first.
        }
        var previous = await Owner(subscription, cancellation);
        if (previous == person) return false;
        if (previous is not null) await Remove(previous, source, subscription, cancellation);
        await SetOwner(subscription, person, null, cancellation);
        return false;
    }

    private Task SetOwner(string subscription, string person, string? condition, CancellationToken cancellation) => client.PutItemAsync(new PutItemRequest
    {
        TableName = table, Item = Item(OwnerId(subscription), new PurchaseOwner { Person = person }), ConditionExpression = condition,
    }, cancellation);

    /// <summary>Rewrites the periods under an optimistic lock; <paramref name="change"/> returns <c>null</c> to leave them.</summary>
    private async Task Change(string person, Func<IReadOnlyList<PremiumPeriod>, IReadOnlyList<PremiumPeriod>?> change, CancellationToken cancellation)
    {
        for (var attempt = 0; attempt < Attempts; attempt++)
        {
            var current = await Read<PremiumEntitlement>(EntitlementId(person), cancellation);
            if (change(current?.Periods ?? []) is not { } periods) return;
            var next = new PremiumEntitlement { Revision = (current?.Revision ?? 0) + 1, Periods = periods };
            try
            {
                await client.PutItemAsync(new PutItemRequest
                {
                    TableName = table, Item = Item(EntitlementId(person), next),
                    ConditionExpression = current is null ? "attribute_not_exists(id)" : "revision = :revision",
                    ExpressionAttributeValues = current is null ? null : new()
                    {
                        [":revision"] = new AttributeValue { N = current.Revision.ToString(CultureInfo.InvariantCulture) },
                    },
                }, cancellation);
                return;
            }
            catch (ConditionalCheckFailedException) { }
        }
        throw new CloudException("STATE_CHANGED", 503);
    }

    private async Task<T?> Read<T>(string id, CancellationToken cancellation) where T : class
    {
        var result = await client.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key(id) }, cancellation);
        return result.Item is { Count: > 0 } item ? CloudDynamo.Item<T>(item, PrivateCloudJson.Storage) : null;
    }

    private static DynamoItem Item<T>(string id, T value) => new(CloudDynamo.Item(value, PrivateCloudJson.Storage)) { ["id"] = new AttributeValue { S = id } };
    private static string EntitlementId(string person) => $"entitlement:{person}";
    private static string OwnerId(string subscription) => $"purchase:{subscription}";
    private static DynamoItem Key(string id) => new() { ["id"] = new AttributeValue { S = id } };
}
