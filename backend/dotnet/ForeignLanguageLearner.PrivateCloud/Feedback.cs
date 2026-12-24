using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

// "Send feedback" in the app settings (POST and GET /v1/feedback). Cloud Control lists the pending messages and writes the answers
// straight to the table (ControlFeedback.cs). Attribute names are the contract between the two; change them only together.

#region Contract

[JsonConverter(typeof(JsonStringEnumConverter<FeedbackStatus>))]
internal enum FeedbackStatus
{
    [JsonStringEnumMemberName("pending")] Pending,
    [JsonStringEnumMemberName("answered")] Answered,
}

/// <summary>Request body of <c>POST /v1/feedback</c>.</summary>
internal sealed record FeedbackInput
{
    [JsonPropertyName("schema_version"), JsonRequired] public required int SchemaVersion { get; init; }
    /// <summary>Client-generated UUID; resending the same message is idempotent.</summary>
    [JsonPropertyName("feedback_id"), JsonRequired] public required string FeedbackId { get; init; }
    [JsonPropertyName("text"), JsonRequired] public required string Text { get; init; }
    [JsonPropertyName("client"), JsonRequired] public required FeedbackClient Client { get; init; }
}

internal sealed record FeedbackClient
{
    [JsonPropertyName("app_version"), JsonRequired] public required string AppVersion { get; init; }
    [JsonPropertyName("os"), JsonRequired] public required string Os { get; init; }
    [JsonPropertyName("device"), JsonRequired] public required string Device { get; init; }
    [JsonPropertyName("locale"), JsonRequired] public required string Locale { get; init; }
}

