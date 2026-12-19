using System.Globalization;
using System.Net;
using System.Security.Cryptography;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using Amazon.DynamoDBv2;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams.Authoring;
using ForeignLanguageLearner.Exams.Packages;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

namespace ForeignLanguageLearner.Exams.Aws;

/// <summary>Explicit administrative publication. Revisions and receipts are committed atomically after versioned upload.</summary>
public sealed class CloudPublication(IAmazonDynamoDB dynamo, IAmazonS3 s3, string table, string bucket)
{
    /// <summary>
    /// Identity and catalog data of a revision being registered. <see cref="Exam"/> is the package's exam document as published (its
    /// catalog entry and public sources are read from it).
    /// </summary>
    public sealed record Revision(string ExamId, string RevisionId, string ManifestDigest, JsonObject Exam, string? Variant, PackageSummaryDocument? AdminSummary);

    private readonly ExamTable records = new(dynamo, table);

    /// <summary>Publishes a package directory (CLI): uploads every artifact, then registers the revision.</summary>
    public Task<ImportResult> Publish(string owner, ImportPackage package, string transactionId, string digest, CancellationToken ct, string? variant = null)
    {
        if (package.ManifestDigest != digest) throw new ExamException("EXAM_IMPORT_DIGEST_CONFLICT", 409);
        return Register(owner, new Revision(package.ExamId, package.Revision, digest, package.Exam, variant, Summary(package)), transactionId, async prefix =>
        {
            var artifacts = new Dictionary<string, StoredObject>(StringComparer.Ordinal);
            foreach (var artifact in package.Artifacts)
                artifacts[artifact.Path] = await Upload(prefix + artifact.Path, ImportPackage.RelativeFile(package.Root, artifact.Path), artifact.Sha256, artifact.Bytes, ct);
            var manifest = ImportPackage.RelativeFile(package.Root, "artifact-manifest.json");
            artifacts["artifact-manifest.json"] = await Upload(prefix + "artifact-manifest.json", manifest, Digest(manifest), new FileInfo(manifest).Length, ct);
            if (ImportPackage.Load(package.Root).ManifestDigest != digest)
                throw new ExamException("EXAM_PACKAGE_CHANGED_DURING_IMPORT", 409);
            return artifacts;
        }, ct);
    }

    /// <summary>
    /// Registers a revision: the upload callback stores every artifact under the given prefix and returns
    /// pinned object descriptors by path; then the revision row, catalog entry and receipt are written atomically.
    /// </summary>
    public async Task<ImportResult> Register(string owner, Revision identity, string transactionId,
        Func<string, Task<Dictionary<string, StoredObject>>> upload, CancellationToken ct)
    {
        ValidateOwner(owner);
        transactionId = Guid.TryParse(transactionId, out var guid) ? guid.ToString() : throw new ExamException("INVALID_EXAM_UUID");
        var digest = identity.ManifestDigest;
        var examId = identity.ExamId;
        var revision = identity.RevisionId;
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
            if (existing is null && uploaded is null)
            {
                var artifacts = await upload($"exams/{examId}/{revision}/{digest}/");
                uploaded = new RevisionRecord
                {
                    ExamId = examId, Revision = revision, ManifestDigest = digest,
                    ExamObject = artifacts["exam.json"], ManifestObject = artifacts["artifact-manifest.json"],
                    PublicAssets = ExamPaper.Read(identity.Exam).Sources.Where(source => source.IsPublic).ToDictionary(source => source.Id, source => artifacts[source.Path]),
                    CreatedAt = DateTimeOffset.UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture),
                    AudioObject = artifacts.GetValueOrDefault("audio.json"),
                    Variant = identity.Variant, AdminSummary = identity.AdminSummary,
                };
            }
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
                catalog = new CatalogRecord { ExamId = examId, Revision = revision, Summary = ImportPackage.CatalogEntry(identity.Exam), Active = old?.Active == true };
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

    private async Task<StoredObject> Upload(string key, string path, string digest, long bytes, CancellationToken ct)
    {
        var checksum = Convert.ToBase64String(Convert.FromHexString(digest));
        string? version = null;
        using var stream = File.OpenRead(path);
        if (stream.Length != bytes) throw new ExamException("EXAM_ARTIFACT_MISMATCH");
        var request = new PutObjectRequest
        {
            BucketName = bucket, Key = key, InputStream = stream, ContentType = ContentType(path),
            ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256, IfNoneMatch = "*",
            ChecksumAlgorithm = ChecksumAlgorithm.SHA256, ChecksumSHA256 = checksum,
        };
        request.Metadata["sha256"] = digest;
        try { version = (await s3.PutObjectAsync(request, ct)).VersionId; }
        catch (AmazonS3Exception error) when (error.StatusCode == HttpStatusCode.PreconditionFailed) { }
        return await Pin(key, version, digest, checksum, bytes, ct);
    }

    /// <summary>Copies an immutable object server-side and returns its pinned descriptor.</summary>
    public async Task<StoredObject> Copy(string sourceKey, string? sourceVersion, string key, string digest, long bytes, CancellationToken ct)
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
    public async Task<StoredObject> Put(string key, byte[] content, CancellationToken ct)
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

    /// <summary>Checks the stored object against size, checksum and the written version, and describes it version-pinned.</summary>
    private async Task<StoredObject> Pin(string key, string? version, string digest, string checksum, long bytes, CancellationToken ct)
    {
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

    private static string ContentType(string path) => Path.GetExtension(path).ToLowerInvariant() switch
    {
        ".pdf" => "application/pdf", ".mp3" => "audio/mpeg", ".png" => "image/png", ".jpg" or ".jpeg" => "image/jpeg",
        ".json" => "application/json", ".md" or ".txt" => "text/plain", ".html" => "text/html", ".mjs" or ".js" => "text/javascript", ".css" => "text/css",
        _ => "application/octet-stream",
    };

    private static PackageSummaryDocument Summary(ImportPackage package)
    {
        var quality = Path.Combine(package.Root, "quality-report.json");
        return PackageSummary.Build(package.Exam, package.Audio,
            package.Artifacts.Any(row => row.Path == "quality-report.json") ? JsonNode.Parse(File.ReadAllText(quality)) as JsonObject : null);
    }

    internal static void ValidateOwner(string owner)
    {
        if (string.IsNullOrWhiteSpace(owner) || owner.Length > 256) throw new ExamException("UNAUTHORIZED", 401);
    }
}

/// <summary>Result of <c>set-active</c>.</summary>
public sealed record CatalogActivation(
    [property: JsonPropertyName("exam_id")] string ExamId,
    [property: JsonPropertyName("revision")] string Revision,
    [property: JsonPropertyName("active")] bool Active);
