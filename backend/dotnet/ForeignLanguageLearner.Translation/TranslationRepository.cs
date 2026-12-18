using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;
using Attributes = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Translation;

internal sealed record TranslationTables(string Requests, string Contents, string Usage, string Accounts, string Subscriptions);

internal sealed class TranslationRepository(IAmazonDynamoDB dynamo, TranslationTables tables, string environment)
{
    private const int Retention = 90 * 86400;

    public Task<JsonObject?> Request(string id, CancellationToken cancellation) => Get(tables.Requests, Key("request_id", id), cancellation);
    public Task<JsonObject?> Content(string id, CancellationToken cancellation) => Get(tables.Contents, Key("request_id", id), cancellation);
    public Task<JsonObject?> Account(string id, CancellationToken cancellation) => Get(tables.Accounts, Key("user_id", id), cancellation);

    public async Task<(JsonObject Subscription, int Allowance)> Access(JsonObject account, CloudPolicy policy, long now, string feature,
        CancellationToken cancellation)
    {
        var owner = account.Text("user_id");
        JsonObject? chosen = null;
        var allowance = 0;
        foreach (var chain in ((account["chain_ids"] as JsonArray)?.Select(id => id!.GetValue<string>()) ?? []).Order(StringComparer.Ordinal))
        {
            var subscription = await Get(tables.Subscriptions, Key("chain_key", $"{environment}#{chain}"), cancellation);
            if (subscription is null || subscription.Text("user_id") != owner || subscription.Text("status") is not ("subscribed" or "grace_period") ||
                subscription.Number("access_expires_at") <= now || subscription.Number("verified_at") <= now - 3600)
                continue;
            var limit = policy.Products.GetValueOrDefault(subscription.Text("product_id"))?.For(feature) ?? 0;
            if (limit <= allowance) continue;
            chosen = subscription;
            allowance = limit;
        }
        return chosen is null ? throw new CloudException("SUBSCRIPTION_REQUIRED", 403) : (chosen, allowance);
    }

