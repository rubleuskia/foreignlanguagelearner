using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.PrivateCloud;

internal sealed class OperatorRepository(IAmazonDynamoDB client, string table)
{
    public async Task<JsonObject?> Get(string id, CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest
        {
            TableName = table, ConsistentRead = true, Key = Key(id),
        }, cancellation);
        return result.Item is { Count: > 0 } item ? Row(item) : null;
    }

    public Task Pin(string subject, CancellationToken cancellation) => CognitoOperator.Pin(client, table, subject, cancellation);

    public static string RequestId(string owner, string key) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes($"{owner}:{key}")));

    public async Task<(JsonObject Record, bool Fresh)> Admit(string owner, string key, string fingerprint, long now, int limit,
        CancellationToken cancellation)
    {
        var id = RequestId(owner, key);
        var record = new JsonObject
        {
            ["id"] = id, ["request_id"] = id, ["owner"] = owner, ["fingerprint"] = fingerprint,
            ["state"] = "running", ["created_at"] = now, ["delete_after"] = now + 86400,
        };
        try
        {
            await client.TransactWriteItemsAsync(new TransactWriteItemsRequest
            {
                TransactItems =
                [
                    new TransactWriteItem { Put = new Put
                    {
                        TableName = table, Item = Attributes(record), ConditionExpression = "attribute_not_exists(id)",
                    } },
                    new TransactWriteItem { Update = new Update
                    {
                        TableName = table, Key = Key($"day:{now / 86400}"),
                        UpdateExpression = "SET delete_after = :ttl ADD admissions :one",
                        ConditionExpression = "attribute_not_exists(admissions) OR admissions < :limit",
                        ExpressionAttributeValues = Attributes(new JsonObject { [":ttl"] = now + 172800, [":one"] = 1, [":limit"] = limit }),
                    } },
                ],
            }, cancellation);
            return (record, true);
        }
        catch (TransactionCanceledException)
        {
            var previous = await Get(id, cancellation) ?? throw new CloudException("ADMISSION_UNAVAILABLE", 429);
            if (previous.Text("fingerprint") != fingerprint) throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
            return (previous, false);
        }
    }

    public async Task<JsonObject> Finish(JsonObject record, string state, CancellationToken cancellation,
        JsonNode? result = null, TokenUsage? tokens = null)
    {
        var json = result?.ToJsonString() ?? "null";
        var usage = tokens is null ? new JsonObject() : new JsonObject { ["input_tokens"] = tokens.InputTokens, ["output_tokens"] = tokens.OutputTokens };
        await client.UpdateItemAsync(new UpdateItemRequest
        {
            TableName = table, Key = Key(record.Text("id")), UpdateExpression = "SET #s=:state, result_json=:result, token_usage=:tokens",
            ConditionExpression = "#s=:running", ExpressionAttributeNames = new() { ["#s"] = "state" },
            ExpressionAttributeValues = Attributes(new JsonObject { [":running"] = "running", [":state"] = state, [":result"] = json, [":tokens"] = usage }),
        }, cancellation);
        var updated = (JsonObject)record.DeepClone();
        updated["state"] = state;
        updated["result_json"] = json;
        updated["token_usage"] = usage.DeepClone();
        return updated;
    }

    public static JsonObject Public(JsonObject record, long now)
    {
        if (now >= record.Number("delete_after")) throw new CloudException("RESULT_EXPIRED", 410);
        var state = record.Text("state");
        if (state == "running" && now - record.Number("created_at") >= 30) state = "outcome_unknown";
        var response = new JsonObject { ["schema_version"] = 1, ["request_id"] = record.Text("request_id"), ["state"] = state };
        if (state == "succeeded") response["result"] = JsonNode.Parse(record.Text("result_json"));
        return response;
    }

    private static Dictionary<string, AttributeValue> Key(string id) => new() { ["id"] = new AttributeValue { S = id } };
}
