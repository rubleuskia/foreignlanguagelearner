using System.Collections.Concurrent;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Exams.Authoring;

namespace ForeignLanguageLearner.Exams.Aws;

/// <summary>
/// Packages of the site stack: revisions registered in the exam table with immutable objects in the
/// versioned bucket. Admin publication copies unchanged artifacts server-side (originals never pass
/// through Lambda), uploads the new exam.json, audio.json and artifact-manifest.json, then registers
/// the revision with the same atomic transaction as the CLI import.
/// </summary>
public sealed class CloudPackageSource(IAmazonDynamoDB dynamo, IAmazonS3 s3, string table, string bucket) : IAdminPackageSource
{
    private const int LinkLifetimeSeconds = 900;
    private const int MaxJsonBytes = 16 * 1024 * 1024;
    private static readonly ConcurrentDictionary<string, JsonObject> Summaries = new(StringComparer.Ordinal);
    private readonly DynamoExamStore exams = new(dynamo, s3, table, bucket);
    private readonly CloudPublication publication = new(dynamo, s3, table, bucket);

    public async Task<IReadOnlyList<AdminVariant>> Variants(IReadOnlyList<AdminVariantRecord> adminVariants, CancellationToken ct)
    {
        var result = new List<AdminVariant>();
        foreach (var catalog in await Query("CATALOG", "EXAM#", ct))
        {
            var examId = catalog["sk"].S["EXAM#".Length..];
            foreach (var row in await Query("EXAM#" + examId, "REV#", ct))
            {
                var revision = row["revision"].S;
                var admin = adminVariants.FirstOrDefault(record => record.ExamId == examId && record.Revision == revision);
                var created = row.TryGetValue("created_at", out var at) && DateTimeOffset.TryParse(at.S, CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out var parsed) ? parsed : (DateTimeOffset?)null;
                var variant = admin?.Variant ?? (row.TryGetValue("variant", out var name) && name.S is { Length: > 0 } ? name.S : "store-" + revision[..12]);
                result.Add(new AdminVariant(examId, variant, revision, admin is null ? "store" : "admin", admin?.PublishedAt ?? created, admin?.BasedOn,
                    await Summary(examId, revision, row, ct)));
            }
        }
        return result;
    }

    public async Task<IReadOnlyDictionary<string, string>> PublishedRevisions(CancellationToken ct) =>
        (await Query("CATALOG", "EXAM#", ct)).Where(row => row.GetValueOrDefault("active")?.BOOL == true)
            .ToDictionary(row => row["sk"].S["EXAM#".Length..], row => row["revision"].S, StringComparer.Ordinal);

    public IReadOnlyDictionary<string, string> ReceiptRevisions() => new Dictionary<string, string>();
    public ISet<string> Deferred() => new HashSet<string>(StringComparer.Ordinal);

    public async Task<AdminPackage?> Package(string examId, string revision, IReadOnlyList<AdminVariantRecord> adminVariants, CancellationToken ct)
    {
        var row = await Row(examId, revision, ct);
        if (row is null) return null;
        var content = await exams.GetRevision(examId, revision, ct) ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        var manifest = await Json(row["manifest_object"].M, ct);
        var variant = (await Variants(adminVariants, ct)).First(candidate => candidate.ExamId == examId && candidate.Revision == revision);
        return new AdminPackage(variant, content.Exam, content.Audio, manifest, null);
    }