    public async Task Admit(JsonObject record, JsonNode payload, JsonObject subscription, int allowance,
        CloudPolicy policy, long now, CancellationToken cancellation)
    {
        var owner = record.Text("user_id");
        var quota = $"quota:{owner}:{record.Text("feature")}:{record.Text("period_id")}";
        string[] release = ["active:global", $"active:{owner}"];
        (string Key, long Limit)[] counters =
        [
            (quota, allowance), (release[0], policy.ConcurrentLimit), (release[1], policy.PerUserConcurrent),
            ($"minute:{owner}:{now / 60}", policy.PerUserMinute), ($"day:global:{now / 86400}", policy.DailyLimit),
        ];
        foreach (var (key, _) in counters)
        {
            var temporary = !key.StartsWith("active:", StringComparison.Ordinal);
            var values = new JsonObject { [":zero"] = 0 };
            if (temporary) values[":expiry"] = now + Retention;
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = tables.Usage, Key = Key("counter_id", key),
                UpdateExpression = "SET #v=if_not_exists(#v,:zero)" + (temporary ? ", delete_after=:expiry" : ""),
                ExpressionAttributeNames = new() { ["#v"] = "value" }, ExpressionAttributeValues = Attributes(values),
            }, cancellation);
        }
        record["quota_key"] = quota;
        record["release_keys"] = new JsonArray(release.Select(value => (JsonNode?)JsonValue.Create(value)).ToArray());
        record["settled"] = false;
        var items = new List<TransactWriteItem>
        {
            EnsureActive(owner),
            new() { ConditionCheck = new ConditionCheck
            {
                TableName = tables.Subscriptions, Key = Key("chain_key", subscription.Text("chain_key")),
                ConditionExpression = "revision=:revision AND user_id=:owner AND access_expires_at > :now AND verified_at > :fresh",
                ExpressionAttributeValues = Attributes(new JsonObject
                {
                    [":revision"] = subscription.Number("revision"), [":owner"] = owner, [":now"] = now, [":fresh"] = now - 3600,
                }),
            } },
        };
        items.AddRange(counters.Select(counter => Counter(counter.Key, 1, "#v < :limit", ":limit", counter.Limit)));
        items.Add(new TransactWriteItem { Put = new Put { TableName = tables.Requests, Item = Attributes(record), ConditionExpression = "attribute_not_exists(request_id)" } });
        items.Add(new TransactWriteItem { Put = new Put { TableName = tables.Contents, Item = Attributes(new JsonObject
        {
            ["request_id"] = record.Text("request_id"), ["input"] = payload.DeepClone(), ["expires_at"] = now + 600, ["delete_after"] = now + 600,
        }) } });
        try { await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = items }, cancellation); }
        catch (TransactionCanceledException) { throw new CloudException("ADMISSION_LIMIT", 429); }
    }

    public async Task<JsonObject?> Claim(JsonObject record, long now, CancellationToken cancellation)
    {
        var id = record.Text("request_id");
        try
        {
            await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest
            {
                TransactItems =
                [
                    new TransactWriteItem { Update = new Update
                    {
                        TableName = tables.Requests, Key = Key("request_id", id),
                        UpdateExpression = "SET #s=:running, deadline=:deadline ADD revision :one",
                        ConditionExpression = "#s=:accepted AND revision=:revision AND deadline > :now",
                        ExpressionAttributeNames = new() { ["#s"] = "state" },
                        ExpressionAttributeValues = Attributes(new JsonObject
                        {
                            [":running"] = "running", [":accepted"] = "accepted", [":revision"] = record.Number("revision"),
                            [":deadline"] = now + 120, [":now"] = now, [":one"] = 1,
                        }),
                    } },
                    EnsureActive(record.Text("user_id")),
                ],
            }, cancellation);
            var claimed = (JsonObject)record.DeepClone();
            claimed["state"] = "running";
            claimed["deadline"] = now + 120;
            claimed["revision"] = record.Number("revision") + 1;
            return claimed;
        }
        catch (TransactionCanceledException) { return null; }
    }

    public async Task<JsonObject?> Finish(JsonObject record, string state, long now, CancellationToken cancellation,
        JsonNode? result = null, TokenUsage? usage = null, JsonObject? assessmentReceipt = null)
    {
        var id = record.Text("request_id");
        if (record.Text("state") is not ("accepted" or "running")) return await Request(id, cancellation);
        var updated = (JsonObject)record.DeepClone();
        updated["state"] = state;
        updated["settled"] = true;
        updated["revision"] = record.Number("revision") + 1;
        updated["completed_at"] = now;
        updated["result_expires_at"] = now + 86400;
        updated["tokens"] = usage is null ? new JsonObject() : new JsonObject
        {
            ["input_tokens"] = usage.InputTokens, ["output_tokens"] = usage.OutputTokens,
        };
        var items = new List<TransactWriteItem>
        {
            new() { Put = new Put
            {
                TableName = tables.Requests, Item = Attributes(updated), ConditionExpression = "revision=:revision AND settled=:no",
                ExpressionAttributeValues = Attributes(new JsonObject { [":revision"] = record.Number("revision"), [":no"] = false }),
            } },
        };
        var keys = record["release_keys"]!.AsArray().Select(value => value!.GetValue<string>());
        if (state != "succeeded") keys = keys.Append(record.Text("quota_key"));
        items.AddRange(keys.Select(key => Counter(key, -1, "#v > :zero", ":zero", 0)));
        if (result is not null)
        {
            var content = new JsonObject { ["request_id"] = id, ["result"] = result.DeepClone(), ["expires_at"] = now + 86400, ["delete_after"] = now + 86400 };
            if (assessmentReceipt is not null) content["assessment_receipt"] = assessmentReceipt.DeepClone();
            items.Add(new TransactWriteItem { Put = new Put { TableName = tables.Contents, Item = Attributes(content) } });
            items.Add(EnsureActive(record.Text("user_id")));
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
            if (result is not null && current is not null && current.Number("revision") == record.Number("revision") &&
                (await Account(record.Text("user_id"), cancellation))?["state"]?.ToString() != "active")
                return await Finish(record, "cancelled", now, cancellation);
            if (current?["settled"]?.GetValue<bool>() == true) return current;
            throw new CloudException("SETTLEMENT_CONFLICT", 503);
        }
    }

    public Task DeleteContent(string id, CancellationToken cancellation) => dynamo.DeleteItemAsync(
        new DeleteItemRequest { TableName = tables.Contents, Key = Key("request_id", id) }, cancellation);

    public async Task<(IReadOnlyList<JsonObject> Rows, string? Cursor)> Scan(bool contents, string? after, CancellationToken cancellation)
    {
        var response = await dynamo.ScanAsync(new ScanRequest
        {
            TableName = contents ? tables.Contents : tables.Requests, Limit = 50, ConsistentRead = true,
            ProjectionExpression = contents ? "request_id, expires_at" : null,
            ExclusiveStartKey = after is null ? null : Key("request_id", after),
        }, cancellation);
        return ((response.Items ?? []).Select(Row).ToArray(), response.LastEvaluatedKey?.GetValueOrDefault("request_id")?.S);
    }

    private async Task<JsonObject?> Get(string table, Attributes key, CancellationToken cancellation)
    {
        var response = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, Key = key, ConsistentRead = true }, cancellation);
        return response.Item is { Count: > 0 } ? Row(response.Item) : null;
    }

    private static Attributes Key(string key, string value) => new() { [key] = new AttributeValue { S = value } };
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
            ExpressionAttributeValues = Attributes(new JsonObject { [":delta"] = delta, [argument] = limit }),
        },
    };
}
