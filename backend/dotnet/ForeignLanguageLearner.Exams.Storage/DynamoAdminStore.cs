using System.Globalization;
using System.IO.Compression;
using System.Text;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Exams.Authoring;

namespace ForeignLanguageLearner.Exams.Aws;

/// <summary>
/// Admin records in the exam table of the site stack (decision 9; PITR is enabled on the table).
/// Draft content is stored gzip-compressed in the draft item, so content and version change atomically;
/// the largest digitized exam is about 76 KB compressed, well below the item limit.
/// </summary>
public sealed class DynamoAdminStore(IAmazonDynamoDB dynamo, string table) : IExamAdminStore
{
    private const int MaxCompressedDraftBytes = 350 * 1024;

    public async Task<IReadOnlyDictionary<string, CanonicalPin>> Pins(CancellationToken ct) =>
        (await Query("ADMIN_PINS", "", ct)).ToDictionary(row => S(row, "exam_id"), row => new CanonicalPin(S(row, "exam_id"), S(row, "revision"),
            S(row, "pinned_by"), DateTimeOffset.Parse(S(row, "pinned_at"), CultureInfo.InvariantCulture)), StringComparer.Ordinal);

    public Task SetPin(CanonicalPin pin, CancellationToken ct) =>
        dynamo.PutItemAsync(new PutItemRequest
        {
            TableName = table, Item = new()
            {
                ["pk"] = V("ADMIN_PINS"), ["sk"] = V(pin.ExamId), ["exam_id"] = V(pin.ExamId), ["revision"] = V(pin.Revision),
                ["pinned_by"] = V(pin.PinnedBy), ["pinned_at"] = V(pin.PinnedAt.ToString("O", CultureInfo.InvariantCulture)),
            },
        }, ct);

    public async Task<bool> RemovePin(string examId, CancellationToken ct)
    {
        var result = await dynamo.DeleteItemAsync(new DeleteItemRequest
        {
            TableName = table, Key = Key("ADMIN_PINS", examId), ReturnValues = ReturnValue.ALL_OLD,
        }, ct);
        return result.Attributes is { Count: > 0 };
    }

    public async Task<IReadOnlyList<JsonObject>> Notes(string? examId, CancellationToken ct) =>
        (await Query("ADMIN_NOTES", examId is null ? "" : examId + "#", ct)).Select(row => Parse(S(row, "data_json"))).ToArray();

    public Task<bool> TryCreateNote(JsonObject note, CancellationToken ct) =>
        TryPut(new()
        {
            ["pk"] = V("ADMIN_NOTES"), ["sk"] = V($"{Text(note, "exam_id")}#{Text(note, "id")}"),
            ["updated_at"] = V(Text(note, "updated_at")), ["data_json"] = V(note.ToJsonString()),
        }, "attribute_not_exists(pk)", null, ct);

    public Task<bool> TryReplaceNote(JsonObject note, string expectedUpdatedAt, CancellationToken ct) =>
        TryPut(new()
        {
            ["pk"] = V("ADMIN_NOTES"), ["sk"] = V($"{Text(note, "exam_id")}#{Text(note, "id")}"),
            ["updated_at"] = V(Text(note, "updated_at")), ["data_json"] = V(note.ToJsonString()),
        }, "updated_at = :expected", new() { [":expected"] = V(expectedUpdatedAt) }, ct);

    public async Task<IReadOnlyList<JsonObject>> Drafts(string? examId, CancellationToken ct) =>
        (await Query("ADMIN_DRAFTS", examId is null ? "" : examId + "#", ct, "meta_json")).Select(row => Parse(S(row, "meta_json"))).ToArray();