    public async Task<JsonObject> Asset(string examId, string revision, string path, CancellationToken ct)
    {
        var row = await Row(examId, revision, ct) ?? throw new ExamException("EXAM_REVISION_NOT_FOUND", 404);
        var manifest = await Json(row["manifest_object"].M, ct);
        var artifact = PackageSummary.Objects(manifest, "artifacts").FirstOrDefault(entry => entry["path"]?.ToString() == path)
            ?? throw new ExamException("EXAM_ARTIFACT_NOT_FOUND", 404);
        var mediaType = AdminPackageBuilder.MediaType(path);
        var url = await s3.GetPreSignedURLAsync(new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = Prefix(row) + path, Verb = HttpVerb.GET, Expires = DateTime.UtcNow.AddSeconds(LinkLifetimeSeconds),
            ResponseHeaderOverrides = new ResponseHeaderOverrides { ContentType = mediaType },
        });
        return new JsonObject { ["url"] = url, ["media_type"] = mediaType, ["bytes"] = artifact["bytes"]?.DeepClone(), ["expires_in"] = LinkLifetimeSeconds };
    }

    public async Task<JsonObject> DryRun(AdminPublication admin, CancellationToken ct)
    {
        var (files, _) = await Build(admin, ct);
        var validation = DraftValidation.Diagnose(admin.Exam, admin.Audio);
        if (validation["valid"]?.GetValue<bool>() != true) throw new ExamException("DRAFT_INVALID", 422, validation);
        var revision = admin.Exam["revision"]!.ToString();
        var summary = Packages.ExamPackageValidation.Validate(admin.Exam);
        summary.Remove("grading_modes");
        summary.Remove("source_missing_sections");
        return new JsonObject
        {
            ["import_id"] = ImportId(admin, files.ManifestDigest), ["exam_id"] = admin.ExamId, ["revision"] = revision,
            ["manifest_digest"] = files.ManifestDigest, ["content_digest"] = revision, ["summary"] = summary,
            ["action"] = await Row(admin.ExamId, revision, ct) is null ? "publish_revision" : "unchanged",
            ["errors"] = new JsonArray(), ["warnings"] = new JsonArray("Machine audio ranges retain their review state. Publication requires explicit commit."),
            ["base_revision"] = admin.BaseRevision,
        };
    }

    public async Task<JsonObject> Commit(AdminPublication admin, string importId, string manifestDigest, string transactionId, CancellationToken ct)
    {
        var (files, baseRow) = await Build(admin, ct);
        if (files.ManifestDigest != manifestDigest || ImportId(admin, files.ManifestDigest) != importId)
            throw new ExamException("EXAM_IMPORT_DIGEST_CONFLICT", 409);
        var basePrefix = Prefix(baseRow);
        var identity = new CloudPublication.Revision(admin.ExamId, admin.Exam["revision"]!.ToString(), manifestDigest, admin.Exam, null,
            PackageSummary.Build(admin.Exam, admin.Audio));
        return await publication.Register("admin:" + admin.Actor, identity, transactionId, async prefix =>
        {
            var artifacts = new ConcurrentDictionary<string, AttributeValue>(StringComparer.Ordinal);
            await Parallel.ForEachAsync(PackageSummary.Objects(files.Manifest, "artifacts"), new ParallelOptions { MaxDegreeOfParallelism = 8, CancellationToken = ct },
                async (artifact, token) =>
                {
                    var path = artifact["path"]!.ToString();
                    artifacts[path] = path switch
                    {
                        "exam.json" => await publication.Put(prefix + path, files.Exam, token),
                        "audio.json" => await publication.Put(prefix + path, files.Audio!, token),
                        _ => await publication.Copy(basePrefix + path, null, prefix + path, artifact["sha256"]!.ToString(), artifact["bytes"]!.GetValue<long>(), token),
                    };
                });
            artifacts["artifact-manifest.json"] = await publication.Put(prefix + "artifact-manifest.json", files.ManifestBytes, ct);
            return new Dictionary<string, AttributeValue>(artifacts, StringComparer.Ordinal);
        }, ct);
    }

    private async Task<(AdminPackageBuilder.Files Files, Dictionary<string, AttributeValue> BaseRow)> Build(AdminPublication admin, CancellationToken ct)
    {
        var baseRow = await Row(admin.ExamId, admin.BaseRevision, ct) ?? throw new ExamException("EXAM_REVISION_NOT_FOUND", 404);
        var baseManifest = await Json(baseRow["manifest_object"].M, ct);
        return (AdminPackageBuilder.Build(baseManifest, admin.Exam, admin.Audio), baseRow);
    }

    private static string ImportId(AdminPublication admin, string digest) =>
        new Guid(SHA256.HashData(Encoding.UTF8.GetBytes($"admin-import\n{admin.ExamId}\n{admin.DraftId}\n{admin.Exam["revision"]}\n{digest}"))[..16]).ToString();

    private static string Prefix(Dictionary<string, AttributeValue> row)
    {
        var key = row["exam_object"].M["key"].S;
        return key.EndsWith("exam.json", StringComparison.Ordinal) ? key[..^"exam.json".Length] : throw new ExamException("EXAM_ASSET_DAMAGED", 503);
    }

    private async Task<JsonObject> Summary(string examId, string revision, Dictionary<string, AttributeValue> row, CancellationToken ct)
    {
        if (row.TryGetValue("admin_summary_json", out var stored) && stored.S is { Length: > 0 }) return JsonNode.Parse(stored.S)!.AsObject();
        if (Summaries.TryGetValue(examId + "/" + revision, out var cached)) return cached;
        var content = await exams.GetRevision(examId, revision, ct) ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        return Summaries[examId + "/" + revision] = PackageSummary.Build(content.Exam, content.Audio);
    }

    private async Task<Dictionary<string, AttributeValue>?> Row(string examId, string revision, CancellationToken ct)
    {
        var item = (await dynamo.GetItemAsync(new GetItemRequest
        {
            TableName = table, ConsistentRead = true, Key = new() { ["pk"] = new AttributeValue { S = "EXAM#" + examId }, ["sk"] = new AttributeValue { S = "REV#" + revision } },
        }, ct)).Item;
        return item is { Count: > 0 } ? item : null;
    }

    private async Task<JsonObject> Json(Dictionary<string, AttributeValue> descriptor, CancellationToken ct)
    {
        using var response = await s3.GetObjectAsync(new GetObjectRequest
        {
            BucketName = bucket, Key = descriptor["key"].S, VersionId = descriptor["version_id"].S, ChecksumMode = ChecksumMode.ENABLED,
        }, ct);
        if (response.ContentLength > MaxJsonBytes) throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        using var buffer = new MemoryStream();
        await response.ResponseStream.CopyToAsync(buffer, ct);
        if (Convert.ToHexStringLower(SHA256.HashData(buffer.ToArray())) != descriptor["sha256"].S) throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        return JsonNode.Parse(buffer.ToArray())!.AsObject();
    }

    private async Task<List<Dictionary<string, AttributeValue>>> Query(string pk, string prefix, CancellationToken ct)
    {
        var rows = new List<Dictionary<string, AttributeValue>>();
        Dictionary<string, AttributeValue>? start = null;
        do
        {
            var page = await dynamo.QueryAsync(new QueryRequest
            {
                TableName = table, ConsistentRead = true, ExclusiveStartKey = start, KeyConditionExpression = "pk = :pk AND begins_with(sk, :prefix)",
                ExpressionAttributeValues = new() { [":pk"] = new AttributeValue { S = pk }, [":prefix"] = new AttributeValue { S = prefix } },
            }, ct);
            rows.AddRange(page.Items ?? []);
            start = page.LastEvaluatedKey is { Count: > 0 } next ? next : null;
        } while (start is not null);
        return rows;
    }
}
