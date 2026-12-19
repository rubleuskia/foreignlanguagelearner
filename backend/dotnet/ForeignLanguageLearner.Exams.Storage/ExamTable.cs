using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using Attributes = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Exams.Aws;

// Exam table, single-table design, schema version 1. Keys are built only by ExamTable:
//   CATALOG                 / EXAM#{exam_id}                    CatalogRecord
//   EXAM#{exam_id}          / REV#{revision}                    RevisionRecord
//   OWNER#{sha256(owner)}   / IMPORT_TX#{transaction_id}        ImportReceipt
//   OWNER#{sha256(owner)}   / ATTEMPT#{attempt_id}              AttemptRecord
//   OWNER#{sha256(owner)}   / CHANGE#{attempt_id}#{change_id}   AttemptChangeRecord

/// <summary>Catalog entry of an exam: its current revision and whether students see it.</summary>
public sealed record CatalogRecord
{
    [JsonIgnore] public string ExamId { get; init; } = "";
    [JsonPropertyName("revision"), JsonRequired] public required string Revision { get; init; }
    [JsonPropertyName("summary_json"), JsonRequired, JsonConverter(typeof(JsonTextAttribute<ExamCatalogSummary>))]
    public required ExamCatalogSummary Summary { get; init; }
    /// <summary>Absent only on entries written before activation was recorded; publication always writes it.</summary>
    [JsonPropertyName("active")] public bool? Active { get; init; }
    /// <summary>The item as read, so that activation changes only <c>active</c>.</summary>
    [JsonIgnore] internal Attributes? Stored { get; init; }
}

/// <summary>An immutable published revision and the version-pinned S3 objects it consists of.</summary>
public sealed record RevisionRecord
{
    [JsonPropertyName("exam_id"), JsonRequired] public required string ExamId { get; init; }
    [JsonPropertyName("revision"), JsonRequired] public required string Revision { get; init; }
    [JsonPropertyName("manifest_digest"), JsonRequired] public required string ManifestDigest { get; init; }
    [JsonPropertyName("exam_object"), JsonRequired] public required StoredObject ExamObject { get; init; }
    [JsonPropertyName("manifest_object"), JsonRequired] public required StoredObject ManifestObject { get; init; }
    /// <summary>The student-downloadable originals by source ID (<c>paper</c>, <c>audio</c>).</summary>
    [JsonPropertyName("public_assets"), JsonRequired] public required Dictionary<string, StoredObject> PublicAssets { get; init; }
    [JsonPropertyName("created_at"), JsonRequired] public required string CreatedAt { get; init; }
    /// <summary>Only for packages with an audio alignment.</summary>
    [JsonPropertyName("audio_object")] public StoredObject? AudioObject { get; init; }
    /// <summary>The package's variant name (its ExamSources directory, or the admin variant); absent on older revisions.</summary>
    [JsonPropertyName("variant")] public string? Variant { get; init; }
    /// <summary>The dashboard summary computed at publication; absent on older revisions.</summary>
    [JsonPropertyName("admin_summary_json"), JsonConverter(typeof(JsonTextAttribute<Authoring.PackageSummaryDocument>))]
    public Authoring.PackageSummaryDocument? AdminSummary { get; init; }
}

/// <summary>A version-pinned, checksummed S3 object.</summary>
public sealed record StoredObject
{
    [JsonPropertyName("key"), JsonRequired] public required string Key { get; init; }
    [JsonPropertyName("version_id"), JsonRequired] public required string VersionId { get; init; }
    [JsonPropertyName("sha256"), JsonRequired] public required string Sha256 { get; init; }
    [JsonPropertyName("bytes"), JsonRequired] public required long Bytes { get; init; }
}

/// <summary>Receipt of an administrative import transaction; replays return the stored result.</summary>
public sealed record ImportReceipt
{
    [JsonPropertyName("owner"), JsonRequired] public required string Owner { get; init; }
    [JsonPropertyName("exam_id"), JsonRequired] public required string ExamId { get; init; }
    [JsonPropertyName("manifest_digest"), JsonRequired] public required string ManifestDigest { get; init; }
    [JsonPropertyName("result_json"), JsonRequired, JsonConverter(typeof(JsonTextAttribute<ImportResult>))]
    public required ImportResult Result { get; init; }
}

