using System.Text.Json;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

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

    public async Task<PartUpload> PartUrl(string key, string upload, int part, long bytes, long now)
    {
        var request = new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = key, UploadId = upload, PartNumber = part, Verb = HttpVerb.PUT,
            Expires = DateTimeOffset.FromUnixTimeSeconds(now + AlignmentRequest.SignedLifetime).UtcDateTime,
        };
        request.Headers.ContentLength = bytes;
        return new PartUpload
        {
            PartNumber = part, Url = await s3.GetPreSignedURLAsync(request),
            Headers = new PartUploadHeaders(bytes.ToString(System.Globalization.CultureInfo.InvariantCulture)),
        };
    }

    public async Task<TextUpload> TextUrl(string key, string digest, long now)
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
        return new TextUpload
        {
            Url = await s3.GetPreSignedURLAsync(request),
            Headers = new TextUploadHeaders { ContentType = mime, ChecksumSha256 = checksum, ServerSideEncryption = "AES256" },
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

    public async Task<string> FinishUpload(string key, string upload, IReadOnlyList<SubmittedPart> parts, CancellationToken cancellation)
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

    public async Task Download(ExecutionFile input, string local, long limit, CancellationToken cancellation)
    {
        var expectedSize = input.SizeBytes ?? throw new InvalidDataException("Missing execution input size");
        if (expectedSize <= 0 || expectedSize > limit) throw new WorkerError("INPUT_TOO_LARGE");
        var version = Version(input.VersionId);
        var key = input.Key ?? throw new InvalidDataException("Missing execution input key");
        using var response = await s3.GetObjectAsync(new GetObjectRequest { BucketName = bucket, Key = key, VersionId = version }, cancellation);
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
        if (total != expectedSize || Convert.ToHexStringLower(hash.GetHashAndReset()) != (input.Sha256 ?? throw new InvalidDataException("Missing execution input checksum")))
            throw new WorkerError("CHECKSUM_MISMATCH");
    }

    public async Task<StoredArtifact> PublishFile(string id, string name, string local, CancellationToken cancellation)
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
        return new StoredArtifact { Key = key, VersionId = Version(output.VersionId), SizeBytes = size, Sha256 = Convert.ToHexStringLower(digest) };
    }

    public async Task<(string Key, string Version)> PublishJson<T>(string id, string name, T body, CancellationToken cancellation)
    {
        var key = $"jobs/{id}/attempt/1/{name}";
        var output = await s3.PutObjectAsync(new PutObjectRequest
        {
            BucketName = bucket, Key = key, ContentBody = AlignmentJson.Serialize(body) + "\n", ContentType = "application/json",
            ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256,
        }, cancellation);
        return (key, Version(output.VersionId));
    }

    /// <summary>Reads a pinned worker document (manifest or outcome) of at most 10 MB.</summary>
    public async Task<T> Read<T>(string key, string version, CancellationToken cancellation)
    {
        using var response = await s3.GetObjectAsync(new GetObjectRequest { BucketName = bucket, Key = key, VersionId = version }, cancellation);
        if (response.VersionId != version || response.ContentLength is <= 0 or > 10_000_000) throw Invalid();
        return await JsonSerializer.DeserializeAsync<T>(response.ResponseStream, AlignmentJson.Strict, cancellation) ?? throw Invalid();
    }

    /// <summary>Checks that the manifest belongs to this job and attempt, pins the job's inputs, and that every artifact exists with
    /// the declared version, size and checksum; returns the result fields to store on the job.</summary>
    public async Task<JobResult> Validate(AlignmentJob job, string key, string version, CancellationToken cancellation)
    {
        var id = job.JobId;
        var prefix = $"jobs/{id}/attempt/1/";
        if (!key.StartsWith(prefix, StringComparison.Ordinal) || string.IsNullOrEmpty(version) || version == "null") throw Invalid();
        var manifest = await Read<WorkerManifest>(key, version, cancellation);
        if (manifest.Extra is { Count: > 0 } || manifest.SchemaVersion != 1 || manifest.Attempt != 1 || manifest.JobId != id ||
            manifest.ProfileId != job.ProfileId || string.IsNullOrEmpty(manifest.ImageDigest) || (manifest.HasLanguage && manifest.Language != job.Language))
            throw Invalid();
        if (manifest.Inputs is not { Extra: null or { Count: 0 } } inputs || !Pinned(inputs.Audio, job.AudioVersionId, job.ExpectedAudioSha256) ||
            !Pinned(inputs.Text, job.TextVersionId, job.ExpectedTextSha256) || manifest.Artifacts is not { Count: 3 } artifacts ||
            !new[] { "srt", "vtt", "json" }.All(artifacts.ContainsKey) || manifest.Counts is not { } counts || counts.Values.Any(count => count < 0) ||
            manifest.RequiresReview is not { } review) throw Invalid();
        foreach (var artifact in artifacts.Values)
        {
            if (artifact is not { Extra: null or { Count: 0 }, Key: { } path, VersionId: { } pin, SizeBytes: { } length, Sha256: { } sha } ||
                !path.StartsWith(prefix, StringComparison.Ordinal) || string.IsNullOrEmpty(pin) || pin == "null" ||
                length is <= 0 or >= 10_000_000 || !Sha().IsMatch(sha)) throw Invalid();
            var metadata = await s3.GetObjectMetadataAsync(new GetObjectMetadataRequest
            {
                BucketName = bucket, Key = path, VersionId = pin, ChecksumMode = ChecksumMode.ENABLED,
            }, cancellation);
            if (metadata.VersionId != pin || metadata.ContentLength != length ||
                metadata.ChecksumSHA256 != Convert.ToBase64String(Convert.FromHexString(sha))) throw Invalid();
        }
        return new JobResult { ManifestKey = key, ManifestVersionId = version, RequiresReview = review, Counts = counts, Artifacts = artifacts };

        static bool Pinned(InputPin? pin, string? versionId, string sha256) =>
            pin is { Extra: null or { Count: 0 } } && pin.VersionId == versionId && pin.Sha256 == sha256;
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

    private static CloudException Invalid() => new("INFRASTRUCTURE_FAILURE", 500);
    [GeneratedRegex(@"\A[0-9a-f]{64}\z")]
    private static partial Regex Sha();
}
