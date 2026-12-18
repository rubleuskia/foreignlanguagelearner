using System.Text.Json;
using System.Security.Cryptography;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment;

internal sealed partial class AlignmentArtifacts(IAmazonS3 s3, string bucket)
{
    public string Bucket => bucket;

    public async Task<string> StartUpload(string key, string sha, CancellationToken cancellation)
    {
        var request = new InitiateMultipartUploadRequest { BucketName = bucket, Key = key, ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256 };
        request.Metadata["declared-sha256"] = sha;
        var result = await s3.InitiateMultipartUploadAsync(request, cancellation);
        return result.UploadId;
    }

    public async Task<JsonObject> PartUrl(string key, string upload, int part, long bytes, long now)
    {
        var request = new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = key, UploadId = upload, PartNumber = part, Verb = HttpVerb.PUT,
            Expires = DateTimeOffset.FromUnixTimeSeconds(now + AlignmentRequest.SignedLifetime).UtcDateTime,
        };
        request.Headers.ContentLength = bytes;
        return new JsonObject
        {
            ["part_number"] = part, ["url"] = await s3.GetPreSignedURLAsync(request),
            ["headers"] = new JsonObject { ["content-length"] = bytes.ToString(System.Globalization.CultureInfo.InvariantCulture) },
        };
    }

    public async Task<JsonObject> TextUrl(string key, string digest, long now)
    {
        var checksum = Convert.ToBase64String(Convert.FromHexString(digest));
        const string mime = "text/plain; charset=utf-8";
        var request = new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = key, Verb = HttpVerb.PUT, ContentType = mime,
            Expires = DateTimeOffset.FromUnixTimeSeconds(now + AlignmentRequest.SignedLifetime).UtcDateTime,
        };
        request.Headers["x-amz-checksum-sha256"] = checksum;
        request.Headers["x-amz-server-side-encryption"] = "AES256";
        return new JsonObject
        {
            ["url"] = await s3.GetPreSignedURLAsync(request), ["headers"] = new JsonObject
            {
                ["content-type"] = mime, ["x-amz-checksum-sha256"] = checksum, ["x-amz-server-side-encryption"] = "AES256",
            },
        };
    }

    public async Task<IReadOnlyList<(int Number, string Etag, long Size)>> ListParts(string key, string upload, CancellationToken cancellation)
    {
        var result = new List<(int, string, long)>();
        var request = new ListPartsRequest { BucketName = bucket, Key = key, UploadId = upload };
        do
        {
            var response = await s3.ListPartsAsync(request, cancellation);
            foreach (var part in response.Parts ?? [])
                if (part.PartNumber is { } number && part.Size is { } size) result.Add((number, part.ETag, size));
            if (response.IsTruncated != true) return result;
            request.PartNumberMarker = response.NextPartNumberMarker?.ToString(System.Globalization.CultureInfo.InvariantCulture);
        } while (request.PartNumberMarker is not null);
        return result;
    }

    public async Task<string> FinishUpload(string key, string upload, (int Number, string Etag)[] parts, CancellationToken cancellation)
    {
        var response = await s3.CompleteMultipartUploadAsync(new CompleteMultipartUploadRequest
        {
            BucketName = bucket, Key = key, UploadId = upload,
            PartETags = parts.Select(part => new PartETag(part.Number, part.Etag)).ToList(),
        }, cancellation);
        return Version(response.VersionId);
    }

    public Task<GetObjectMetadataResponse> Head(string key, string? version, CancellationToken cancellation) =>
        s3.GetObjectMetadataAsync(new GetObjectMetadataRequest
        {
            BucketName = bucket, Key = key, VersionId = version, ChecksumMode = ChecksumMode.ENABLED,
        }, cancellation);

    public Task<string> DownloadUrl(string key, string version, long now, long remaining) => s3.GetPreSignedURLAsync(new GetPreSignedUrlRequest
    {
        BucketName = bucket, Key = key, VersionId = Version(version),
        Expires = DateTimeOffset.FromUnixTimeSeconds(now + Math.Min(AlignmentRequest.SignedLifetime, remaining)).UtcDateTime,
    });

    public static string Version(string? version) => string.IsNullOrEmpty(version) || version == "null"
        ? throw new AlignmentError("INFRASTRUCTURE_FAILURE", "Versioned input is required.", 500) : version;

    public async Task Download(JsonObject input, string local, long limit, CancellationToken cancellation)
    {
        var expectedSize = input.Number("size_bytes");
        if (expectedSize <= 0 || expectedSize > limit) throw new WorkerError("INPUT_TOO_LARGE");
        var version = Version(input.Text("version_id"));
        using var response = await s3.GetObjectAsync(new GetObjectRequest { BucketName = bucket, Key = input.Text("key"), VersionId = version }, cancellation);
        if (response.VersionId != version || response.ContentLength != expectedSize) throw new WorkerError("CHECKSUM_MISMATCH");
        await using var target = File.Create(local);
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        var buffer = new byte[128 * 1024];
        long total = 0;
        while (true)
        {
            var read = await response.ResponseStream.ReadAsync(buffer, cancellation);
            if (read == 0) break;
            total += read;
            if (total > expectedSize) throw new WorkerError("CHECKSUM_MISMATCH");
            hash.AppendData(buffer.AsSpan(0, read));
            await target.WriteAsync(buffer.AsMemory(0, read), cancellation);
        }
        if (total != expectedSize || Convert.ToHexStringLower(hash.GetHashAndReset()) != input.Text("sha256"))
            throw new WorkerError("CHECKSUM_MISMATCH");
    }

    public async Task<JsonObject> PublishFile(string id, string name, string local, CancellationToken cancellation)
    {
        await using var source = File.OpenRead(local);
        if (source.Length == 0 || source.Length >= 10_000_000) throw new WorkerError("OUTPUT_TOO_LARGE");
        var size = source.Length;
        var digest = await SHA256.HashDataAsync(source, cancellation);
        source.Position = 0;
        var key = $"jobs/{id}/attempt/1/{name}";
        var output = await s3.PutObjectAsync(new PutObjectRequest
        {
            BucketName = bucket, Key = key, InputStream = source, ChecksumSHA256 = Convert.ToBase64String(digest),
            ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256,
        }, cancellation);
        return new JsonObject
        {
            ["key"] = key, ["version_id"] = Version(output.VersionId), ["size_bytes"] = size, ["sha256"] = Convert.ToHexStringLower(digest),
        };
    }

    public async Task<(string Key, string Version)> PublishJson(string id, string name, JsonObject body, CancellationToken cancellation)
    {
        var key = $"jobs/{id}/attempt/1/{name}";
        var output = await s3.PutObjectAsync(new PutObjectRequest
        {
            BucketName = bucket, Key = key, ContentBody = body.ToJsonString() + "\n", ContentType = "application/json",
            ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256,
        }, cancellation);
        return (key, Version(output.VersionId));
    }

    public async Task<JsonObject> Read(string key, string version, CancellationToken cancellation)
    {
        using var response = await s3.GetObjectAsync(new GetObjectRequest { BucketName = bucket, Key = key, VersionId = version }, cancellation);
        if (response.VersionId != version || response.ContentLength is <= 0 or > 10_000_000) throw Invalid();
        return (await JsonNode.ParseAsync(response.ResponseStream, cancellationToken: cancellation)) as JsonObject ?? throw Invalid();
    }

    public async Task<JsonObject> Validate(JsonObject job, string key, string version, CancellationToken cancellation)
    {
        var id = job.Text("job_id");
        var prefix = $"jobs/{id}/attempt/1/";
        if (!key.StartsWith(prefix, StringComparison.Ordinal) || string.IsNullOrEmpty(version) || version == "null") throw Invalid();
        var manifest = await Read(key, version, cancellation);
        string[] fields = ["schema_version", "job_id", "attempt", "profile_id", "image_digest", "inputs", "artifacts", "requires_review", "counts"];
        if (manifest.ContainsKey("language")) fields = [.. fields, "language"];
        if (!Fields(manifest, fields) || manifest.Number("schema_version") != 1 || manifest.Number("attempt") != 1 ||
            manifest.Text("job_id") != id || manifest.Text("profile_id") != job.Text("profile_id") || string.IsNullOrEmpty(manifest.Text("image_digest")) ||
            (manifest.ContainsKey("language") && manifest.Text("language") != job.Text("language")))
            throw Invalid();
        var expected = new JsonObject
        {
            ["audio"] = new JsonObject { ["version_id"] = job.Copy("audio_version_id"), ["sha256"] = job.Copy("expected_audio_sha256") },
            ["text"] = new JsonObject { ["version_id"] = job.Copy("text_version_id"), ["sha256"] = job.Copy("expected_text_sha256") },
        };
        if (!JsonNode.DeepEquals(manifest["inputs"], expected) || manifest["artifacts"] is not JsonObject artifacts ||
            !Fields(artifacts, ["srt", "vtt", "json"]) || manifest["counts"] is not JsonObject counts ||
            counts.Any(pair => pair.Value is not JsonValue value || !value.TryGetValue<long>(out var count) || count < 0) ||
            manifest["requires_review"]?.GetValueKind() is not (JsonValueKind.True or JsonValueKind.False)) throw Invalid();
        foreach (var (_, entry) in artifacts)
        {
            if (entry is not JsonObject artifact || !Fields(artifact, ["key", "version_id", "size_bytes", "sha256"])) throw Invalid();
            var path = artifact.Text("key");
            var pin = artifact.Text("version_id");
            var length = artifact.Number("size_bytes");
            var sha = artifact.Text("sha256");
            if (!path.StartsWith(prefix, StringComparison.Ordinal) || string.IsNullOrEmpty(pin) || pin == "null" ||
                length is <= 0 or >= 10_000_000 || !Sha().IsMatch(sha)) throw Invalid();
            var metadata = await s3.GetObjectMetadataAsync(new GetObjectMetadataRequest
            {
                BucketName = bucket, Key = path, VersionId = pin, ChecksumMode = ChecksumMode.ENABLED,
            }, cancellation);
            if (metadata.VersionId != pin || metadata.ContentLength != length ||
                metadata.ChecksumSHA256 != Convert.ToBase64String(Convert.FromHexString(sha))) throw Invalid();
        }
        return new JsonObject
        {
            ["manifest_key"] = key, ["manifest_version_id"] = version, ["requires_review"] = manifest.Copy("requires_review"),
            ["counts"] = counts.DeepClone(), ["artifacts"] = artifacts.DeepClone(),
        };
    }

    public async Task Delete(string prefix, IReadOnlySet<string>? preserved, CancellationToken cancellation)
    {
        var request = new ListVersionsRequest { BucketName = bucket, Prefix = prefix };
        do
        {
            var page = await s3.ListVersionsAsync(request, cancellation);
            var versions = (page.Versions ?? []).Where(item => !string.IsNullOrEmpty(item.Key) &&
                !string.IsNullOrEmpty(item.VersionId) && preserved?.Contains(item.Key) != true)
                .Select(item => new KeyVersion { Key = item.Key, VersionId = item.VersionId }).ToArray();
            foreach (var batch in versions.Chunk(1000))
            {
                var deletion = await s3.DeleteObjectsAsync(new DeleteObjectsRequest { BucketName = bucket, Objects = batch.ToList(), Quiet = true }, cancellation);
                if (deletion.DeleteErrors is { Count: > 0 }) throw new IOException("S3 did not delete all requested alignment versions");
            }
            if (page.IsTruncated != true) return;
            request.KeyMarker = page.NextKeyMarker;
            request.VersionIdMarker = page.NextVersionIdMarker;
        } while (!string.IsNullOrEmpty(request.KeyMarker));
    }

    public Task Abort(string key, string uploadId, CancellationToken cancellation) =>
        s3.AbortMultipartUploadAsync(new AbortMultipartUploadRequest { BucketName = bucket, Key = key, UploadId = uploadId }, cancellation);

    private static bool Fields(JsonObject value, string[] fields) => value.Count == fields.Length && fields.All(value.ContainsKey);
    private static CloudException Invalid() => new("INFRASTRUCTURE_FAILURE", 500);
    [GeneratedRegex(@"\A[0-9a-f]{64}\z")]
    private static partial Regex Sha();
}
