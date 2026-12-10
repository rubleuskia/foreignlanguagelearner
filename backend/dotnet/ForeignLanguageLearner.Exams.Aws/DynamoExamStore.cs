using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Exams;

namespace ForeignLanguageLearner.Exams.Aws;

/// <summary>Reads the existing exam table and immutable, version-pinned S3 objects.</summary>
public sealed class DynamoExamStore(IAmazonDynamoDB dynamo, IAmazonS3 s3, string tableName, string bucketName) : IExamStore
{
    private const int MaxMetadataBytes = 16 * 1024 * 1024;
    private const int MaxRecordBytes = 350 * 1024;
    private const int UrlLifetimeSeconds = 900;

    public async Task<JsonObject?> GetActiveCatalogEntry(string examId, CancellationToken ct)
    {
        var row = await Get("CATALOG", "EXAM#" + examId, ct);
        return IsActive(row) ? new JsonObject { ["id"] = examId, ["revision"] = S(row!, "revision") } : null;
    }

    public async Task<IReadOnlyList<JsonObject>> GetActiveCatalog(CancellationToken ct)
    {
        var rows = await Query("CATALOG", "EXAM#", ct);
        return rows.Where(IsActive).Select(row => ParseObject(S(row, "summary_json"))).ToArray();
    }

    public async Task<ExamRevision?> GetRevision(string examId, string revision, CancellationToken ct)
    {
        var row = await Get("EXAM#" + examId, "REV#" + revision, ct);
        if (row is null) return null;
        var exam = await LoadJson(Map(row, "exam_object"), ct);
        var audio = row.TryGetValue("audio_object", out var descriptor) && descriptor.M is not null ? await LoadJson(descriptor.M, ct) : null;
        if (exam["id"]?.GetValue<string>() != examId || exam["revision"]?.GetValue<string>() != revision) throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        var canonical = (JsonObject)exam.DeepClone(); canonical.Remove("revision");
        if (ExamApplicationService.Fingerprint(new JsonObject { ["exam"] = canonical, ["audio"] = audio?.DeepClone() }) != revision)
            throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        return new ExamRevision(exam, audio);
    }

    public async Task<JsonObject?> GetPublicDownload(string examId, string revision, string sourceId, string mediaType, CancellationToken ct)
    {
        if (sourceId is not ("paper" or "audio")) return null;
        var row = await Get("EXAM#" + examId, "REV#" + revision, ct);
        if (row is null || !Map(row, "public_assets").TryGetValue(sourceId, out var value) || value.M is null) return null;
        var descriptor = value.M;
        var key = S(descriptor, "key"); var version = S(descriptor, "version_id"); var hash = S(descriptor, "sha256");
        var bytes = long.Parse(N(descriptor, "bytes"), CultureInfo.InvariantCulture);
        if (version == "null") throw new ExamException("EXAMS_BUCKET_VERSIONING_REQUIRED", 503);
        var head = await s3.GetObjectMetadataAsync(new GetObjectMetadataRequest { BucketName = bucketName, Key = key, VersionId = version, ChecksumMode = ChecksumMode.ENABLED }, ct);
        if (head.ContentLength != bytes || head.VersionId != version || head.ChecksumSHA256 != Convert.ToBase64String(Convert.FromHexString(hash)))
            throw new ExamException("IMMUTABLE_EXAM_ASSET_CONFLICT", 409);
        var url = await s3.GetPreSignedURLAsync(new GetPreSignedUrlRequest { BucketName = bucketName, Key = key, VersionId = version,
            Expires = DateTime.UtcNow.AddSeconds(UrlLifetimeSeconds), ResponseHeaderOverrides = new ResponseHeaderOverrides { ContentType = mediaType } });
        return new JsonObject { ["bytes"] = bytes, ["sha256"] = hash, ["media_type"] = mediaType, ["download_url"] = url, ["expires_in"] = UrlLifetimeSeconds };
    }

    public async Task<JsonObject?> GetAttempt(string owner, string attemptId, CancellationToken ct)
    {
        var row = await Get(Partition(owner), "ATTEMPT#" + attemptId, ct);
        return row is not null && S(row, "owner") == owner ? ParseObject(S(row, "data_json")) : null;
    }

    public async Task<IReadOnlyList<string>> ListAttemptIds(string owner, CancellationToken ct)
    {
        var rows = await Query(Partition(owner), "ATTEMPT#", ct);
        return rows.Where(row => S(row, "owner") == owner).OrderByDescending(row => S(row, "updated_at"), StringComparer.Ordinal)
            .ThenBy(row => S(row, "sk"), StringComparer.Ordinal).Select(row => S(row, "sk")["ATTEMPT#".Length..]).ToArray();
    }

    public async Task<string?> GetChangeDigest(string owner, string attemptId, string changeId, CancellationToken ct)
    {
        var row = await Get(Partition(owner), $"CHANGE#{attemptId}#{changeId}", ct);
        return row is not null && S(row, "owner") == owner ? S(row, "request_digest") : null;
    }

