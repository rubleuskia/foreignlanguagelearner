using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment;

internal sealed partial class AlignmentRepository
{
    public Task<JsonObject?> Idempotency(string hash, string key, CancellationToken cancellation) =>
        GetItem(table, Key($"IDEMP#{hash}", key), cancellation);

    public async Task Create(JsonObject job, string key, string digest, long now, IReadOnlyList<TransactWriteItem> reservation, CancellationToken cancellation)
    {
        var hash = job.Text("access_token_hash");
        var id = job.Text("job_id");
        var expiry = job.Number("delete_after");
        var day = $"COUNTER#JOBS#{AlignmentRequest.Day(now)}";
        var actions = new List<TransactWriteItem>
        {
            Insert(job),
            Insert(new JsonObject { ["pk"] = $"IDEMP#{hash}", ["sk"] = key, ["job_id"] = id, ["request_hash"] = digest, ["delete_after"] = expiry }),
            Insert(new JsonObject { ["pk"] = $"TOKEN#{hash}", ["sk"] = "BINDING", ["job_id"] = id, ["idempotency_key"] = key, ["delete_after"] = expiry }),
            Increase(day, 20, expiry), Increase("COUNTER#UPLOADS", 20),
        };
        actions.AddRange(reservation);
        try { await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = actions }, cancellation); }
        catch (TransactionCanceledException error)
        {
            if (await GetItem(table, Key($"TOKEN#{hash}", "BINDING"), cancellation) is not null)
                throw AlignmentRequest.Conflict("TOKEN_ALREADY_USED", "A job capability may authorize only one job.");
            if (await Count(day, cancellation) >= 20) throw Rate("DAILY_JOB_LIMIT", "Daily job limit reached.", AlignmentRequest.UntilTomorrow(now));
            if (await Count("COUNTER#UPLOADS", cancellation) >= 20) throw Rate("UPLOAD_CAPACITY", "Upload capacity is full.", 60);
            if (error.CancellationReasons?.Skip(5).Any(reason => reason.Code == "ConditionalCheckFailed") == true)
                throw new CloudException("ADMISSION_LIMIT", 429);
            throw AlignmentRequest.Conflict("CREATE_CONFLICT", "Job creation conflicted with another request.");
        }
    }

    public async Task<JsonObject> CompleteUploads(JsonObject job, string audio, string text, JsonArray parts, long now, CancellationToken cancellation)
    {
        var update = RevisionUpdate(job, new JsonObject
        {
            ["audio_version_id"] = audio, ["text_version_id"] = text, ["completed_parts"] = parts.DeepClone(), ["upload_complete"] = true,
            ["updated_at"] = now, ["revision"] = job.Number("revision") + 1,
        }, " AND attribute_not_exists(audio_version_id)");
        try
        {
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = update.Key, UpdateExpression = update.UpdateExpression, ConditionExpression = update.ConditionExpression,
                ExpressionAttributeNames = update.ExpressionAttributeNames, ExpressionAttributeValues = update.ExpressionAttributeValues,
            }, cancellation);
        }
        catch (ConditionalCheckFailedException)
        {
            var replay = await Get(job.Text("job_id"), cancellation);
            if (replay?["upload_complete"]?.GetValue<bool>() == true) return replay;
            throw AlignmentRequest.Conflict("INVALID_STATE", "Upload cannot be completed in the current state.");
        }
        return await Get(job.Text("job_id"), cancellation) ?? throw new InvalidDataException("Missing alignment job");
    }

    public async Task<JsonObject> Start(JsonObject job, string canonical, string workflow, long now,
        IReadOnlyList<TransactWriteItem> access, CancellationToken cancellation)
    {
        var day = AlignmentRequest.Day(now);
        var count = $"COUNTER#STARTS#{day}";
        var actions = new List<TransactWriteItem>
        {
            new() { Update = RevisionUpdate(job, new JsonObject
            {
                ["status"] = "starting", ["revision"] = job.Number("revision") + 1, ["updated_at"] = now, ["start_requested_at"] = now,
                ["execution_name"] = job.Text("execution_name"), ["canonical_execution_input"] = canonical, ["state_machine_version_arn"] = workflow,
                ["admission_day"] = day, ["upload_slot_released"] = true, ["admission_released"] = false,
            }, " AND upload_complete=:complete", new JsonObject { [":complete"] = true }) },
            Increase("COUNTER#ACTIVE", 2), Increase(count, 10, job.Number("delete_after")),
            Counter(table, Key("COUNTER#UPLOADS", "VALUE"), "count"),
        };
        actions.AddRange(access);
        try { return await Commit(job, actions, cancellation); }
        catch (TransactionCanceledException)
        {
            var current = await Get(job.Text("job_id"), cancellation);
            if (current is not null && current.Text("status") != "awaiting_upload") return current;
            if (await Count("COUNTER#ACTIVE", cancellation) >= 2) throw Rate("ACTIVE_CAPACITY", "Processing capacity is full.", 60);
            if (await Count(count, cancellation) >= 10) throw Rate("DAILY_START_LIMIT", "Daily start limit reached.", AlignmentRequest.UntilTomorrow(now));
            throw AlignmentRequest.Conflict("INVALID_STATE", "Job cannot start from its current state.");
        }
    }

    private TransactWriteItem Insert(JsonObject item) => new()
    {
        Put = new Put { TableName = table, Item = Attributes(item), ConditionExpression = "attribute_not_exists(pk)" },
    };

    private TransactWriteItem Increase(string name, int maximum, long? expire = null)
    {
        var values = new JsonObject { [":one"] = 1, [":limit"] = maximum };
        if (expire is not null) values[":ttl"] = expire;
        return new TransactWriteItem
        {
            Update = new Update
            {
                TableName = table, Key = Key(name, "VALUE"), UpdateExpression = "ADD #count :one" + (expire is null ? "" : " SET delete_after=:ttl"),
                ConditionExpression = "attribute_not_exists(#count) OR #count < :limit", ExpressionAttributeNames = new() { ["#count"] = "count" },
                ExpressionAttributeValues = Attributes(values),
            },
        };
    }

    private async Task<long> Count(string name, CancellationToken cancellation) =>
        (await GetItem(table, Key(name, "VALUE"), cancellation)) is { } value ? value.Number("count") : 0;
    private static AlignmentError Rate(string code, string message, int retry) => new(code, message, 429, retry);
}

