using System.Globalization;
using System.Text.Json;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using Attributes = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Translation;

internal sealed record TranslationTables(string Requests, string Contents, string Usage, string Accounts, string Subscriptions);

/// <summary>
/// Translation requests and contents, and the billing records they are charged against. Usage counters (<c>counter_id</c>, numeric
/// <c>value</c>) are shared with alignment: <c>quota:{user}:{feature}:{period}</c>, <c>active:global</c>, <c>active:{user}</c>,
/// <c>minute:{user}:{minute}</c> and <c>day:global:{day}</c>.
/// </summary>
internal sealed class TranslationRepository(IAmazonDynamoDB dynamo, TranslationTables tables, string environment)
{
    private const int Retention = 90 * 86400;

    public Task<TranslationRequestRecord?> Request(string id, CancellationToken cancellation) =>
        Get<TranslationRequestRecord>(tables.Requests, Key("request_id", id), cancellation);

    public Task<TranslationContentRecord?> Content(string id, CancellationToken cancellation) =>
        Get<TranslationContentRecord>(tables.Contents, Key("request_id", id), cancellation);

    public Task<TranslationAccount?> Account(string id, CancellationToken cancellation) =>
        Get<TranslationAccount>(tables.Accounts, Key("user_id", id), cancellation);

    /// <summary>The fresh, active subscription of the account with the largest allowance for <paramref name="feature"/>.</summary>
    public async Task<(TranslationSubscription Subscription, int Allowance)> Access(TranslationAccount account, CloudPolicy policy, long now,
        string feature, CancellationToken cancellation)
    {
        var owner = Required(account.UserId, "user_id");
        TranslationSubscription? chosen = null;
        var allowance = 0;
        foreach (var chain in (account.ChainIds ?? []).Order(StringComparer.Ordinal))
        {
            var subscription = await Get<TranslationSubscription>(tables.Subscriptions, Key("chain_key", $"{environment}#{chain}"), cancellation);
            if (subscription is null || Required(subscription.UserId, "user_id") != owner ||
                Required(subscription.Status, "status") is not ("subscribed" or "grace_period") ||
                Required(subscription.AccessExpiresAt, "access_expires_at") <= now || Required(subscription.VerifiedAt, "verified_at") <= now - 3600)
                continue;
            var limit = policy.Products.GetValueOrDefault(Required(subscription.ProductId, "product_id"))?.For(feature) ?? 0;
            if (limit <= allowance) continue;
            chosen = subscription;
            allowance = limit;
        }
        return chosen is null ? throw new CloudException("SUBSCRIPTION_REQUIRED", 403) : (chosen, allowance);
    }

