using Amazon.DynamoDBv2;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams.Aws;
using ForeignLanguageLearner.Exams.Packages;
using Microsoft.AspNetCore.StaticFiles;
using System.Globalization;
using System.Net;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

namespace ForeignLanguageLearner.Exams.Admin;

/// <summary>Explicit administrative publication. Revisions and receipts are committed atomically after versioned upload.</summary>
public sealed class CloudPublication(IAmazonDynamoDB dynamo, IAmazonS3 s3, string table, string bucket)
{
    private static readonly FileExtensionContentTypeProvider ContentTypes = new();

    private readonly ExamTable records = new(dynamo, table);

    public async Task<ImportResult> Publish(string owner, ImportPackage package, string transactionId, string digest, CancellationToken ct)
    {
        LocalExamStore.ValidateOwner(owner);
        transactionId = LocalExamStore.Uuid(transactionId);
        if (package.ManifestDigest != digest) throw new ExamException("EXAM_IMPORT_DIGEST_CONFLICT", 409);
        var examId = package.ExamId;
        var revision = package.Revision;
        RevisionRecord? uploaded = null;
        for (var attempt = 0; attempt < 8; attempt++)
        {
            var prior = await records.GetImportReceipt(owner, transactionId, ct);
            if (prior is not null)
            {
                if (prior.ManifestDigest != digest || prior.ExamId != examId) throw new ExamException("IMPORT_TRANSACTION_CONFLICT", 409);
                return prior.Result;
            }
            var existing = await records.GetRevision(examId, revision, ct);
            if (existing is null && uploaded is null) uploaded = await UploadRevision(package, digest, ct);
            var result = new ImportResult
            {
                ImportId = CloudJson.UrlUuid(ExamTable.ImportReceiptKey(owner, transactionId)).ToString(),
                ExamId = examId, Revision = revision, ManifestDigest = digest, ContentUnchanged = existing is not null,
            };
            var receipt = new ImportReceipt { Owner = owner, ExamId = examId, ManifestDigest = digest, Result = result };
            CatalogRecord? catalog = null, old = null;
            if (existing is null)
            {
                old = await records.GetCatalog(examId, ct);
                catalog = new CatalogRecord { ExamId = examId, Revision = revision, Summary = ImportPackage.CatalogEntry(package.Exam), Active = old?.Active == true };
            }
            if (await records.TryPublish(owner, transactionId, receipt, existing is null ? uploaded : null, catalog, old, ct)) return result;
        }
        throw new ExamException("EXAM_IMPORT_CONFLICT", 409);
    }

    public async Task<CatalogActivation> SetActive(string examId, bool active, CancellationToken ct)
    {
        if (!Regex.IsMatch(examId, "^[A-Za-z0-9][A-Za-z0-9._:-]{0,159}\\z", RegexOptions.CultureInvariant))
            throw new ExamException("INVALID_EXAM_ID");
        for (var attempt = 0; attempt < 8; attempt++)
        {
            var old = await records.GetCatalog(examId, ct) ?? throw new ExamException("EXAM_NOT_FOUND", 404);
            if (await records.TrySetActive(old, active, ct)) return new CatalogActivation(examId, old.Revision, active);
        }
        throw new ExamException("EXAM_CATALOG_CONFLICT", 409);
    }

    /// <summary>Uploads the package's artifacts and manifest, version-pinned, and describes them as the revision record.</summary>
    private async Task<RevisionRecord> UploadRevision(ImportPackage package, string digest, CancellationToken ct)
    {
        var prefix = $"exams/{package.ExamId}/{package.Revision}/{digest}/";
        var artifacts = new Dictionary<string, StoredObject>(StringComparer.Ordinal);
        foreach (var artifact in package.Artifacts)
            artifacts[artifact.Path] = await Upload(prefix + artifact.Path, ImportPackage.RelativeFile(package.Root, artifact.Path), artifact.Sha256, artifact.Bytes, ct);
        var manifest = ImportPackage.RelativeFile(package.Root, "artifact-manifest.json");
        artifacts["artifact-manifest.json"] = await Upload(prefix + "artifact-manifest.json", manifest, Digest(manifest), new FileInfo(manifest).Length, ct);
        if (ImportPackage.Load(package.Root).ManifestDigest != digest)
            throw new ExamException("EXAM_PACKAGE_CHANGED_DURING_IMPORT", 409);
        return new RevisionRecord
        {
            ExamId = package.ExamId, Revision = package.Revision, ManifestDigest = digest,
            ExamObject = artifacts["exam.json"], ManifestObject = artifacts["artifact-manifest.json"],
            PublicAssets = ExamPaper.Read(package.Exam).Sources.Where(source => source.IsPublic).ToDictionary(source => source.Id, source => artifacts[source.Path]),
            CreatedAt = DateTimeOffset.UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture),
            AudioObject = artifacts.GetValueOrDefault("audio.json"),
        };
    }

    private async Task<StoredObject> Upload(string key, string path, string digest, long bytes, CancellationToken ct)
    {
        var checksum = Convert.ToBase64String(Convert.FromHexString(digest));
        string? version = null;
        using var stream = File.OpenRead(path);
        if (stream.Length != bytes) throw new ExamException("EXAM_ARTIFACT_MISMATCH");
        var request = new PutObjectRequest
        {
            BucketName = bucket, Key = key, InputStream = stream,
            ContentType = ContentTypes.TryGetContentType(path, out var type) ? type : "application/octet-stream",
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
        return new StoredObject { Key = key, VersionId = head.VersionId, Sha256 = digest, Bytes = bytes };
    }
}

/// <summary>Result of <c>set-active</c>.</summary>
public sealed record CatalogActivation(
    [property: JsonPropertyName("exam_id")] string ExamId,
    [property: JsonPropertyName("revision")] string Revision,
    [property: JsonPropertyName("active")] bool Active);