internal sealed class PaidAlignmentAccess(IAmazonDynamoDB dynamo, string accounts, string subscriptions, string usage, string environment, CloudPolicy policy, string owner)
{
    public async Task<JsonObject> Account(CancellationToken cancellation)
    {
        var account = await Read(accounts, new JsonObject { ["user_id"] = owner }, cancellation);
        return account?["state"]?.ToString() == "active" ? account : throw new CloudException("ACCOUNT_DISABLED", 403);
    }

    public async Task<(JsonObject Subscription, int Allowance)> Current(long now, CancellationToken cancellation)
    {
        var account = await Account(cancellation);
        var allowance = 0;
        JsonObject? chosen = null;
        foreach (var chain in (account["chain_ids"]?.AsArray().Select(value => value!.GetValue<string>()) ?? []).Order(StringComparer.Ordinal))
        {
            var subscription = await Read(subscriptions, new JsonObject { ["chain_key"] = $"{environment}#{chain}" }, cancellation);
            if (subscription is null || subscription.Text("user_id") != owner || subscription.Text("status") is not ("subscribed" or "grace_period") ||
                subscription.Number("access_expires_at") <= now || subscription.Number("verified_at") <= now - 3600) continue;
            var limit = policy.Products.GetValueOrDefault(subscription.Text("product_id"))?.Alignments ?? 0;
            if (limit <= allowance) continue;
            allowance = limit;
            chosen = subscription;
        }
        return chosen is null ? throw new CloudException("SUBSCRIPTION_REQUIRED", 403) : (chosen, allowance);
    }

    public async Task<IReadOnlyList<TransactWriteItem>> Reserve(JsonObject job, long now, CancellationToken cancellation)
    {
        var (subscription, allowance) = await Current(now, cancellation);
        var (period, reset) = CloudPolicy.Period(now);
        var quota = $"quota:{owner}:alignments:{period}";
        string[] active = ["active:global", $"active:{owner}"];
        job["paid_reservation"] = new JsonObject
        {
            ["user_id"] = owner, ["feature"] = "alignments", ["period_id"] = period, ["reset_at"] = reset, ["policy_version"] = policy.Version,
            ["quota_key"] = quota, ["release_keys"] = new JsonArray(active.Select(key => (JsonNode?)JsonValue.Create(key)).ToArray()), ["settled"] = false,
        };
        job["paid_settled"] = false;
        (string Key, int Limit)[] counters =
        [
            (quota, allowance), (active[0], policy.ConcurrentLimit), (active[1], policy.PerUserConcurrent),
            ($"minute:{owner}:{now / 60}", policy.PerUserMinute), ($"day:global:{now / 86400}", policy.DailyLimit),
        ];
        var result = Checks(subscription, now).ToList();
        foreach (var (key, limit) in counters)
        {
            var temporary = !key.StartsWith("active:", StringComparison.Ordinal);
            var values = new JsonObject { [":zero"] = 0 };
            if (temporary) values[":expiry"] = now + 90 * 86400;
            var row = Attributes(new JsonObject { ["counter_id"] = key });
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = usage, Key = row, UpdateExpression = "SET #v=if_not_exists(#v,:zero)" + (temporary ? ", delete_after=:expiry" : ""),
                ExpressionAttributeNames = new() { ["#v"] = "value" }, ExpressionAttributeValues = Attributes(values),
            }, cancellation);
            result.Add(new TransactWriteItem { Update = new Update
            {
                TableName = usage, Key = row, UpdateExpression = "ADD #v :one", ConditionExpression = "#v < :limit",
                ExpressionAttributeNames = new() { ["#v"] = "value" }, ExpressionAttributeValues = Attributes(new JsonObject { [":one"] = 1, [":limit"] = limit }),
            } });
        }
        return result;
    }

    public IReadOnlyList<TransactWriteItem> Checks(JsonObject subscription, long now) =>
    [
        new() { ConditionCheck = new ConditionCheck
        {
            TableName = accounts, Key = Attributes(new JsonObject { ["user_id"] = owner }), ConditionExpression = "#s=:active",
            ExpressionAttributeNames = new() { ["#s"] = "state" }, ExpressionAttributeValues = Attributes(new JsonObject { [":active"] = "active" }),
        } },
        new() { ConditionCheck = new ConditionCheck
        {
            TableName = subscriptions, Key = Attributes(new JsonObject { ["chain_key"] = subscription.Text("chain_key") }),
            ConditionExpression = "revision=:revision AND user_id=:owner AND access_expires_at>:now AND verified_at>:fresh",
            ExpressionAttributeValues = Attributes(new JsonObject
            {
                [":revision"] = subscription.Number("revision"), [":owner"] = owner, [":now"] = now, [":fresh"] = now - 3600,
            }),
        } },
    ];

    private async Task<JsonObject?> Read(string table, JsonObject key, CancellationToken cancellation)
    {
        var item = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, Key = Attributes(key), ConsistentRead = true }, cancellation);
        return item.Item is { Count: > 0 } value ? Row(value) : null;
    }
}