    public async Task<JsonObject?> Draft(string examId, string draftId, CancellationToken ct)
    {
        var row = (await dynamo.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key("ADMIN_DRAFTS", $"{examId}#{draftId}") }, ct)).Item;
        if (row is not { Count: > 0 }) return null;
        var draft = Parse(S(row, "meta_json"));
        using var input = new GZipStream(row["content_gz"].B, CompressionMode.Decompress);
        draft["content"] = JsonNode.Parse(input);
        return draft;
    }

    public Task<bool> TryCreateDraft(JsonObject draft, CancellationToken ct) =>
        TryPut(DraftRow(draft), "attribute_not_exists(pk)", null, ct);

    public Task<bool> TryReplaceDraft(JsonObject draft, int expectedVersion, CancellationToken ct) =>
        TryPut(DraftRow(draft), "#version = :expected", new() { [":expected"] = new AttributeValue { N = expectedVersion.ToString(CultureInfo.InvariantCulture) } }, ct,
            new() { ["#version"] = "version" });

    public async Task<ISet<string>> RetiredIds(string examId, CancellationToken ct) =>
        (await Query("ADMIN_RETIRED#" + examId, "", ct)).Select(row => S(row, "sk")).ToHashSet(StringComparer.Ordinal);

    public async Task RetireIds(string examId, IReadOnlyCollection<string> ids, CancellationToken ct)
    {
        foreach (var chunk in ids.Distinct(StringComparer.Ordinal).Chunk(25))
        {
            var pending = new Dictionary<string, List<WriteRequest>>
            {
                [table] = chunk.Select(id => new WriteRequest(new PutRequest(new Dictionary<string, AttributeValue> { ["pk"] = V("ADMIN_RETIRED#" + examId), ["sk"] = V(id) }))).ToList(),
            };
            for (var attempt = 0; pending.Count > 0 && pending.Values.Sum(list => list.Count) > 0; attempt++)
            {
                if (attempt == 8) throw new ExamException("EXAM_ADMIN_STORAGE_BUSY", 503);
                if (attempt > 0) await Task.Delay(50 << attempt, ct);
                pending = (await dynamo.BatchWriteItemAsync(new BatchWriteItemRequest { RequestItems = pending }, ct)).UnprocessedItems ?? [];
            }
        }
    }

    public async Task<IReadOnlyList<AdminVariantRecord>> AdminVariants(CancellationToken ct) =>
        (await Query("ADMIN_VARIANTS", "", ct)).Select(row => new AdminVariantRecord(S(row, "exam_id"), S(row, "variant"), S(row, "revision"),
            S(row, "based_on"), DateTimeOffset.Parse(S(row, "published_at"), CultureInfo.InvariantCulture))).ToArray();

    public async Task<bool> TryAddAdminVariant(AdminVariantRecord record, CancellationToken ct)
    {
        var row = new Dictionary<string, AttributeValue>
        {
            ["exam_id"] = V(record.ExamId), ["variant"] = V(record.Variant), ["revision"] = V(record.Revision),
            ["based_on"] = V(record.BasedOn), ["published_at"] = V(record.PublishedAt.ToString("O", CultureInfo.InvariantCulture)),
        };
        try
        {
            await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest
            {
                TransactItems =
                [
                    new TransactWriteItem { Put = new Put { TableName = table, ConditionExpression = "attribute_not_exists(pk)",
                        Item = new Dictionary<string, AttributeValue>(row) { ["pk"] = V("ADMIN_VARIANTS"), ["sk"] = V($"{record.ExamId}#{record.Variant}") } } },
                    new TransactWriteItem { Put = new Put { TableName = table, ConditionExpression = "attribute_not_exists(pk)",
                        Item = new Dictionary<string, AttributeValue>(row) { ["pk"] = V("ADMIN_VARIANT_REVISIONS"), ["sk"] = V($"{record.ExamId}#{record.Revision}") } } },
                ],
            }, ct);
            return true;
        }
        catch (TransactionCanceledException) { return false; }
    }

    public Task Audit(JsonObject entry, CancellationToken ct) =>
        dynamo.PutItemAsync(new PutItemRequest
        {
            TableName = table, ConditionExpression = "attribute_not_exists(pk)", Item = new()
            {
                ["pk"] = V("ADMIN_AUDIT#" + Text(entry, "exam_id")), ["sk"] = V($"{Text(entry, "at")}#{Text(entry, "id")}"), ["data_json"] = V(entry.ToJsonString()),
            },
        }, ct);

    public async Task<IReadOnlyList<JsonObject>> AuditLog(string examId, CancellationToken ct) =>
        (await Query("ADMIN_AUDIT#" + examId, "", ct)).Select(row => Parse(S(row, "data_json"))).ToArray();

    private Dictionary<string, AttributeValue> DraftRow(JsonObject draft)
    {
        var meta = draft.DeepClone().AsObject();
        var content = meta["content"] ?? throw new ExamException("INVALID_DRAFT");
        meta.Remove("content");
        using var buffer = new MemoryStream();
        using (var zip = new GZipStream(buffer, CompressionLevel.SmallestSize, leaveOpen: true))
            zip.Write(Encoding.UTF8.GetBytes(content.ToJsonString()));
        if (buffer.Length > MaxCompressedDraftBytes) throw new ExamException("DRAFT_TOO_LARGE", 413);
        return new()
        {
            ["pk"] = V("ADMIN_DRAFTS"), ["sk"] = V($"{Text(draft, "exam_id")}#{Text(draft, "id")}"),
            ["version"] = new AttributeValue { N = draft["version"]!.GetValue<int>().ToString(CultureInfo.InvariantCulture) },
            ["meta_json"] = V(meta.ToJsonString()), ["content_gz"] = new AttributeValue { B = new MemoryStream(buffer.ToArray()) },
        };
    }

    private async Task<bool> TryPut(Dictionary<string, AttributeValue> item, string condition, Dictionary<string, AttributeValue>? values, CancellationToken ct,
        Dictionary<string, string>? names = null)
    {
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = table, Item = item, ConditionExpression = condition, ExpressionAttributeValues = values, ExpressionAttributeNames = names,
            }, ct);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    private async Task<List<Dictionary<string, AttributeValue>>> Query(string pk, string prefix, CancellationToken ct, string? projection = null)
    {
        var rows = new List<Dictionary<string, AttributeValue>>();
        Dictionary<string, AttributeValue>? start = null;
        do
        {
            var request = new QueryRequest
            {
                TableName = table, ConsistentRead = true, ExclusiveStartKey = start,
                KeyConditionExpression = prefix.Length == 0 ? "pk = :pk" : "pk = :pk AND begins_with(sk, :prefix)",
                ExpressionAttributeValues = prefix.Length == 0 ? new() { [":pk"] = V(pk) } : new() { [":pk"] = V(pk), [":prefix"] = V(prefix) },
            };
            if (projection is not null)
            {
                request.ProjectionExpression = "pk, sk, #projected";
                request.ExpressionAttributeNames = new() { ["#projected"] = projection };
            }
            var page = await dynamo.QueryAsync(request, ct);
            rows.AddRange(page.Items ?? []);
            start = page.LastEvaluatedKey is { Count: > 0 } next ? next : null;
        } while (start is not null);
        return rows;
    }

    private static Dictionary<string, AttributeValue> Key(string pk, string sk) => new() { ["pk"] = V(pk), ["sk"] = V(sk) };
    private static AttributeValue V(string value) => new() { S = value };
    private static string S(Dictionary<string, AttributeValue> row, string field) => row.TryGetValue(field, out var value) && value.S is not null ? value.S : throw new ExamException("EXAM_ADMIN_RECORD_DAMAGED", 503);
    private static string Text(JsonObject row, string field) => row[field]?.ToString() ?? throw new ExamException("INVALID_ADMIN_RECORD");
    private static JsonObject Parse(string json) => JsonNode.Parse(json)!.AsObject();
}
