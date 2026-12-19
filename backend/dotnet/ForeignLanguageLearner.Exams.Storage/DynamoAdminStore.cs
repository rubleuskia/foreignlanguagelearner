using System.Globalization;
using System.IO.Compression;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams.Authoring;
using Attributes = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Exams.Aws;

// Admin records in the exam table. Keys are built only by DynamoAdminStore:
//   ADMIN_PINS                / {exam_id}                PinItem
//   ADMIN_NOTES               / {exam_id}#{note_id}      NoteItem
//   ADMIN_DRAFTS              / {exam_id}#{draft_id}     DraftItem + content_gz (gzip of the draft content JSON)
//   ADMIN_RETIRED#{exam_id}   / {id}                     (key only)
//   ADMIN_VARIANTS            / {exam_id}#{variant}      VariantItem
//   ADMIN_VARIANT_REVISIONS   / {exam_id}#{revision}     VariantItem (uniqueness of the revision)
//   ADMIN_AUDIT#{exam_id}     / {at}#{entry_id}          AuditItem

internal sealed record PinItem
{
    [JsonPropertyName("exam_id"), JsonRequired] public required string ExamId { get; init; }
    [JsonPropertyName("revision"), JsonRequired] public required string Revision { get; init; }
    [JsonPropertyName("pinned_by"), JsonRequired] public required string PinnedBy { get; init; }
    [JsonPropertyName("pinned_at"), JsonRequired] public required string PinnedAt { get; init; }
}

internal sealed record NoteItem
{
    /// <summary>The note's updated_at, the condition of a replacement.</summary>
    [JsonPropertyName("updated_at"), JsonRequired] public required string UpdatedAt { get; init; }
    [JsonPropertyName("data_json"), JsonRequired, JsonConverter(typeof(JsonTextAttribute<AdminNote>))] public required AdminNote Data { get; init; }
}

internal sealed record DraftItem
{
    /// <summary>The draft's version, the condition of a replacement.</summary>
    [JsonPropertyName("version"), JsonRequired] public required int Version { get; init; }
    /// <summary>The draft without its content.</summary>
    [JsonPropertyName("meta_json"), JsonRequired, JsonConverter(typeof(JsonTextAttribute<AdminDraft>))] public required AdminDraft Meta { get; init; }
}

/// <summary>The listed part of a draft item (the draft query projects <c>meta_json</c> only).</summary>
internal sealed record DraftMetaItem
{
    [JsonPropertyName("meta_json"), JsonRequired, JsonConverter(typeof(JsonTextAttribute<AdminDraft>))] public required AdminDraft Meta { get; init; }
}

internal sealed record VariantItem
{
    [JsonPropertyName("exam_id"), JsonRequired] public required string ExamId { get; init; }
    [JsonPropertyName("variant"), JsonRequired] public required string Variant { get; init; }
    [JsonPropertyName("revision"), JsonRequired] public required string Revision { get; init; }
    [JsonPropertyName("based_on"), JsonRequired] public required string BasedOn { get; init; }
    [JsonPropertyName("published_at"), JsonRequired] public required string PublishedAt { get; init; }
}

internal sealed record AuditItem
{
    [JsonPropertyName("data_json"), JsonRequired, JsonConverter(typeof(JsonTextAttribute<AuditEntry>))] public required AuditEntry Data { get; init; }
}

/// <summary>
/// Admin records in the exam table of the site stack (decision 9; PITR is enabled on the table).
/// Draft content is stored gzip-compressed in the draft item, so content and version change atomically;
/// the largest digitized exam is about 76 KB compressed, well below the item limit.
/// </summary>
public sealed class DynamoAdminStore(IAmazonDynamoDB dynamo, string table) : IExamAdminStore
{
    private const int MaxCompressedDraftBytes = 350 * 1024;
    private const string ContentAttribute = "content_gz";
    private static readonly JsonSerializerOptions Storage = new();