/// <summary>An attempt; <c>version</c> and <c>updated_at</c> duplicate the document for conditions and ordering.</summary>
public sealed record AttemptRecord
{
    [JsonPropertyName("owner"), JsonRequired] public required string Owner { get; init; }
    [JsonPropertyName("version"), JsonRequired] public required int Version { get; init; }
    [JsonPropertyName("updated_at"), JsonRequired] public required string UpdatedAt { get; init; }
    [JsonPropertyName("data_json"), JsonRequired] public required string DataJson { get; init; }
}

/// <summary>Digest of an applied attempt change, for change-ID idempotency.</summary>
public sealed record AttemptChangeRecord
{
    [JsonPropertyName("owner"), JsonRequired] public required string Owner { get; init; }
    [JsonPropertyName("request_digest"), JsonRequired] public required string RequestDigest { get; init; }
}

/// <summary>Stores a typed document as a JSON string attribute (<c>summary_json</c>, <c>result_json</c>).</summary>
internal sealed class JsonTextAttribute<T> : JsonConverter<T>
{
    public override T Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options) =>
        ExamJson.Read<T>(reader.GetString() ?? throw new JsonException("Expected a JSON string attribute"));

    public override void Write(Utf8JsonWriter writer, T value, JsonSerializerOptions options) => writer.WriteStringValue(ExamJson.Serialize(value));
}

