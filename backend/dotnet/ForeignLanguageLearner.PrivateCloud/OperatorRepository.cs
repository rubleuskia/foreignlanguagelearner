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
/// Account table: <see cref="OperatorRequest"/> records (<c>id={request hash}</c>), daily admission counters of operators
/// (<c>id=day:{n}</c>) and of trial users (<c>id=trialday:{n}</c>, both <c>admissions</c>, <c>delete_after</c>), lifetime trial
/// counters (<c>id=trial:{trial key}</c>, <c>used</c>, never expiring so a new account of the same person gets no new trial) and the
/// operator pin (<c>id=operator</c>). Keys and attribute names never leave this class.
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

    public static string RequestId(string owner, string key) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes($"{owner}:{key}")));

    /// <summary>Records a running request and counts it against its daily limit and, for a trial user, against the trial, or returns
    /// the earlier request with the same key. A full daily limit is <c>ADMISSION_UNAVAILABLE</c> (429), a used-up trial
    /// <c>TRIAL_EXHAUSTED</c> (403).</summary>
    public async Task<(OperatorRequest Record, bool Fresh)> Admit(string owner, string key, string fingerprint, long now, ModelAdmission admission,
        CancellationToken cancellation)
    {
        var id = RequestId(owner, key);
        var record = new OperatorRequest
        {
            Id = id, RequestId = id, Owner = owner, Fingerprint = fingerprint, State = OperatorRequestState.Running,
            CreatedAt = now, DeleteAfter = now + RecordLifetime, TrialKey = admission.Trial?.Key,
        };
        var day = admission.Trial is null ? "day" : "trialday";
        List<TransactWriteItem> items =
        [
            new() { Put = new Put
            {
                TableName = table, Item = CloudDynamo.Item(record, PrivateCloudJson.Storage), ConditionExpression = "attribute_not_exists(id)",
            } },
            new() { Update = new Update
            {
                TableName = table, Key = Key($"{day}:{now / 86400}"),
                UpdateExpression = "SET delete_after = :ttl ADD admissions :one",
                ConditionExpression = "attribute_not_exists(admissions) OR admissions < :limit",
                ExpressionAttributeValues = new() { [":ttl"] = N(now + CounterLifetime), [":one"] = N(1), [":limit"] = N(admission.DailyLimit) },
            } },
        ];
        if (admission.Trial is { } trial)
            items.Add(new() { Update = new Update
            {
                TableName = table, Key = Key($"trial:{trial.Key}"), UpdateExpression = "ADD used :one",
                ConditionExpression = "attribute_not_exists(used) OR used < :limit",
                ExpressionAttributeValues = new() { [":one"] = N(1), [":limit"] = N(trial.Limit) },
            } });
        try
        {
            await client.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = items }, cancellation);
            return (record, true);
        }
        catch (TransactionCanceledException error)
        {
            var reasons = error.CancellationReasons ?? [];
            bool Failed(int index) => reasons.Count > index && reasons[index]?.Code == "ConditionalCheckFailed";
            if (!Failed(0))
            {
                if (Failed(2)) throw new CloudException("TRIAL_EXHAUSTED", 403);
                throw new CloudException("ADMISSION_UNAVAILABLE", 429);
            }
            var previous = await Get(id, cancellation) ?? throw new CloudException("ADMISSION_UNAVAILABLE", 429);
            if (previous.Fingerprint != fingerprint) throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
            return (previous, false);
        }
    }

    /// <summary>Requests counted against a trial, including running ones; failed and unknown requests are given back.</summary>
    public async Task<int> TrialUsed(string trialKey, CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key($"trial:{trialKey}") }, cancellation);
        return result.Item is { } item && item.TryGetValue("used", out var used) && int.TryParse(used.N, NumberStyles.Integer, CultureInfo.InvariantCulture, out var count)
            ? Math.Max(0, count) : 0;
    }

    /// <summary>Moves a running request to its final state with the model result (JSON text, <c>null</c> without one) and usage. A
    /// trial request that did not succeed gives its unit back in the same transaction.</summary>
    public async Task<OperatorRequest> Finish(OperatorRequest record, OperatorRequestState state, CancellationToken cancellation,
        JsonElement? result = null, TokenUsage? tokens = null)
    {
        var json = result is { } value ? JsonSerializer.Serialize(value) : "null";
        var usage = tokens is null ? new StoredTokenUsage() : new StoredTokenUsage { InputTokens = tokens.InputTokens, OutputTokens = tokens.OutputTokens };
        var update = new Update
        {
            TableName = table, Key = Key(record.Id), UpdateExpression = "SET #s=:state, result_json=:result, token_usage=:tokens",
            ConditionExpression = "#s=:running", ExpressionAttributeNames = new() { ["#s"] = "state" },
            ExpressionAttributeValues = new()
            {
                [":running"] = State(OperatorRequestState.Running), [":state"] = State(state), [":result"] = new AttributeValue { S = json },
                [":tokens"] = CloudDynamo.Value(usage, PrivateCloudJson.Storage),
            },
        };
        List<TransactWriteItem> items = [new() { Update = update }];
        if (record.TrialKey is { } trial && state != OperatorRequestState.Succeeded)
            items.Add(new() { Update = new Update
            {
                TableName = table, Key = Key($"trial:{trial}"), UpdateExpression = "ADD used :back", ConditionExpression = "used > :zero",
                ExpressionAttributeValues = new() { [":back"] = N(-1), [":zero"] = N(0) },
            } });
        await client.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = items }, cancellation);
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

/// <summary>How a model request is admitted: the daily limit of its role and, for a user without the operator role, the trial.</summary>
internal sealed record ModelAdmission(int DailyLimit, TrialAllowance? Trial);

/// <summary>A lifetime trial of <paramref name="Limit"/> model requests for the person behind <paramref name="Key"/>.</summary>
internal sealed record TrialAllowance(string Key, int Limit);
