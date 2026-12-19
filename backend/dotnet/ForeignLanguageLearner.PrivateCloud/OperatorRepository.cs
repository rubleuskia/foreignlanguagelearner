using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// Operator table: <see cref="OperatorRequest"/> records (<c>id={request hash}</c>), daily admission counters (<c>id=day:{n}</c>,
/// <c>admissions</c>, <c>delete_after</c>) and the operator pin (<c>id=operator</c>). Keys and attribute names never leave this class.
/// </summary>
internal sealed class OperatorRepository(IAmazonDynamoDB client, string table)
{
    private const long RecordLifetime = 86400;
    private const long CounterLifetime = 172800;

    public async Task<OperatorRequest?> Get(string id, CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest
        {
            TableName = table, ConsistentRead = true, Key = Key(id),
        }, cancellation);
        return result.Item is { Count: > 0 } item ? CloudDynamo.Item<OperatorRequest>(item, PrivateCloudJson.Storage) : null;
    }

    public Task Pin(string subject, CancellationToken cancellation) => CognitoOperator.Pin(client, table, subject, cancellation);

    /// <summary>The Cognito subject the operator is pinned to, if any.</summary>
    public async Task<string?> PinnedSubject(CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key("operator") }, cancellation);
        return result.Item?.GetValueOrDefault("subject")?.S;
    }

    public static string RequestId(string owner, string key) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes($"{owner}:{key}")));

    /// <summary>Records a running request and counts it against the daily limit, or returns the earlier request with the same key.</summary>
    public async Task<(OperatorRequest Record, bool Fresh)> Admit(string owner, string key, string fingerprint, long now, int limit,
        CancellationToken cancellation)
    {
        var id = RequestId(owner, key);
        var record = new OperatorRequest
        {
            Id = id, RequestId = id, Owner = owner, Fingerprint = fingerprint, State = OperatorRequestState.Running,
            CreatedAt = now, DeleteAfter = now + RecordLifetime,
        };
        try
        {
            await client.TransactWriteItemsAsync(new TransactWriteItemsRequest
            {
                TransactItems =
                [
                    new TransactWriteItem { Put = new Put
                    {
                        TableName = table, Item = CloudDynamo.Item(record, PrivateCloudJson.Storage), ConditionExpression = "attribute_not_exists(id)",
                    } },
                    new TransactWriteItem { Update = new Update
                    {
                        TableName = table, Key = Key($"day:{now / 86400}"),
                        UpdateExpression = "SET delete_after = :ttl ADD admissions :one",
                        ConditionExpression = "attribute_not_exists(admissions) OR admissions < :limit",
                        ExpressionAttributeValues = new() { [":ttl"] = N(now + CounterLifetime), [":one"] = N(1), [":limit"] = N(limit) },
                    } },
                ],
            }, cancellation);
            return (record, true);
        }
        catch (TransactionCanceledException)
        {
            var previous = await Get(id, cancellation) ?? throw new CloudException("ADMISSION_UNAVAILABLE", 429);
            if (previous.Fingerprint != fingerprint) throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
            return (previous, false);
        }
    }

    /// <summary>Moves a running request to its final state with the model result (JSON text, <c>null</c> without one) and usage.</summary>
    public async Task<OperatorRequest> Finish(OperatorRequest record, OperatorRequestState state, CancellationToken cancellation,
        JsonElement? result = null, TokenUsage? tokens = null)
    {
        var json = result is { } value ? JsonSerializer.Serialize(value) : "null";
        var usage = tokens is null ? new StoredTokenUsage() : new StoredTokenUsage { InputTokens = tokens.InputTokens, OutputTokens = tokens.OutputTokens };
        await client.UpdateItemAsync(new UpdateItemRequest
        {
            TableName = table, Key = Key(record.Id), UpdateExpression = "SET #s=:state, result_json=:result, token_usage=:tokens",
            ConditionExpression = "#s=:running", ExpressionAttributeNames = new() { ["#s"] = "state" },
            ExpressionAttributeValues = new()
            {
                [":running"] = State(OperatorRequestState.Running), [":state"] = State(state), [":result"] = new AttributeValue { S = json },
                [":tokens"] = CloudDynamo.Value(usage, PrivateCloudJson.Storage),
            },
        }, cancellation);
        return record with { State = state, ResultJson = json, TokenUsage = usage };
    }

    public static OperatorRequestView Public(OperatorRequest record, long now)
    {
        if (now >= record.DeleteAfter) throw new CloudException("RESULT_EXPIRED", 410);
        var state = record.State;
        if (state == OperatorRequestState.Running && now - record.CreatedAt >= 30) state = OperatorRequestState.OutcomeUnknown;
        JsonElement? result = null;
        if (state == OperatorRequestState.Succeeded)
        {
            using var document = JsonDocument.Parse(record.ResultJson ?? throw new InvalidDataException("Missing DynamoDB record field result_json"));
            result = document.RootElement.Clone();
        }
        return new OperatorRequestView { RequestId = record.RequestId, State = state, Result = result };
    }

    private static DynamoItem Key(string id) => new() { ["id"] = new AttributeValue { S = id } };
    private static AttributeValue N(long value) => new() { N = value.ToString(CultureInfo.InvariantCulture) };
    private static AttributeValue State(OperatorRequestState state) => new() { S = PrivateCloudJson.Name(state) };
}