/// <summary>Repository of the exam table. Keys, attribute names, conditions and record mapping live only here.</summary>
public sealed class ExamTable(IAmazonDynamoDB dynamo, string tableName)
{
    private const int MaxRecordBytes = 350 * 1024;
    private static readonly JsonSerializerOptions Storage = new() { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

    // ---- Catalog and revisions.

    public async Task<CatalogRecord?> GetCatalog(string examId, CancellationToken ct) =>
        await Get(CatalogPartition, ExamSort(examId), ct) is { } row ? ReadCatalog(row) : null;

    public async Task<IReadOnlyList<CatalogRecord>> QueryCatalog(CancellationToken ct) =>
        (await Query(CatalogPartition, "EXAM#", ct)).Select(ReadCatalog).ToArray();

    public async Task<RevisionRecord?> GetRevision(string examId, string revision, CancellationToken ct) =>
        await Get(ExamPartition(examId), "REV#" + revision, ct) is { } row ? Read<RevisionRecord>(row) : null;

    /// <summary>All revisions of an exam, in storage order.</summary>
    public async Task<IReadOnlyList<RevisionRecord>> QueryRevisions(string examId, CancellationToken ct) =>
        (await Query(ExamPartition(examId), "REV#", ct)).Select(Read<RevisionRecord>).ToArray();

    public async Task<ImportReceipt?> GetImportReceipt(string owner, string transactionId, CancellationToken ct) =>
        await Get(OwnerPartition(owner), "IMPORT_TX#" + transactionId, ct) is { } row ? Read<ImportReceipt>(row) : null;

    /// <summary>
    /// Atomically stores an import receipt and, for new content, the revision and its catalog entry. The receipt and revision must
    /// not exist; the catalog entry must still be <paramref name="priorCatalog"/>.
    /// </summary>
    public Task<bool> TryPublish(string owner, string transactionId, ImportReceipt receipt, RevisionRecord? revision, CatalogRecord? catalog,
        CatalogRecord? priorCatalog, CancellationToken ct)
    {
        var rows = new List<TransactWriteItem> { new() { Put = Create(Item(receipt, OwnerPartition(owner), "IMPORT_TX#" + transactionId)) } };
        if (revision is not null) rows.Add(new TransactWriteItem { Put = Create(Item(revision, ExamPartition(revision.ExamId), "REV#" + revision.Revision)) });
        if (catalog is not null) rows.Add(new TransactWriteItem { Put = CatalogPut(catalog, priorCatalog) });
        return TryWrite(rows, ct);
    }

    /// <summary>Sets whether students see the exam, if its catalog entry is still <paramref name="prior"/>; nothing else changes.</summary>
    public Task<bool> TrySetActive(CatalogRecord prior, bool active, CancellationToken ct)
    {
        var put = CatalogPut(prior, prior);
        put.Item = new Attributes(prior.Stored ?? put.Item) { ["active"] = new AttributeValue { BOOL = active } };
        return TryWrite([new TransactWriteItem { Put = put }], ct);
    }

    // ---- Attempts.

    public async Task<AttemptRecord?> GetAttempt(string owner, string attemptId, CancellationToken ct) =>
        await Get(OwnerPartition(owner), AttemptSort(attemptId), ct) is { } row ? Read<AttemptRecord>(row) : null;

    /// <summary>Attempt IDs with their records, in storage order.</summary>
    public async Task<IReadOnlyList<(string AttemptId, AttemptRecord Record)>> QueryAttempts(string owner, CancellationToken ct) =>
        (await Query(OwnerPartition(owner), "ATTEMPT#", ct)).Select(row => (Sort(row)["ATTEMPT#".Length..], Read<AttemptRecord>(row))).ToArray();

    public async Task<AttemptChangeRecord?> GetChange(string owner, string attemptId, string changeId, CancellationToken ct) =>
        await Get(OwnerPartition(owner), ChangeSort(attemptId, changeId), ct) is { } row ? Read<AttemptChangeRecord>(row) : null;

    public async Task<bool> TryCreateAttempt(string owner, ExamAttempt attempt, CancellationToken ct)
    {
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = tableName, Item = AttemptItem(owner, attempt), ConditionExpression = "attribute_not_exists(pk)",
            }, ct);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    public async Task<bool> TryReplaceAttempt(string owner, ExamAttempt attempt, int expectedVersion, CancellationToken ct)
    {
        var put = AttemptVersionPut(owner, attempt, expectedVersion);
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = tableName, Item = put.Item, ConditionExpression = put.ConditionExpression,
                ExpressionAttributeNames = put.ExpressionAttributeNames, ExpressionAttributeValues = put.ExpressionAttributeValues,
            }, ct);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    /// <summary>Atomically replaces the attempt at <paramref name="expectedVersion"/> and records the new change ID.</summary>
    public Task<bool> TryCommitChange(string owner, ExamAttempt attempt, int expectedVersion, string changeId, string digest, CancellationToken ct) =>
        TryWrite([
            new TransactWriteItem { Put = AttemptVersionPut(owner, attempt, expectedVersion) },
            new TransactWriteItem { Put = Create(Item(new AttemptChangeRecord { Owner = owner, RequestDigest = digest }, OwnerPartition(owner), ChangeSort(attempt.Id, changeId))) },
        ], ct);

    // ---- Keys and mapping.

    private const string CatalogPartition = "CATALOG";
    private static string ExamSort(string examId) => "EXAM#" + examId;
    private static string ExamPartition(string examId) => "EXAM#" + examId;
    /// <summary>The import receipt's <c>pk:transaction</c> identity, from which cloud import IDs are derived.</summary>
    public static string ImportReceiptKey(string owner, string transactionId) => OwnerPartition(owner) + ":" + transactionId;
    private static string OwnerPartition(string owner) => "OWNER#" + Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(owner)));
    private static string AttemptSort(string attemptId) => "ATTEMPT#" + attemptId;
    private static string ChangeSort(string attemptId, string changeId) => $"CHANGE#{attemptId}#{changeId}";
    private static string Sort(Attributes row) => row.TryGetValue("sk", out var value) && value.S is not null ? value.S : throw Damaged();

    private Attributes AttemptItem(string owner, ExamAttempt attempt)
    {
        var json = ExamJson.Serialize(attempt);
        if (Encoding.UTF8.GetByteCount(json) > MaxRecordBytes) throw new ExamException("EXAM_RECORD_TOO_LARGE", 413);
        return Item(new AttemptRecord { Owner = owner, Version = attempt.Version, UpdatedAt = attempt.UpdatedAt, DataJson = json },
            OwnerPartition(owner), AttemptSort(attempt.Id));
    }

    private Put AttemptVersionPut(string owner, ExamAttempt attempt, int expectedVersion) => new()
    {
        TableName = tableName, Item = AttemptItem(owner, attempt), ConditionExpression = "#version = :version AND #owner = :owner",
        ExpressionAttributeNames = new() { ["#version"] = "version", ["#owner"] = "owner" },
        ExpressionAttributeValues = new()
        {
            [":version"] = new AttributeValue { N = expectedVersion.ToString(CultureInfo.InvariantCulture) }, [":owner"] = new AttributeValue { S = owner },
        },
    };

    private Put CatalogPut(CatalogRecord catalog, CatalogRecord? prior)
    {
        var item = Item(catalog, CatalogPartition, ExamSort(catalog.ExamId));
        if (prior is null) return Create(item);
        var put = new Put
        {
            TableName = tableName, Item = item,
            ExpressionAttributeNames = new() { ["#active"] = "active", ["#revision"] = "revision" },
            ExpressionAttributeValues = new() { [":revision"] = new AttributeValue { S = prior.Revision } },
        };
        if (prior.Active is { } active)
        {
            put.ConditionExpression = "#revision = :revision AND #active = :active";
            put.ExpressionAttributeValues[":active"] = new AttributeValue { BOOL = active };
        }
        else put.ConditionExpression = "#revision = :revision AND attribute_not_exists(#active)";
        return put;
    }

    private Put Create(Attributes item) => new() { TableName = tableName, Item = item, ConditionExpression = "attribute_not_exists(pk)" };

    private static Attributes Item<T>(T record, string pk, string sk)
    {
        var item = CloudDynamo.Item(record, Storage);
        item["pk"] = new AttributeValue { S = pk };
        item["sk"] = new AttributeValue { S = sk };
        return item;
    }

    private static CatalogRecord ReadCatalog(Attributes row) => Read<CatalogRecord>(row) with { ExamId = Sort(row)["EXAM#".Length..], Stored = row };

    /// <summary>Reads a record; a missing or mistyped attribute means damaged storage.</summary>
    private static T Read<T>(Attributes row)
    {
        try { return CloudDynamo.Item<T>(row, Storage); }
        catch (Exception error) when (error is JsonException or InvalidDataException or InvalidOperationException) { throw Damaged(); }
    }

    private static ExamException Damaged() => new("EXAM_ASSET_DAMAGED", 503);

    private async Task<Attributes?> Get(string pk, string sk, CancellationToken ct)
    {
        var result = await dynamo.GetItemAsync(new GetItemRequest
        {
            TableName = tableName, Key = new() { ["pk"] = new AttributeValue { S = pk }, ["sk"] = new AttributeValue { S = sk } }, ConsistentRead = true,
        }, ct);
        return result.Item is { Count: > 0 } ? result.Item : null;
    }

    private async Task<List<Attributes>> Query(string pk, string prefix, CancellationToken ct)
    {
        var rows = new List<Attributes>();
        Attributes? start = null;
        do
        {
            var result = await dynamo.QueryAsync(new QueryRequest
            {
                TableName = tableName, KeyConditionExpression = "#pk = :pk AND begins_with(#sk, :prefix)",
                ExpressionAttributeNames = new() { ["#pk"] = "pk", ["#sk"] = "sk" },
                ExpressionAttributeValues = new() { [":pk"] = new AttributeValue { S = pk }, [":prefix"] = new AttributeValue { S = prefix } },
                ConsistentRead = true, ExclusiveStartKey = start,
            }, ct);
            if (result.Items is not null) rows.AddRange(result.Items);
            start = result.LastEvaluatedKey;
        } while (start is { Count: > 0 });
        return rows;
    }

    private async Task<bool> TryWrite(List<TransactWriteItem> rows, CancellationToken ct)
    {
        try
        {
            await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = rows }, ct);
            return true;
        }
        catch (TransactionCanceledException error) when (error.CancellationReasons is { Count: > 0 } reasons &&
            reasons.All(reason => reason.Code is null or "None" or "ConditionalCheckFailed" or "TransactionConflict")) { return false; }
    }
}