/// <summary>One message as its author sees it.</summary>
internal sealed record FeedbackView
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("text")] public required string Text { get; init; }
    [JsonPropertyName("status")] public required FeedbackStatus Status { get; init; }
    [JsonPropertyName("created_at")] public required long CreatedAt { get; init; }
    [JsonPropertyName("answer"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Answer { get; init; }
    [JsonPropertyName("answered_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? AnsweredAt { get; init; }
}

/// <summary>Response of <c>GET /v1/feedback</c>: the person's messages, newest first, and how many may wait for an answer at once.</summary>
internal sealed record FeedbackList
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("pending_limit")] public int PendingLimit { get; init; } = FeedbackRepository.PendingLimit;
    [JsonPropertyName("items")] public required IReadOnlyList<FeedbackView> Items { get; init; }
}

/// <summary>Stored message, <c>owner={user id}</c>, <c>id={feedback_id}</c>. Written as pending; Cloud Control sets
/// <c>status=answered</c>, <c>answer</c> and <c>answered_at</c>. Kept without a TTL: the table is the only copy.</summary>
internal sealed record FeedbackRecord
{
    [JsonPropertyName("owner"), JsonRequired] public required string Owner { get; init; }
    [JsonPropertyName("id"), JsonRequired] public required string Id { get; init; }
    [JsonPropertyName("text"), JsonRequired] public required string Text { get; init; }
    [JsonPropertyName("status"), JsonRequired] public required FeedbackStatus Status { get; init; }
    [JsonPropertyName("created_at"), JsonRequired] public required long CreatedAt { get; init; }
    [JsonPropertyName("client"), JsonRequired] public required FeedbackClient Client { get; init; }
    [JsonPropertyName("answer")] public string? Answer { get; init; }
    [JsonPropertyName("answered_at")] public long? AnsweredAt { get; init; }

    public FeedbackView View() => new() { Id = Id, Text = Text, Status = Status, CreatedAt = CreatedAt, Answer = Answer, AnsweredAt = AnsweredAt };
}

#endregion

internal static class FeedbackValidator
{
    public const int MaximumBodyBytes = 16384;
    public const int MaximumText = 2000;

    /// <summary>The validated message with its text trimmed.</summary>
    public static FeedbackInput Read(JsonElement body)
    {
        FeedbackInput? value;
        try { value = body.Deserialize<FeedbackInput>(PrivateCloudJson.Exact); }
        catch (JsonException) { throw Invalid(); }
        if (value is not { SchemaVersion: 1, Text: not null, Client: not null }) throw Invalid();
        if (!Guid.TryParseExact(value.FeedbackId, "D", out var id) || id.ToString("D") != value.FeedbackId) throw Invalid();
        Check(value.Text, MaximumText);
        foreach (var field in new[] { value.Client.AppVersion, value.Client.Os, value.Client.Device, value.Client.Locale }) Check(field, 40);
        return value with { Text = value.Text.Trim() };
    }

    private static void Check(string? value, int maximum)
    {
        if (string.IsNullOrWhiteSpace(value) || value.Length > maximum ||
            value.Any(character => char.IsControl(character) && character is not ('\n' or '\r' or '\t'))) throw Invalid();
    }

    private static CloudException Invalid() => new("INVALID_FEEDBACK");
}

/// <summary>
/// Feedback table. Next to the messages of a person lies one <c>id=pending</c> item whose string set <c>feedback_ids</c> names the
/// messages without an answer. A message takes its place in the same transaction that stores it, so parallel requests cannot pass
/// <see cref="PendingLimit"/>; answering gives the place back.
/// </summary>
internal sealed class FeedbackRepository(IAmazonDynamoDB client, string table)
{
    public const int PendingLimit = 3;
    private const string PendingId = "pending";
    private const int Attempts = 3;

    /// <summary>Stores a new message. The same message sent again returns the stored one; without a free place it is
    /// <c>FEEDBACK_LIMIT</c> (409).</summary>
    public async Task<FeedbackView> Store(string owner, FeedbackInput input, long now, CancellationToken cancellation)
    {
        var record = new FeedbackRecord
        {
            Owner = owner, Id = input.FeedbackId, Text = input.Text, Status = FeedbackStatus.Pending, CreatedAt = now, Client = input.Client,
        };
        var request = new TransactWriteItemsRequest
        {
            TransactItems =
            [
                new TransactWriteItem { Put = new Put
                {
                    TableName = table, Item = CloudDynamo.Item(record, PrivateCloudJson.Storage), ConditionExpression = "attribute_not_exists(id)",
                } },
                new TransactWriteItem { Update = new Update
                {
                    TableName = table, Key = Key(owner, PendingId), UpdateExpression = "ADD feedback_ids :ids",
                    ConditionExpression = "attribute_not_exists(feedback_ids) OR size(feedback_ids) < :limit",
                    ExpressionAttributeValues = new()
                    {
                        [":ids"] = new AttributeValue { SS = [record.Id] },
                        [":limit"] = new AttributeValue { N = PendingLimit.ToString(CultureInfo.InvariantCulture) },
                    },
                } },
            ],
        };
        for (var attempt = 1; ; attempt++)
        {
            try
            {
                await client.TransactWriteItemsAsync(request, cancellation);
                return record.View();
            }
            catch (TransactionCanceledException error)
            {
                // A resent message is recognized before the limit: it already holds its place.
                if (Failed(error, 0))
                {
                    var previous = await Get(owner, record.Id, cancellation);
                    return previous?.Text == record.Text ? previous.View() : throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
                }
                if (Failed(error, 1)) throw new CloudException("FEEDBACK_LIMIT", 409);
                // Another message of the same person was being written at this moment.
                if (attempt == Attempts) throw;
                await Task.Delay(50 * attempt, cancellation);
            }
        }
    }

    public async Task<FeedbackList> List(string owner, CancellationToken cancellation)
    {
        var records = new List<FeedbackRecord>();
        DynamoItem? cursor = null;
        do
        {
            var page = await client.QueryAsync(new QueryRequest
            {
                TableName = table, ConsistentRead = true, KeyConditionExpression = "#owner = :owner", ExclusiveStartKey = cursor,
                ExpressionAttributeNames = new() { ["#owner"] = "owner" }, ExpressionAttributeValues = new() { [":owner"] = S(owner) },
            }, cancellation);
            records.AddRange((page.Items ?? []).Where(item => item["id"].S != PendingId)
                .Select(item => CloudDynamo.Item<FeedbackRecord>(item, PrivateCloudJson.Storage)));
            cursor = page.LastEvaluatedKey;
        } while (cursor is { Count: > 0 });
        return new FeedbackList { Items = records.OrderByDescending(record => record.CreatedAt).Select(record => record.View()).ToArray() };
    }

    /// <summary>Deletes every message of a person with its answer, and the record of the waiting ones.</summary>
    public async Task DeleteAll(string owner, CancellationToken cancellation)
    {
        DynamoItem? cursor = null;
        do
        {
            var page = await client.QueryAsync(new QueryRequest
            {
                TableName = table, ConsistentRead = true, KeyConditionExpression = "#owner = :owner", ProjectionExpression = "id", ExclusiveStartKey = cursor,
                ExpressionAttributeNames = new() { ["#owner"] = "owner" }, ExpressionAttributeValues = new() { [":owner"] = S(owner) },
            }, cancellation);
            foreach (var item in page.Items ?? [])
                await client.DeleteItemAsync(new DeleteItemRequest { TableName = table, Key = Key(owner, item["id"].S) }, cancellation);
            cursor = page.LastEvaluatedKey;
        } while (cursor is { Count: > 0 });
    }

    private async Task<FeedbackRecord?> Get(string owner, string id, CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key(owner, id) }, cancellation);
        return result.Item is { Count: > 0 } item ? CloudDynamo.Item<FeedbackRecord>(item, PrivateCloudJson.Storage) : null;
    }

    private static bool Failed(TransactionCanceledException error, int index) =>
        error.CancellationReasons?.ElementAtOrDefault(index)?.Code == "ConditionalCheckFailed";

    private static DynamoItem Key(string owner, string id) => new() { ["owner"] = S(owner), ["id"] = S(id) };
    private static AttributeValue S(string value) => new() { S = value };
}