    public async Task<IReadOnlyDictionary<string, CanonicalPin>> Pins(CancellationToken ct) =>
        (await Query("ADMIN_PINS", "", ct)).Select(Read<PinItem>).ToDictionary(row => row.ExamId,
            row => new CanonicalPin(row.ExamId, row.Revision, row.PinnedBy, DateTimeOffset.Parse(row.PinnedAt, CultureInfo.InvariantCulture)), StringComparer.Ordinal);

    public Task SetPin(CanonicalPin pin, CancellationToken ct) =>
        dynamo.PutItemAsync(new PutItemRequest
        {
            TableName = table, Item = Item(new PinItem
            {
                ExamId = pin.ExamId, Revision = pin.Revision, PinnedBy = pin.PinnedBy, PinnedAt = pin.PinnedAt.ToString("O", CultureInfo.InvariantCulture),
            }, "ADMIN_PINS", pin.ExamId),
        }, ct);

    public async Task<bool> RemovePin(string examId, CancellationToken ct)
    {
        var result = await dynamo.DeleteItemAsync(new DeleteItemRequest
        {
            TableName = table, Key = Key("ADMIN_PINS", examId), ReturnValues = ReturnValue.ALL_OLD,
        }, ct);
        return result.Attributes is { Count: > 0 };
    }

    public async Task<IReadOnlyList<AdminNote>> Notes(string? examId, CancellationToken ct) =>
        (await Query("ADMIN_NOTES", examId is null ? "" : examId + "#", ct)).Select(row => Read<NoteItem>(row).Data).ToArray();

    public Task<bool> TryCreateNote(AdminNote note, CancellationToken ct) =>
        TryPut(NoteRow(note), "attribute_not_exists(pk)", null, ct);

    public Task<bool> TryReplaceNote(AdminNote note, string expectedUpdatedAt, CancellationToken ct) =>
        TryPut(NoteRow(note), "updated_at = :expected", new() { [":expected"] = V(expectedUpdatedAt) }, ct);

    public async Task<IReadOnlyList<AdminDraft>> Drafts(string? examId, CancellationToken ct) =>
        (await Query("ADMIN_DRAFTS", examId is null ? "" : examId + "#", ct, "meta_json")).Select(row => Read<DraftMetaItem>(row).Meta).ToArray();

