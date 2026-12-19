using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Exams;

namespace ForeignLanguageLearner.Exams.Aws;

/// <summary>Reads the existing exam table and immutable, version-pinned S3 objects.</summary>
public sealed class DynamoExamStore(IAmazonDynamoDB dynamo, IAmazonS3 s3, string tableName, string bucketName) : IExamStore
{
    private const int MaxMetadataBytes = 16 * 1024 * 1024;
    private const int UrlLifetimeSeconds = 900;
    private readonly ExamTable table = new(dynamo, tableName);

    public async Task<ActiveExam?> GetActiveCatalogEntry(string examId, CancellationToken ct) =>
        await table.GetCatalog(examId, ct) is { Active: true } row ? new ActiveExam(examId, row.Revision) : null;

    public async Task<IReadOnlyList<ExamCatalogSummary>> GetActiveCatalog(CancellationToken ct) =>
        (await table.QueryCatalog(ct)).Where(row => row.Active == true).Select(row => row.Summary).ToArray();

    public async Task<ExamRevision?> GetRevision(string examId, string revision, CancellationToken ct)
    {
        var row = await table.GetRevision(examId, revision, ct);
        if (row is null) return null;
        var exam = await LoadJson(row.ExamObject, ct);
        var audio = row.AudioObject is { } descriptor ? await LoadJson(descriptor, ct) : null;
        if (exam["id"]?.GetValue<string>() != examId || exam["revision"]?.GetValue<string>() != revision) throw Damaged();
        if (ExamRevision.ContentFingerprint(exam, audio) != revision) throw Damaged();
        try { return new ExamRevision(exam, audio); }
        catch (JsonException) { throw Damaged(); }
    }

    public async Task<ExamDownload?> GetPublicDownload(string examId, string revision, string sourceId, string mediaType, CancellationToken ct)
    {
        if (sourceId is not ("paper" or "audio")) return null;
        var row = await table.GetRevision(examId, revision, ct);
        if (row is null || !row.PublicAssets.TryGetValue(sourceId, out var descriptor)) return null;
        if (descriptor.VersionId == "null") throw new ExamException("EXAMS_BUCKET_VERSIONING_REQUIRED", 503);
        var head = await s3.GetObjectMetadataAsync(new GetObjectMetadataRequest
        {
            BucketName = bucketName, Key = descriptor.Key, VersionId = descriptor.VersionId, ChecksumMode = ChecksumMode.ENABLED,
        }, ct);
        if (head.ContentLength != descriptor.Bytes || head.VersionId != descriptor.VersionId ||
            head.ChecksumSHA256 != Convert.ToBase64String(Convert.FromHexString(descriptor.Sha256)))
            throw new ExamException("IMMUTABLE_EXAM_ASSET_CONFLICT", 409);
        var url = await s3.GetPreSignedURLAsync(new GetPreSignedUrlRequest
        {
            BucketName = bucketName, Key = descriptor.Key, VersionId = descriptor.VersionId,
            Expires = DateTime.UtcNow.AddSeconds(UrlLifetimeSeconds), ResponseHeaderOverrides = new ResponseHeaderOverrides { ContentType = mediaType },
        });
        return new ExamDownload { Bytes = descriptor.Bytes, Sha256 = descriptor.Sha256, MediaType = mediaType, DownloadUrl = url, ExpiresIn = UrlLifetimeSeconds };
    }

    public async Task<ExamAttempt?> GetAttempt(string owner, string attemptId, CancellationToken ct) =>
        await table.GetAttempt(owner, attemptId, ct) is { } row && row.Owner == owner ? ExamJson.Read<ExamAttempt>(row.DataJson) : null;

    public async Task<IReadOnlyList<string>> ListAttemptIds(string owner, CancellationToken ct) =>
        (await table.QueryAttempts(owner, ct)).Where(row => row.Record.Owner == owner)
            .OrderByDescending(row => row.Record.UpdatedAt, StringComparer.Ordinal).ThenBy(row => row.AttemptId, StringComparer.Ordinal)
            .Select(row => row.AttemptId).ToArray();

    public async Task<string?> GetChangeDigest(string owner, string attemptId, string changeId, CancellationToken ct) =>
        await table.GetChange(owner, attemptId, changeId, ct) is { } row && row.Owner == owner ? row.RequestDigest : null;

    public Task<bool> TryCreateAttempt(string owner, ExamAttempt attempt, CancellationToken ct) => table.TryCreateAttempt(owner, attempt, ct);

    public Task<bool> TryReplaceAttempt(string owner, ExamAttempt attempt, int expectedVersion, CancellationToken ct) =>
        table.TryReplaceAttempt(owner, attempt, expectedVersion, ct);

    public Task<bool> TryCommitChange(string owner, ExamAttempt attempt, int expectedVersion, string changeId, string digest, CancellationToken ct) =>
        table.TryCommitChange(owner, attempt, expectedVersion, changeId, digest, ct);

    /// <summary>Loads a package document (exam or audio JSON) and verifies its pinned size and digest.</summary>
    private async Task<JsonObject> LoadJson(StoredObject descriptor, CancellationToken ct)
    {
        if (descriptor.Bytes < 0 || descriptor.Bytes > MaxMetadataBytes) throw new ExamException("EXAM_METADATA_TOO_LARGE", 413);
        using var response = await s3.GetObjectAsync(new GetObjectRequest { BucketName = bucketName, Key = descriptor.Key, VersionId = descriptor.VersionId }, ct);
        await using var buffer = new MemoryStream();
        var chunk = new byte[81920];
        int read;
        while ((read = await response.ResponseStream.ReadAsync(chunk, ct)) > 0)
        {
            if (buffer.Length + read > MaxMetadataBytes) throw Damaged();
            await buffer.WriteAsync(chunk.AsMemory(0, read), ct);
        }
        var raw = buffer.ToArray();
        if (raw.LongLength != descriptor.Bytes || Convert.ToHexStringLower(SHA256.HashData(raw)) != descriptor.Sha256) throw Damaged();
        try { return JsonNode.Parse(raw) as JsonObject ?? throw Damaged(); }
        catch (JsonException) { throw Damaged(); }
    }

    private static ExamException Damaged() => new("EXAM_ASSET_DAMAGED", 503);
}
