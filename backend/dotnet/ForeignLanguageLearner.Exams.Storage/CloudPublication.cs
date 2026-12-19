using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams.Packages;
using System.Globalization;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.Exams.Packages.ExamPackageValidation;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

namespace ForeignLanguageLearner.Exams.Aws;

/// <summary>Explicit administrative publication. Revisions and receipts are committed atomically after versioned upload.</summary>
public sealed class CloudPublication(IAmazonDynamoDB dynamo, IAmazonS3 s3, string table, string bucket)
{
    /// <summary>Identity and catalog data of a revision being registered.</summary>
    public sealed record Revision(string ExamId, string RevisionId, string ManifestDigest, JsonObject Exam, string? Variant, JsonObject? AdminSummary);

    /// <summary>Publishes a package directory (CLI): uploads every artifact, then registers the revision.</summary>
    public Task<JsonObject> Publish(string owner, ImportPackage package, string transactionId, string digest, CancellationToken ct, string? variant = null)
    {
        if (package.ManifestDigest != digest) throw new ExamException("EXAM_IMPORT_DIGEST_CONFLICT", 409);
        return Register(owner, new Revision(package.ExamId, package.Revision, digest, package.Exam, variant, Summary(package)), transactionId, async prefix =>
        {
            var artifacts = new Dictionary<string, AttributeValue>(StringComparer.Ordinal);
            foreach (var artifact in package.Artifacts)
            {
                var path = Text(artifact, "path");
                artifacts[path] = await Upload(prefix + path, ImportPackage.RelativeFile(package.Root, path),
                    Text(artifact, "sha256"), artifact["bytes"]!.GetValue<long>(), ct);
            }
            var manifest = ImportPackage.RelativeFile(package.Root, "artifact-manifest.json");
            artifacts["artifact-manifest.json"] = await Upload(prefix + "artifact-manifest.json",
                manifest, Digest(manifest), new FileInfo(manifest).Length, ct);
            if (ImportPackage.Load(package.Root).ManifestDigest != digest)
                throw new ExamException("EXAM_PACKAGE_CHANGED_DURING_IMPORT", 409);
            return artifacts;
        }, ct);
    }