    /// <summary>Reserves the usage counters and stores the request with its input in one transaction.</summary>
    public async Task Admit(TranslationRequestRecord record, JsonElement input, TranslationSubscription subscription, int allowance,
        CloudPolicy policy, long now, CancellationToken cancellation)
    {
        var owner = record.UserId;
        var quota = $"quota:{owner}:{record.Feature}:{record.PeriodId}";
        string[] release = ["active:global", $"active:{owner}"];
        (string Key, long Limit)[] counters =
        [
            (quota, allowance), (release[0], policy.ConcurrentLimit), (release[1], policy.PerUserConcurrent),
            ($"minute:{owner}:{now / 60}", policy.PerUserMinute), ($"day:global:{now / 86400}", policy.DailyLimit),
        ];
        foreach (var (key, _) in counters)
        {
            var temporary = !key.StartsWith("active:", StringComparison.Ordinal);
            var values = new Attributes { [":zero"] = N(0) };
            if (temporary) values[":expiry"] = N(now + Retention);
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = tables.Usage, Key = Key("counter_id", key),
                UpdateExpression = "SET #v=if_not_exists(#v,:zero)" + (temporary ? ", delete_after=:expiry" : ""),
                ExpressionAttributeNames = new() { ["#v"] = "value" }, ExpressionAttributeValues = values,
            }, cancellation);
        }
        var reserved = record with { QuotaKey = quota, ReleaseKeys = release, Settled = false };
        var items = new List<TransactWriteItem>
        {
            EnsureActive(owner),
            new() { ConditionCheck = new ConditionCheck
            {
                TableName = tables.Subscriptions, Key = Key("chain_key", Required(subscription.ChainKey, "chain_key")),
                ConditionExpression = "revision=:revision AND user_id=:owner AND access_expires_at > :now AND verified_at > :fresh",
                ExpressionAttributeValues = new()
                {
                    [":revision"] = N(Required(subscription.Revision, "revision")), [":owner"] = S(owner), [":now"] = N(now), [":fresh"] = N(now - 3600),
                },
            } },
        };
        items.AddRange(counters.Select(counter => Counter(counter.Key, 1, "#v < :limit", ":limit", counter.Limit)));
        items.Add(new TransactWriteItem { Put = new Put
        {
            TableName = tables.Requests, Item = Item(reserved), ConditionExpression = "attribute_not_exists(request_id)",
        } });
        items.Add(new TransactWriteItem { Put = new Put { TableName = tables.Contents, Item = Item(new TranslationContentRecord
        {
            RequestId = record.RequestId, Input = input, ExpiresAt = now + 600, DeleteAfter = now + 600,
        }) } });
        try { await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = items }, cancellation); }
        catch (TransactionCanceledException) { throw new CloudException("ADMISSION_LIMIT", 429); }
    }

    /// <summary>Moves an accepted request to <c>running</c> for two minutes; <c>null</c> when another worker claimed it first.</summary>
    public async Task<TranslationRequestRecord?> Claim(TranslationRequestRecord record, long now, CancellationToken cancellation)
    {
        try
        {
            await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest
            {
                TransactItems =
                [
                    new TransactWriteItem { Update = new Update
                    {
                        TableName = tables.Requests, Key = Key("request_id", record.RequestId),
                        UpdateExpression = "SET #s=:running, deadline=:deadline ADD revision :one",
                        ConditionExpression = "#s=:accepted AND revision=:revision AND deadline > :now",
                        ExpressionAttributeNames = new() { ["#s"] = "state" },
                        ExpressionAttributeValues = new()
                        {
                            [":running"] = State(TranslationState.Running), [":accepted"] = State(TranslationState.Accepted),
                            [":revision"] = N(record.Revision), [":deadline"] = N(now + 120), [":now"] = N(now), [":one"] = N(1),
                        },
                    } },
                    EnsureActive(record.UserId),
                ],
            }, cancellation);
            return record with { State = TranslationState.Running, Deadline = now + 120, Revision = record.Revision + 1 };
        }
        catch (TransactionCanceledException) { return null; }
    }

    /// <summary>
    /// Settles a pending request in <paramref name="state"/>: releases its concurrency slots, refunds the quota unless it succeeded,
    /// and stores the result or deletes the input. Returns the settled record, or the stored one when it was already settled.
    /// </summary>
    public async Task<TranslationRequestRecord?> Finish(TranslationRequestRecord record, TranslationState state, long now, CancellationToken cancellation,
        JsonElement? result = null, TokenUsage? usage = null, JsonElement? assessmentReceipt = null)
    {
        var id = record.RequestId;
        if (!record.State.IsPending()) return await Request(id, cancellation);
        var updated = record with
        {
            State = state, Settled = true, Revision = record.Revision + 1, CompletedAt = now, ResultExpiresAt = now + 86400,
            Tokens = usage is null ? new TokenCounts() : new TokenCounts { InputTokens = usage.InputTokens, OutputTokens = usage.OutputTokens },
        };
        var items = new List<TransactWriteItem>
        {
            new() { Put = new Put
            {
                TableName = tables.Requests, Item = Item(updated), ConditionExpression = "revision=:revision AND settled=:no",
                ExpressionAttributeValues = new() { [":revision"] = N(record.Revision), [":no"] = new AttributeValue { BOOL = false } },
            } },
        };
        IEnumerable<string> keys = record.ReleaseKeys ?? throw new InvalidOperationException("The request holds no reservation");
        if (state != TranslationState.Succeeded) keys = keys.Append(Required(record.QuotaKey, "quota_key"));
        items.AddRange(keys.Select(key => Counter(key, -1, "#v > :zero", ":zero", 0)));
        if (result is not null)
        {
            items.Add(new TransactWriteItem { Put = new Put { TableName = tables.Contents, Item = Item(new TranslationContentRecord
            {
                RequestId = id, Result = result, AssessmentReceipt = assessmentReceipt, ExpiresAt = now + 86400, DeleteAfter = now + 86400,
            }) } });
            items.Add(EnsureActive(record.UserId));
        }
        else items.Add(new TransactWriteItem { Delete = new Delete { TableName = tables.Contents, Key = Key("request_id", id) } });
        try
        {
            await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = items }, cancellation);
            return updated;
        }
        catch (TransactionCanceledException)
        {
            var current = await Request(id, cancellation);
            if (result is not null && current is not null && current.Revision == record.Revision &&
                (await Account(record.UserId, cancellation))?.IsActive != true)
                return await Finish(record, TranslationState.Cancelled, now, cancellation);
            if (current?.Settled == true) return current;
            throw new CloudException("SETTLEMENT_CONFLICT", 503);
        }
    }

    public Task DeleteContent(string id, CancellationToken cancellation) => dynamo.DeleteItemAsync(
        new DeleteItemRequest { TableName = tables.Contents, Key = Key("request_id", id) }, cancellation);

    /// <summary>One page of request records after <paramref name="after"/>, with the cursor of the next page.</summary>
    public async Task<(IReadOnlyList<TranslationRequestRecord> Rows, string? Cursor)> ScanRequests(string? after, CancellationToken cancellation)
    {
        var (items, cursor) = await Scan(tables.Requests, null, after, cancellation);
        return (items.Select(Entity<TranslationRequestRecord>).ToArray(), cursor);
    }

    /// <summary>One page of content expiry times after <paramref name="after"/>, with the cursor of the next page.</summary>
    public async Task<(IReadOnlyList<ContentExpiry> Rows, string? Cursor)> ScanContents(string? after, CancellationToken cancellation)
    {
        var (items, cursor) = await Scan(tables.Contents, "request_id, expires_at", after, cancellation);
        return (items.Select(Entity<ContentExpiry>).ToArray(), cursor);
    }

    private async Task<(List<Attributes> Items, string? Cursor)> Scan(string table, string? projection, string? after, CancellationToken cancellation)
    {
        var response = await dynamo.ScanAsync(new ScanRequest
        {
            TableName = table, Limit = 50, ConsistentRead = true, ProjectionExpression = projection,
            ExclusiveStartKey = after is null ? null : Key("request_id", after),
        }, cancellation);
        return (response.Items ?? [], response.LastEvaluatedKey?.GetValueOrDefault("request_id")?.S);
    }

    private async Task<T?> Get<T>(string table, Attributes key, CancellationToken cancellation) where T : class
    {
        var response = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, Key = key, ConsistentRead = true }, cancellation);
        return response.Item is { Count: > 0 } ? Entity<T>(response.Item) : null;
    }

    private static T Entity<T>(Attributes item) => CloudDynamo.Item<T>(item, CloudJsonOptions.Storage);
    private static Attributes Item<T>(T entity) => CloudDynamo.Item(entity, CloudJsonOptions.Storage);
    private static T Required<T>(T? value, string field) where T : class =>
        value ?? throw new InvalidDataException($"Missing DynamoDB record field {field}");
    private static long Required(long? value, string field) => value ?? throw new InvalidDataException($"Invalid DynamoDB record field {field}");

    private static Attributes Key(string key, string value) => new() { [key] = S(value) };
    private static AttributeValue S(string value) => new() { S = value };
    private static AttributeValue N(long value) => new() { N = value.ToString(CultureInfo.InvariantCulture) };
    private static AttributeValue State(TranslationState state) => CloudDynamo.Value(state, CloudJsonOptions.Storage);

    private TransactWriteItem EnsureActive(string owner) => new()
    {
        ConditionCheck = new ConditionCheck
        {
            TableName = tables.Accounts, Key = Key("user_id", owner), ConditionExpression = "#s=:active",
            ExpressionAttributeNames = new() { ["#s"] = "state" }, ExpressionAttributeValues = Key(":active", "active"),
        },
    };

    private TransactWriteItem Counter(string key, int delta, string condition, string argument, long limit) => new()
    {
        Update = new Update
        {
            TableName = tables.Usage, Key = Key("counter_id", key), UpdateExpression = "ADD #v :delta", ConditionExpression = condition,
            ExpressionAttributeNames = new() { ["#v"] = "value" },
            ExpressionAttributeValues = new() { [":delta"] = N(delta), [argument] = N(limit) },
        },
    };
}