    public async Task<bool> TryCreateAttempt(string owner, JsonObject attempt, CancellationToken ct)
    {
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest { TableName = tableName, Item = AttemptRow(owner, attempt), ConditionExpression = "attribute_not_exists(pk)" }, ct);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    public async Task<bool> TryReplaceAttempt(string owner, JsonObject attempt, int expectedVersion, CancellationToken ct)
    {
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest { TableName = tableName, Item = AttemptRow(owner, attempt), ConditionExpression = "#version = :version AND #owner = :owner",
                ExpressionAttributeNames = new() { ["#version"] = "version", ["#owner"] = "owner" },
                ExpressionAttributeValues = new() { [":version"] = Number(expectedVersion), [":owner"] = Text(owner) } }, ct);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    public async Task<bool> TryCommitChange(string owner, JsonObject attempt, int expectedVersion, string changeId, string digest, CancellationToken ct)
    {
        var attemptId = attempt["id"]!.GetValue<string>();
        var change = new Dictionary<string, AttributeValue> { ["pk"] = Text(Partition(owner)), ["sk"] = Text($"CHANGE#{attemptId}#{changeId}"), ["owner"] = Text(owner), ["request_digest"] = Text(digest) };
        try
        {
            await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = [
                new TransactWriteItem { Put = new Put { TableName = tableName, Item = AttemptRow(owner, attempt), ConditionExpression = "#version = :version AND #owner = :owner",
                    ExpressionAttributeNames = new() { ["#version"] = "version", ["#owner"] = "owner" },
                    ExpressionAttributeValues = new() { [":version"] = Number(expectedVersion), [":owner"] = Text(owner) } } },
                new TransactWriteItem { Put = new Put { TableName = tableName, Item = change, ConditionExpression = "attribute_not_exists(pk)" } }
            ] }, ct);
            return true;
        }
        catch (TransactionCanceledException error) when (error.CancellationReasons is { Count: > 0 } reasons && reasons.All(reason => reason.Code is null or "None" or "ConditionalCheckFailed" or "TransactionConflict")) { return false; }
    }

    private Dictionary<string, AttributeValue> AttemptRow(string owner, JsonObject data)
    {
        var json = data.ToJsonString();
        if (Encoding.UTF8.GetByteCount(json) > MaxRecordBytes) throw new ExamException("EXAM_RECORD_TOO_LARGE", 413);
        return new() { ["pk"] = Text(Partition(owner)), ["sk"] = Text("ATTEMPT#" + data["id"]!.GetValue<string>()), ["owner"] = Text(owner),
            ["version"] = Number(data["version"]!.GetValue<int>()), ["updated_at"] = Text(data["updated_at"]!.GetValue<string>()), ["data_json"] = Text(json) };
    }

    private async Task<Dictionary<string, AttributeValue>?> Get(string pk, string sk, CancellationToken ct)
    {
        var result = await dynamo.GetItemAsync(new GetItemRequest { TableName = tableName, Key = new() { ["pk"] = Text(pk), ["sk"] = Text(sk) }, ConsistentRead = true }, ct);
        return result.Item is { Count: > 0 } ? result.Item : null;
    }

    private async Task<List<Dictionary<string, AttributeValue>>> Query(string pk, string prefix, CancellationToken ct)
    {
        var rows = new List<Dictionary<string, AttributeValue>>();
        Dictionary<string, AttributeValue>? start = null;
        do
        {
            var result = await dynamo.QueryAsync(new QueryRequest { TableName = tableName, KeyConditionExpression = "#pk = :pk AND begins_with(#sk, :prefix)",
                ExpressionAttributeNames = new() { ["#pk"] = "pk", ["#sk"] = "sk" },
                ExpressionAttributeValues = new() { [":pk"] = Text(pk), [":prefix"] = Text(prefix) }, ConsistentRead = true, ExclusiveStartKey = start }, ct);
            if (result.Items is not null) rows.AddRange(result.Items);
            start = result.LastEvaluatedKey;
        } while (start is { Count: > 0 });
        return rows;
    }

    private async Task<JsonObject> LoadJson(Dictionary<string, AttributeValue> descriptor, CancellationToken ct)
    {
        var length = long.Parse(N(descriptor, "bytes"), CultureInfo.InvariantCulture);
        if (length < 0 || length > MaxMetadataBytes) throw new ExamException("EXAM_METADATA_TOO_LARGE", 413);
        using var response = await s3.GetObjectAsync(new GetObjectRequest { BucketName = bucketName, Key = S(descriptor, "key"), VersionId = S(descriptor, "version_id") }, ct);
        await using var buffer = new MemoryStream();
        var chunk = new byte[81920];
        int read;
        while ((read = await response.ResponseStream.ReadAsync(chunk, ct)) > 0)
        {
            if (buffer.Length + read > MaxMetadataBytes) throw new ExamException("EXAM_ASSET_DAMAGED", 503);
            await buffer.WriteAsync(chunk.AsMemory(0, read), ct);
        }
        var raw = buffer.ToArray();
        if (raw.LongLength != length || Convert.ToHexStringLower(SHA256.HashData(raw)) != S(descriptor, "sha256")) throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        try { return JsonNode.Parse(raw) as JsonObject ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503); }
        catch (System.Text.Json.JsonException) { throw new ExamException("EXAM_ASSET_DAMAGED", 503); }
    }

    private static bool IsActive(Dictionary<string, AttributeValue>? row) => row is not null && row.TryGetValue("active", out var active) && active.BOOL == true;
    private static JsonObject ParseObject(string value) => JsonNode.Parse(value) as JsonObject ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503);
    private static string Partition(string owner) => "OWNER#" + Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(owner)));
    private static string S(Dictionary<string, AttributeValue> item, string key) => item.TryGetValue(key, out var value) && value.S is not null ? value.S : throw new ExamException("EXAM_ASSET_DAMAGED", 503);
    private static string N(Dictionary<string, AttributeValue> item, string key) => item.TryGetValue(key, out var value) && value.N is not null ? value.N : throw new ExamException("EXAM_ASSET_DAMAGED", 503);
    private static Dictionary<string, AttributeValue> Map(Dictionary<string, AttributeValue> item, string key) => item.TryGetValue(key, out var value) && value.M is not null ? value.M : throw new ExamException("EXAM_ASSET_DAMAGED", 503);
    private static AttributeValue Text(string value) => new() { S = value };
    private static AttributeValue Number(int value) => new() { N = value.ToString(CultureInfo.InvariantCulture) };
}
