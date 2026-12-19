using System.Collections.Concurrent;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Exams.Authoring;
using ForeignLanguageLearner.Exams.Packages;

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
    private static readonly ConcurrentDictionary<string, PackageSummaryDocument> Summaries = new(StringComparer.Ordinal);
    private readonly ExamTable records = new(dynamo, table);
    private readonly DynamoExamStore exams = new(dynamo, s3, table, bucket);
    private readonly CloudPublication publication = new(dynamo, s3, table, bucket);

    public async Task<IReadOnlyList<AdminVariant>> Variants(IReadOnlyList<AdminVariantRecord> adminVariants, CancellationToken ct)
    {
        var result = new List<AdminVariant>();
        foreach (var catalog in await records.QueryCatalog(ct))
        {
            var examId = catalog.ExamId;
            foreach (var row in await records.QueryRevisions(examId, ct))
            {
                var revision = row.Revision;
                var admin = adminVariants.FirstOrDefault(record => record.ExamId == examId && record.Revision == revision);
                var created = DateTimeOffset.TryParse(row.CreatedAt, CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out var parsed) ? parsed : (DateTimeOffset?)null;
                var variant = admin?.Variant ?? (row.Variant is { Length: > 0 } name ? name : "store-" + revision[..12]);
                result.Add(new AdminVariant(examId, variant, revision, admin is null ? VariantOrigin.Store : VariantOrigin.Admin, admin?.PublishedAt ?? created,
                    admin?.BasedOn, await Summary(row, ct)));
            }
        }
        return result;
    }

    public async Task<IReadOnlyDictionary<string, string>> PublishedRevisions(CancellationToken ct) =>
        (await records.QueryCatalog(ct)).Where(row => row.Active == true).ToDictionary(row => row.ExamId, row => row.Revision, StringComparer.Ordinal);

    public IReadOnlyDictionary<string, string> ReceiptRevisions() => new Dictionary<string, string>();
    public ISet<string> Deferred() => new HashSet<string>(StringComparer.Ordinal);

    public async Task<AdminPackage?> Package(string examId, string revision, IReadOnlyList<AdminVariantRecord> adminVariants, CancellationToken ct)
    {
        var row = await records.GetRevision(examId, revision, ct);
        if (row is null) return null;
        var content = await exams.GetRevision(examId, revision, ct) ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        var manifest = await Json(row.ManifestObject, ct);
        var variant = (await Variants(adminVariants, ct)).First(candidate => candidate.ExamId == examId && candidate.Revision == revision);
        return new AdminPackage(variant, content.Exam, content.Audio, manifest, null);
    }

    public async Task<AssetLink> Asset(string examId, string revision, string path, CancellationToken ct)
    {
        var row = await records.GetRevision(examId, revision, ct) ?? throw new ExamException("EXAM_REVISION_NOT_FOUND", 404);
        var artifact = ManifestEntries.Find(await Json(row.ManifestObject, ct), path) ?? throw new ExamException("EXAM_ARTIFACT_NOT_FOUND", 404);
        var mediaType = AdminPackageBuilder.MediaType(path);
        var url = await s3.GetPreSignedURLAsync(new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = Prefix(row) + path, Verb = HttpVerb.GET, Expires = DateTime.UtcNow.AddSeconds(LinkLifetimeSeconds),
            ResponseHeaderOverrides = new ResponseHeaderOverrides { ContentType = mediaType },
        });
        return new AssetLink(url, mediaType, artifact.Bytes, LinkLifetimeSeconds);
    }

    public async Task<AdminDryRunReport> DryRun(AdminPublication admin, CancellationToken ct)
    {
        var (files, _) = await Build(admin, ct);
        var validation = DraftValidation.Diagnose(admin.Exam, admin.Audio);
        if (!validation.Valid) throw new ExamException("DRAFT_INVALID", 422, new DraftInvalidDetails(validation.Valid, validation.Errors));
        var revision = admin.Revision;
        var report = ExamPackageValidation.Check(admin.Exam);
        return new AdminDryRunReport
        {
            ImportId = ImportId(admin, files.ManifestDigest), ExamId = admin.ExamId, Revision = revision,
            ManifestDigest = files.ManifestDigest, ContentDigest = revision, Summary = new ImportSummary(report.SectionCount, report.TaskCount, report.ItemCount),
            Action = await records.GetRevision(admin.ExamId, revision, ct) is null ? "publish_revision" : "unchanged",
            Errors = [], Warnings = ["Machine audio ranges retain their review state. Publication requires explicit commit."],
            BaseRevision = admin.BaseRevision,
        };
    }

    public async Task<ImportResult> Commit(AdminPublication admin, string importId, string manifestDigest, string transactionId, CancellationToken ct)
    {
        var (files, baseRow) = await Build(admin, ct);
        if (files.ManifestDigest != manifestDigest || ImportId(admin, files.ManifestDigest) != importId)
            throw new ExamException("EXAM_IMPORT_DIGEST_CONFLICT", 409);
        var basePrefix = Prefix(baseRow);
        var identity = new CloudPublication.Revision(admin.ExamId, admin.Revision, manifestDigest, admin.Exam, null,
            PackageSummary.Build(admin.Exam, admin.Audio));
        return await publication.Register("admin:" + admin.Actor, identity, transactionId, async prefix =>
        {
            var artifacts = new ConcurrentDictionary<string, StoredObject>(StringComparer.Ordinal);
            await Parallel.ForEachAsync(files.Artifacts, new ParallelOptions { MaxDegreeOfParallelism = 8, CancellationToken = ct },
                async (artifact, token) =>
                {
                    var path = artifact.Path;
                    artifacts[path] = path switch
                    {
                        "exam.json" => await publication.Put(prefix + path, files.Exam, token),
                        "audio.json" => await publication.Put(prefix + path, files.Audio!, token),
                        _ => await publication.Copy(basePrefix + path, null, prefix + path,
                            artifact.Sha256 ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503), artifact.Bytes ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503), token),
                    };
                });
            artifacts["artifact-manifest.json"] = await publication.Put(prefix + "artifact-manifest.json", files.ManifestBytes, ct);
            return new Dictionary<string, StoredObject>(artifacts, StringComparer.Ordinal);
        }, ct);
    }

    private async Task<(AdminPackageBuilder.Files Files, RevisionRecord BaseRow)> Build(AdminPublication admin, CancellationToken ct)
    {
        var baseRow = await records.GetRevision(admin.ExamId, admin.BaseRevision, ct) ?? throw new ExamException("EXAM_REVISION_NOT_FOUND", 404);
        var baseManifest = await Json(baseRow.ManifestObject, ct);
        return (AdminPackageBuilder.Build(baseManifest, admin.Exam, admin.Audio), baseRow);
    }

    private static string ImportId(AdminPublication admin, string digest) =>
        new Guid(SHA256.HashData(Encoding.UTF8.GetBytes($"admin-import\n{admin.ExamId}\n{admin.DraftId}\n{admin.Revision}\n{digest}"))[..16]).ToString();

    private static string Prefix(RevisionRecord row)
    {
        var key = row.ExamObject.Key;
        return key.EndsWith("exam.json", StringComparison.Ordinal) ? key[..^"exam.json".Length] : throw new ExamException("EXAM_ASSET_DAMAGED", 503);
    }

    private async Task<PackageSummaryDocument> Summary(RevisionRecord row, CancellationToken ct)
    {
        if (row.AdminSummary is { } stored) return stored;
        if (Summaries.TryGetValue(row.ExamId + "/" + row.Revision, out var cached)) return cached;
        var content = await exams.GetRevision(row.ExamId, row.Revision, ct) ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        return Summaries[row.ExamId + "/" + row.Revision] = PackageSummary.Build(content.Exam, content.Audio);
    }

    /// <summary>A stored package document, checked against its descriptor; returned as stored (it is shown and edited as it is).</summary>
    private async Task<JsonObject> Json(StoredObject descriptor, CancellationToken ct)
    {
        using var response = await s3.GetObjectAsync(new GetObjectRequest
        {
            BucketName = bucket, Key = descriptor.Key, VersionId = descriptor.VersionId, ChecksumMode = ChecksumMode.ENABLED,
        }, ct);
        if (response.ContentLength > MaxJsonBytes) throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        using var buffer = new MemoryStream();
        await response.ResponseStream.CopyToAsync(buffer, ct);
        if (Convert.ToHexStringLower(SHA256.HashData(buffer.ToArray())) != descriptor.Sha256) throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        return JsonNode.Parse(buffer.ToArray())!.AsObject();
    }
}