    public async Task<AdminDraft?> Draft(string examId, string draftId, CancellationToken ct)
    {
        var row = (await dynamo.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key("ADMIN_DRAFTS", $"{examId}#{draftId}") }, ct)).Item;
        if (row is not { Count: > 0 }) return null;
        if (!row.Remove(ContentAttribute, out var compressed) || compressed.B is null) throw Damaged();
        var draft = Read<DraftItem>(row).Meta;
        using var input = new GZipStream(compressed.B, CompressionMode.Decompress);
        return draft with { Content = JsonNode.Parse(input) as JsonObject ?? throw Damaged() };
    }

    public Task<bool> TryCreateDraft(AdminDraft draft, CancellationToken ct) =>
        TryPut(DraftRow(draft), "attribute_not_exists(pk)", null, ct);

    public Task<bool> TryReplaceDraft(AdminDraft draft, int expectedVersion, CancellationToken ct) =>
        TryPut(DraftRow(draft), "#version = :expected", new() { [":expected"] = new AttributeValue { N = expectedVersion.ToString(CultureInfo.InvariantCulture) } }, ct,
            new() { ["#version"] = "version" });

    public async Task<ISet<string>> RetiredIds(string examId, CancellationToken ct) =>
        (await Query("ADMIN_RETIRED#" + examId, "", ct)).Select(row => row.TryGetValue("sk", out var sk) && sk.S is not null ? sk.S : throw Damaged())
            .ToHashSet(StringComparer.Ordinal);

    public async Task RetireIds(string examId, IReadOnlyCollection<string> ids, CancellationToken ct)
    {
        foreach (var chunk in ids.Distinct(StringComparer.Ordinal).Chunk(25))
        {
            var pending = new Dictionary<string, List<WriteRequest>>
            {
                [table] = chunk.Select(id => new WriteRequest(new PutRequest(Key("ADMIN_RETIRED#" + examId, id)))).ToList(),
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
        (await Query("ADMIN_VARIANTS", "", ct)).Select(Read<VariantItem>).Select(row => new AdminVariantRecord(row.ExamId, row.Variant, row.Revision,
            row.BasedOn, DateTimeOffset.Parse(row.PublishedAt, CultureInfo.InvariantCulture))).ToArray();

    public async Task<bool> TryAddAdminVariant(AdminVariantRecord record, CancellationToken ct)
    {
        var row = new VariantItem
        {
            ExamId = record.ExamId, Variant = record.Variant, Revision = record.Revision, BasedOn = record.BasedOn,
            PublishedAt = record.PublishedAt.ToString("O", CultureInfo.InvariantCulture),
        };
        try
        {
            await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest
            {
                TransactItems =
                [
                    new TransactWriteItem { Put = new Put { TableName = table, ConditionExpression = "attribute_not_exists(pk)",
                        Item = Item(row, "ADMIN_VARIANTS", $"{record.ExamId}#{record.Variant}") } },
                    new TransactWriteItem { Put = new Put { TableName = table, ConditionExpression = "attribute_not_exists(pk)",
                        Item = Item(row, "ADMIN_VARIANT_REVISIONS", $"{record.ExamId}#{record.Revision}") } },
                ],
            }, ct);
            return true;
        }
        catch (TransactionCanceledException) { return false; }
    }

    public Task Audit(AuditEntry entry, CancellationToken ct) =>
        dynamo.PutItemAsync(new PutItemRequest
        {
            TableName = table, ConditionExpression = "attribute_not_exists(pk)",
            Item = Item(new AuditItem { Data = entry }, "ADMIN_AUDIT#" + entry.ExamId, $"{entry.At}#{entry.Id}"),
        }, ct);

    public async Task<IReadOnlyList<AuditEntry>> AuditLog(string examId, CancellationToken ct) =>
        (await Query("ADMIN_AUDIT#" + examId, "", ct)).Select(row => Read<AuditItem>(row).Data).ToArray();

    private static Attributes NoteRow(AdminNote note) =>
        Item(new NoteItem { UpdatedAt = note.UpdatedAt, Data = note }, "ADMIN_NOTES", $"{note.ExamId}#{note.Id}");

    private static Attributes DraftRow(AdminDraft draft)
    {
        var content = draft.Content ?? throw new ExamException("INVALID_DRAFT");
        using var buffer = new MemoryStream();
        using (var zip = new GZipStream(buffer, CompressionLevel.SmallestSize, leaveOpen: true))
            JsonSerializer.Serialize(zip, content);
        if (buffer.Length > MaxCompressedDraftBytes) throw new ExamException("DRAFT_TOO_LARGE", 413);
        var row = Item(new DraftItem { Version = draft.Version, Meta = draft with { Content = null } }, "ADMIN_DRAFTS", $"{draft.ExamId}#{draft.Id}");
        row[ContentAttribute] = new AttributeValue { B = new MemoryStream(buffer.ToArray()) };
        return row;
    }

    private async Task<bool> TryPut(Attributes item, string condition, Attributes? values, CancellationToken ct, Dictionary<string, string>? names = null)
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

    private async Task<List<Attributes>> Query(string pk, string prefix, CancellationToken ct, string? projection = null)
    {
        var rows = new List<Attributes>();
        Attributes? start = null;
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

    private static Attributes Item<T>(T record, string pk, string sk)
    {
        var item = CloudDynamo.Item(record, Storage);
        item["pk"] = V(pk);
        item["sk"] = V(sk);
        return item;
    }

    /// <summary>Reads a record; a missing or mistyped attribute means a damaged admin record.</summary>
    private static T Read<T>(Attributes row)
    {
        try { return CloudDynamo.Item<T>(row, Storage); }
        catch (Exception error) when (error is JsonException or InvalidDataException or InvalidOperationException or FormatException) { throw Damaged(); }
    }

    private static ExamException Damaged() => new("EXAM_ADMIN_RECORD_DAMAGED", 503);
    private static Attributes Key(string pk, string sk) => new() { ["pk"] = V(pk), ["sk"] = V(sk) };
    private static AttributeValue V(string value) => new() { S = value };
}
