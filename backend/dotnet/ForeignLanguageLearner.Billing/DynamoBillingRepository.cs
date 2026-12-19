using System.Globalization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Attributes = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Billing;

/// <summary>Accounts, verified subscription chains and billing events in DynamoDB.</summary>
internal sealed class DynamoBillingRepository(IAmazonDynamoDB dynamo, string accounts, string subscriptions, string events,
    string environment, TimeProvider clock) : IBillingRepository
{
    private const int EventRetentionSeconds = 90 * 86400;

    public async Task<BillingAccount?> LookupAccount(string userId, CancellationToken cancellation)
    {
        var item = await Get<AccountRecord>(accounts, Key("user_id", userId), cancellation);
        return item is null ? null : ToAccount(item);
    }

    public async Task<BillingAccount> Account(string userId, CancellationToken cancellation)
    {
        var existing = await LookupAccount(userId, cancellation);
        if (existing is not null) return existing;
        var item = new AccountRecord { UserId = userId, State = AccountState.Active, AppAccountToken = Guid.NewGuid().ToString() };
        if (await TryInsert(accounts, "user_id", Item(item), cancellation)) return ToAccount(item);
        return await LookupAccount(userId, cancellation) ?? throw new BillingException("ACCOUNT_STATE_CHANGED", 503);
    }

    public async Task<BillingAccount> BindIdentity(BillingIdentity user, CancellationToken cancellation)
    {
        var account = await Account(user.UserId, cancellation);
        if (account.State == AccountState.Deleted) throw new BillingException("ACCOUNT_DISABLED", 403);
        if (string.IsNullOrEmpty(user.AppleSubject)) return account;
        if (account.State == AccountState.Revoked && user.AuthTime <= (account.ValidAfter ?? 0))
            throw new BillingException("SESSION_REVOKED", 401);
        try
        {
            var response = await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = accounts, Key = Key("user_id", user.UserId), ReturnValues = ReturnValue.ALL_NEW,
                UpdateExpression = "SET apple_subject=:subject, cognito_username=:username, last_auth_time=:time, #s=:active",
                ConditionExpression = "#s=:expected AND (attribute_not_exists(valid_after) OR valid_after < :auth) AND (attribute_not_exists(apple_subject) OR apple_subject=:subject)",
                ExpressionAttributeNames = new() { ["#s"] = "state" },
                ExpressionAttributeValues = new()
                {
                    [":subject"] = Text(user.AppleSubject), [":username"] = Text(user.Username), [":time"] = Number(Math.Max(user.AuthTime, account.LastAuthTime)),
                    [":auth"] = Number(user.AuthTime), [":expected"] = State(account.State), [":active"] = State(AccountState.Active),
                },
            }, cancellation);
            return ToAccount(Entity<AccountRecord>(response.Attributes));
        }
        catch (ConditionalCheckFailedException) { throw new BillingException("ACCOUNT_STATE_CHANGED", 409); }
    }

    public Task RecordIdentityEvent(string eventId, string subject, AppleIdentityEventType type, long occurred, long now, CancellationToken cancellation) =>
        TryInsert(events, "event_id", Item(new IdentityEventRecord
        {
            EventId = eventId, ReceivedAt = now, DeleteAfter = now + EventRetentionSeconds, IdentitySubject = subject, IdentityType = type,
            OccurredAt = occurred,
        }), cancellation);

    public async Task<IReadOnlyList<string>> ApplyIdentityEvent(StoredBillingEvent item, long now, CancellationToken cancellation)
    {
        if (item.IdentityType is AppleIdentityEventType.EmailEnabled or AppleIdentityEventType.EmailDisabled) return [];
        var subject = item.IdentitySubject ?? throw new InvalidDataException("Missing Apple identity subject");
        var users = new List<string>();
        Attributes? cursor = null;
        do
        {
            var response = await dynamo.QueryAsync(new QueryRequest
            {
                TableName = accounts, IndexName = "AppleSubject", KeyConditionExpression = "apple_subject=:subject",
                ExpressionAttributeValues = Key(":subject", subject), ExclusiveStartKey = cursor,
            }, cancellation);
            users.AddRange((response.Items ?? []).Select(row => Entity<AccountKey>(row).UserId ?? throw new InvalidDataException("Missing billing field user_id")));
            cursor = response.LastEvaluatedKey;
        } while (cursor is { Count: > 0 });
        if (users.Count == 0 && now < item.ReceivedAt + 600) throw new BillingException("IDENTITY_BINDING_PENDING", 503);

        var permanent = item.IdentityType == AppleIdentityEventType.AccountDeleted;
        var deleted = new List<string>();
        foreach (var id in users)
        {
            var account = await LookupAccount(id, cancellation);
            if (account is null || (!permanent && account.LastAuthTime > item.OccurredAt)) continue;
            var when = permanent ? Math.Max(item.OccurredAt, account.ValidAfter ?? 0) : item.OccurredAt;
            var values = new Attributes { [":state"] = State(permanent ? AccountState.Deleted : AccountState.Revoked), [":time"] = Number(when) };
            var condition = "(attribute_not_exists(valid_after) OR valid_after <= :time) AND #s <> :deleted AND (attribute_not_exists(last_auth_time) OR last_auth_time <= :time)";
            if (permanent)
            {
                condition = "(attribute_not_exists(valid_after) OR valid_after = :old)";
                values[":old"] = Number(account.ValidAfter ?? -1);
            }
            else values[":deleted"] = State(AccountState.Deleted);
            try
            {
                await dynamo.UpdateItemAsync(new UpdateItemRequest
                {
                    TableName = accounts, Key = Key("user_id", account.UserId), UpdateExpression = "SET #s=:state, valid_after=:time",
                    ConditionExpression = condition, ExpressionAttributeNames = new() { ["#s"] = "state" }, ExpressionAttributeValues = values,
                }, cancellation);
                if (permanent && account.CognitoUsername is { Length: > 0 } username) deleted.Add(username);
            }
            catch (ConditionalCheckFailedException)
            {
                if (permanent) throw new BillingException("ACCOUNT_STATE_CHANGED", 503);
            }
        }
        return deleted;
    }

    public Task DisableAccount(string userId, CancellationToken cancellation) => dynamo.UpdateItemAsync(new UpdateItemRequest
    {
        TableName = accounts, Key = Key("user_id", userId), UpdateExpression = "SET #state = :disabled, deleted_at = if_not_exists(deleted_at, :now)",
        ExpressionAttributeNames = new() { ["#state"] = "state" },
        ExpressionAttributeValues = new() { [":disabled"] = State(AccountState.Deleted), [":now"] = Number(clock.GetUtcNow().ToUnixTimeSeconds()) },
    }, cancellation);

    public async Task<StoredSubscription?> Subscription(string chainId, CancellationToken cancellation)
    {
        var row = await Get<SubscriptionRecord>(subscriptions, Key("chain_key", ChainKey(chainId)), cancellation);
        return row is null ? null : new StoredSubscription(new Subscription(row.ChainId, row.TransactionId, row.ProductId, row.AppAccountToken,
            row.Status, row.AccessExpiresAt, row.VerifiedAt), row.UserId, row.Revision);
    }

    public async Task<IReadOnlyList<StoredSubscription>> Subscriptions(BillingAccount account, CancellationToken cancellation)
    {
        var values = new List<StoredSubscription>();
        foreach (var chain in account.ChainIds.Order(StringComparer.Ordinal))
        {
            var row = await Subscription(chain, cancellation);
            if (row?.UserId == account.UserId) values.Add(row);
        }
        return values;
    }

    /// <summary>Stores a verified snapshot at the next revision and adds the chain to the account, which must still be active, own
    /// the purchase token and hold fewer than 20 chains.</summary>
    public async Task SaveSubscription(BillingAccount account, Subscription snapshot, StoredSubscription? previous, CancellationToken cancellation)
    {
        var id = snapshot.ChainId;
        var put = new Put
        {
            TableName = subscriptions,
            Item = Item(new SubscriptionRecord
            {
                ChainKey = ChainKey(id), ChainId = id, TransactionId = snapshot.TransactionId, UserId = account.UserId,
                Revision = (previous?.Revision ?? 0) + 1, ProductId = snapshot.ProductId, AppAccountToken = snapshot.AppAccountToken,
                Status = snapshot.Status, AccessExpiresAt = snapshot.AccessExpiresAt, VerifiedAt = snapshot.VerifiedAt,
            }),
            ConditionExpression = previous is null ? "attribute_not_exists(chain_key)" : "revision = :revision AND user_id = :owner",
            ExpressionAttributeValues = previous is null ? null : new() { [":revision"] = Number(previous.Revision), [":owner"] = Text(account.UserId) },
        };
        var accountUpdate = new Update
        {
            TableName = accounts, Key = Key("user_id", account.UserId), UpdateExpression = "ADD chain_ids :chains",
            ConditionExpression = "#state = :active AND app_account_token = :token AND (attribute_not_exists(chain_ids) OR size(chain_ids) < :limit OR contains(chain_ids, :chain))",
            ExpressionAttributeNames = new() { ["#state"] = "state" },
            ExpressionAttributeValues = new()
            {
                [":chains"] = new AttributeValue { SS = [id] }, [":active"] = State(AccountState.Active),
                [":token"] = Text(account.AppAccountToken!), [":limit"] = Number(20), [":chain"] = Text(id),
            },
        };
        try
        {
            await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest
            {
                TransactItems = [new TransactWriteItem { Put = put }, new TransactWriteItem { Update = accountUpdate }],
            }, cancellation);
        }
        catch (TransactionCanceledException) { throw new BillingException("RECONCILIATION_CONFLICT", 409); }
    }

    public Task RecordEvent(string id, string? chainId, long now, CancellationToken cancellation) => TryInsert(events, "event_id",
        Item(new StoreEventRecord { EventId = id, ReceivedAt = now, DeleteAfter = now + EventRetentionSeconds, ChainId = chainId }), cancellation);

    public async Task<StoredBillingEvent?> Event(string id, CancellationToken cancellation)
    {
        var item = await Get<BillingEventRecord>(events, Key("event_id", id), cancellation);
        return item is null ? null : new StoredBillingEvent(item.EventId, item.ChainId, item.State, item.Kind, item.ReceivedAt,
            item.IdentitySubject, item.IdentityType, item.OccurredAt);
    }

    public async Task FinishEvent(string id, long now, CancellationToken cancellation)
    {
        try
        {
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = events, Key = Key("event_id", id), UpdateExpression = "SET #state = :processed, processed_at = :now",
                ConditionExpression = "attribute_exists(event_id)",
                ExpressionAttributeNames = new() { ["#state"] = "state" },
                ExpressionAttributeValues = new() { [":processed"] = CloudDynamo.Value(BillingEventState.Processed, CloudJsonOptions.Storage), [":now"] = Number(now) },
            }, cancellation);
        }
        catch (ConditionalCheckFailedException)
        {
            // The retention sweep or TTL already removed the event.
        }
    }

    public Task DeleteEvent(string id, CancellationToken cancellation) => dynamo.DeleteItemAsync(
        new DeleteItemRequest { TableName = events, Key = Key("event_id", id) }, cancellation);

    /// <summary>One page of events after the event <paramref name="after"/>, with the ID of the page's last event.</summary>
    public Task<(IReadOnlyList<EventSweepItem> Items, string? Cursor)> ScanEvents(string? after, CancellationToken cancellation) =>
        ScanPage<EventSweepItem>(events, "event_id", after, cancellation);

    /// <summary>One page of subscriptions after the chain key <paramref name="after"/>, with the page's last chain key.</summary>
    public Task<(IReadOnlyList<SubscriptionSweepItem> Items, string? Cursor)> ScanSubscriptions(string? after, CancellationToken cancellation) =>
        ScanPage<SubscriptionSweepItem>(subscriptions, "chain_key", after, cancellation);

    private async Task<(IReadOnlyList<T> Items, string? Cursor)> ScanPage<T>(string table, string keyName, string? after, CancellationToken cancellation)
    {
        var page = await dynamo.ScanAsync(new ScanRequest
        {
            TableName = table, Limit = 50, ConsistentRead = true, ExclusiveStartKey = after is null ? null : Key(keyName, after),
        }, cancellation);
        var cursor = page.LastEvaluatedKey is { Count: > 0 } last
            ? last.GetValueOrDefault(keyName)?.S ?? throw new InvalidDataException($"Missing billing field {keyName}") : null;
        return ((page.Items ?? []).Select(Entity<T>).ToArray(), cursor);
    }

    private string ChainKey(string chainId) => $"{environment}#{chainId}";

    private async Task<T?> Get<T>(string table, Attributes key, CancellationToken cancellation) where T : class
    {
        var response = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, Key = key, ConsistentRead = true }, cancellation);
        return response.Item is { Count: > 0 } ? Entity<T>(response.Item) : null;
    }

    private async Task<bool> TryInsert(string table, string keyName, Attributes item, CancellationToken cancellation)
    {
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = table, Item = item, ConditionExpression = $"attribute_not_exists({keyName})",
            }, cancellation);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    private static BillingAccount ToAccount(AccountRecord item) => new(item.UserId, item.State, item.AppAccountToken, item.ChainIds ?? [],
        item.CognitoUsername, item.ValidAfter, item.LastAuthTime ?? 0);

    internal static T Entity<T>(Attributes item) => CloudDynamo.Item<T>(item, CloudJsonOptions.Storage);
    private static Attributes Item<T>(T entity) => CloudDynamo.Item(entity, CloudJsonOptions.Storage);
    private static AttributeValue State(AccountState state) => CloudDynamo.Value(state, CloudJsonOptions.Storage);
    internal static Attributes Key(string key, string value) => new() { [key] = Text(value) };
    private static AttributeValue Text(string value) => new() { S = value };
    private static AttributeValue Number(long value) => new() { N = value.ToString(CultureInfo.InvariantCulture) };
}