    /// <summary>
    /// Registers a revision: the upload callback stores every artifact under the given prefix and returns
    /// pinned object descriptors; then the revision row, catalog entry and receipt are written atomically.
    /// </summary>
    public async Task<JsonObject> Register(string owner, Revision identity, string transactionId,
        Func<string, Task<Dictionary<string, AttributeValue>>> upload, CancellationToken ct)
    {
        ValidateOwner(owner);
        transactionId = Guid.TryParse(transactionId, out var guid) ? guid.ToString() : throw new ExamException("INVALID_EXAM_UUID");
        var digest = identity.ManifestDigest;
        var pk = "OWNER#" + Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(owner)));
        var sk = "IMPORT_TX#" + transactionId;
        var examId = identity.ExamId;
        var revision = identity.RevisionId;
        Dictionary<string, AttributeValue>? uploaded = null;
        for (var attempt = 0; attempt < 8; attempt++)
        {
            var prior = await Get(pk, sk, ct);
            if (prior is not null)
            {
                if (prior["manifest_digest"].S != digest || prior["exam_id"].S != examId)
                    throw new ExamException("IMPORT_TRANSACTION_CONFLICT", 409);
                return JsonNode.Parse(prior["result_json"].S)!.AsObject();
            }
            var existing = await Get("EXAM#" + examId, "REV#" + revision, ct);
            if (existing is null && uploaded is null)
            {
                var prefix = $"exams/{examId}/{revision}/{digest}/";
                var artifacts = await upload(prefix);
                uploaded = new()
                {
                    ["pk"] = S("EXAM#" + examId), ["sk"] = S("REV#" + revision),
                    ["exam_id"] = S(examId), ["revision"] = S(revision), ["manifest_digest"] = S(digest),
                    ["exam_object"] = artifacts["exam.json"], ["manifest_object"] = artifacts["artifact-manifest.json"],
                    ["public_assets"] = new AttributeValue { M = Objects(identity.Exam, "sources").Where(source => Text(source, "id") is "paper" or "audio")
                        .ToDictionary(source => Text(source, "id"), source => artifacts[Text(source, "path")]) },
                    ["created_at"] = S(DateTimeOffset.UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture)),
                };
                if (artifacts.TryGetValue("audio.json", out var audio)) uploaded["audio_object"] = audio;
                if (identity.Variant is not null) uploaded["variant"] = S(identity.Variant);
                if (identity.AdminSummary is not null) uploaded["admin_summary_json"] = S(identity.AdminSummary.ToJsonString());
            }
            var result = new JsonObject
            {
                ["import_id"] = CloudJson.UrlUuid(pk + ":" + transactionId).ToString(),
                ["exam_id"] = examId, ["revision"] = revision, ["manifest_digest"] = digest,
                ["state"] = "committed", ["content_unchanged"] = existing is not null,
            };
            var receipt = new Dictionary<string, AttributeValue>
            {
                ["pk"] = S(pk), ["sk"] = S(sk), ["owner"] = S(owner), ["exam_id"] = S(examId),
                ["manifest_digest"] = S(digest), ["result_json"] = S(result.ToJsonString()),
            };
            var rows = new List<TransactWriteItem> { Put(receipt, null) };
            if (existing is null)
            {
                var old = await Get("CATALOG", "EXAM#" + examId, ct);
                var catalog = new Dictionary<string, AttributeValue>
                {
                    ["pk"] = S("CATALOG"), ["sk"] = S("EXAM#" + examId),
                    ["revision"] = S(revision), ["summary_json"] = S(ImportPackage.CatalogEntry(identity.Exam).ToJsonString()),
                    ["active"] = new AttributeValue { BOOL = old?.GetValueOrDefault("active")?.BOOL == true },
                };
                rows.Add(Put(uploaded!, null));
                rows.Add(Put(catalog, old));
            }
            if (await TryWrite(rows, ct)) return result;
        }
        throw new ExamException("EXAM_IMPORT_CONFLICT", 409);
    }

    public async Task<JsonObject> SetActive(string examId, bool active, CancellationToken ct)
    {
        if (!Regex.IsMatch(examId, "^[A-Za-z0-9][A-Za-z0-9._:-]{0,159}\\z", RegexOptions.CultureInvariant))
            throw new ExamException("INVALID_EXAM_ID");
        for (var attempt = 0; attempt < 8; attempt++)
        {
            var old = await Get("CATALOG", "EXAM#" + examId, ct) ?? throw new ExamException("EXAM_NOT_FOUND", 404);
            var updated = new Dictionary<string, AttributeValue>(old) { ["active"] = new AttributeValue { BOOL = active } };
            if (await TryWrite([Put(updated, old)], ct))
                return new JsonObject { ["exam_id"] = examId, ["revision"] = old["revision"].S, ["active"] = active };
        }
        throw new ExamException("EXAM_CATALOG_CONFLICT", 409);
    }

    private async Task<AttributeValue> Upload(string key, string path, string digest, long bytes, CancellationToken ct)
    {
        var checksum = Convert.ToBase64String(Convert.FromHexString(digest));
        string? version = null;
        using var stream = File.OpenRead(path);
        if (stream.Length != bytes) throw new ExamException("EXAM_ARTIFACT_MISMATCH");
        var request = new PutObjectRequest
        {
            BucketName = bucket, Key = key, InputStream = stream,
            ContentType = ContentType(path),
            ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256, IfNoneMatch = "*",
            ChecksumAlgorithm = ChecksumAlgorithm.SHA256, ChecksumSHA256 = checksum,
        };
        request.Metadata["sha256"] = digest;
        try { version = (await s3.PutObjectAsync(request, ct)).VersionId; }
        catch (AmazonS3Exception error) when (error.StatusCode == HttpStatusCode.PreconditionFailed) { }
        var head = await s3.GetObjectMetadataAsync(new GetObjectMetadataRequest
        {
            BucketName = bucket, Key = key, VersionId = version, ChecksumMode = ChecksumMode.ENABLED,
        }, ct);
        if (head.ContentLength != bytes || head.ChecksumSHA256 != checksum || version is not null && head.VersionId != version)
            throw new ExamException("IMMUTABLE_EXAM_ASSET_CONFLICT", 409);
        if (string.IsNullOrEmpty(head.VersionId) || head.VersionId == "null")
            throw new ExamException("EXAMS_BUCKET_VERSIONING_REQUIRED", 503);
        return new AttributeValue { M = new Dictionary<string, AttributeValue>
        {
            ["key"] = S(key), ["version_id"] = S(head.VersionId), ["sha256"] = S(digest), ["bytes"] = new() { N = bytes.ToString(CultureInfo.InvariantCulture) },
        } };
    }

    /// <summary>Copies an immutable object server-side and returns its pinned descriptor.</summary>
    public async Task<AttributeValue> Copy(string sourceKey, string? sourceVersion, string key, string digest, long bytes, CancellationToken ct)
    {
        var checksum = Convert.ToBase64String(Convert.FromHexString(digest));
        var copy = await s3.CopyObjectAsync(new CopyObjectRequest
        {
            SourceBucket = bucket, SourceKey = sourceKey, SourceVersionId = sourceVersion, DestinationBucket = bucket, DestinationKey = key,
            ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256, ChecksumAlgorithm = ChecksumAlgorithm.SHA256,
        }, ct);
        return await Pin(key, copy.VersionId, digest, checksum, bytes, ct);
    }

    /// <summary>Uploads bytes once (If-None-Match) and returns the pinned descriptor.</summary>
    public async Task<AttributeValue> Put(string key, byte[] content, CancellationToken ct)
    {
        var digest = Convert.ToHexStringLower(SHA256.HashData(content));
        var checksum = Convert.ToBase64String(Convert.FromHexString(digest));
        string? version = null;
        var request = new PutObjectRequest
        {
            BucketName = bucket, Key = key, InputStream = new MemoryStream(content), ContentType = ContentType(key),
            ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256, IfNoneMatch = "*",
            ChecksumAlgorithm = ChecksumAlgorithm.SHA256, ChecksumSHA256 = checksum,
        };
        request.Metadata["sha256"] = digest;
        try { version = (await s3.PutObjectAsync(request, ct)).VersionId; }
        catch (AmazonS3Exception error) when (error.StatusCode == HttpStatusCode.PreconditionFailed) { }
        return await Pin(key, version, digest, checksum, content.LongLength, ct);
    }

    private async Task<AttributeValue> Pin(string key, string? version, string digest, string checksum, long bytes, CancellationToken ct)
    {
        var head = await s3.GetObjectMetadataAsync(new GetObjectMetadataRequest
        {
            BucketName = bucket, Key = key, VersionId = version, ChecksumMode = ChecksumMode.ENABLED,
        }, ct);
        if (head.ContentLength != bytes || head.ChecksumSHA256 != checksum || version is not null && head.VersionId != version)
            throw new ExamException("IMMUTABLE_EXAM_ASSET_CONFLICT", 409);
        if (string.IsNullOrEmpty(head.VersionId) || head.VersionId == "null")
            throw new ExamException("EXAMS_BUCKET_VERSIONING_REQUIRED", 503);
        return new AttributeValue { M = new Dictionary<string, AttributeValue>
        {
            ["key"] = S(key), ["version_id"] = S(head.VersionId), ["sha256"] = S(digest), ["bytes"] = new() { N = bytes.ToString(CultureInfo.InvariantCulture) },
        } };
    }

    private static string ContentType(string path) => Path.GetExtension(path).ToLowerInvariant() switch
    {
        ".pdf" => "application/pdf", ".mp3" => "audio/mpeg", ".png" => "image/png", ".jpg" or ".jpeg" => "image/jpeg",
        ".json" => "application/json", ".md" or ".txt" => "text/plain", ".html" => "text/html", ".mjs" or ".js" => "text/javascript", ".css" => "text/css",
        _ => "application/octet-stream",
    };

    private static JsonObject Summary(ImportPackage package)
    {
        var quality = Path.Combine(package.Root, "quality-report.json");
        return Authoring.PackageSummary.Build(package.Exam, package.Audio,
            package.Artifacts.Any(row => Text(row, "path") == "quality-report.json") ? JsonNode.Parse(File.ReadAllText(quality)) as JsonObject : null);
    }

    internal static void ValidateOwner(string owner)
    {
        if (string.IsNullOrWhiteSpace(owner) || owner.Length > 256) throw new ExamException("UNAUTHORIZED", 401);
    }

    private async Task<Dictionary<string, AttributeValue>?> Get(string pk, string sk, CancellationToken ct)
    {
        var result = await dynamo.GetItemAsync(new GetItemRequest
        {
            TableName = table, ConsistentRead = true, Key = new() { ["pk"] = S(pk), ["sk"] = S(sk) },
        }, ct);
        return result.Item is { Count: > 0 } ? result.Item : null;
    }

    private TransactWriteItem Put(Dictionary<string, AttributeValue> row, Dictionary<string, AttributeValue>? old)
    {
        var put = new Put { TableName = table, Item = row };
        if (old is null) put.ConditionExpression = "attribute_not_exists(pk)";
        else
        {
            put.ExpressionAttributeNames = new() { ["#active"] = "active", ["#revision"] = "revision" };
            put.ExpressionAttributeValues = new() { [":revision"] = old["revision"] };
            if (old.TryGetValue("active", out var active))
            {
                put.ConditionExpression = "#revision = :revision AND #active = :active";
                put.ExpressionAttributeValues[":active"] = active;
            }
            else put.ConditionExpression = "#revision = :revision AND attribute_not_exists(#active)";
        }
        return new TransactWriteItem { Put = put };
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

    private static AttributeValue S(string value) => new() { S = value };
}
