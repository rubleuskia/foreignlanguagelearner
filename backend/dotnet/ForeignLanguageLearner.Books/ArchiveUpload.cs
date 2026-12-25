using Amazon.S3;
using Amazon.S3.Model;

namespace ForeignLanguageLearner.Books;

/// <summary>
/// Writes a book archive to S3 and returns the version of the new object. An archive above one part goes up as a multipart
/// upload: a long book's archive is over a gigabyte, and one PUT of that size from a home connection takes half an hour and
/// fails as a whole on a dropped connection (`Broken pipe`), while the SDK retries a failed part on its own.
/// </summary>
internal static class ArchiveUpload
{
    internal const long PartBytes = 64L * 1024 * 1024;

    public static async Task<string> Put(IAmazonS3 s3, string bucket, string key, string path, CancellationToken cancellation)
    {
        var length = new FileInfo(path).Length;
        string? version;
        if (length <= PartBytes)
        {
            var put = await s3.PutObjectAsync(new PutObjectRequest
            {
                BucketName = bucket, Key = key, FilePath = path, ContentType = "application/zip",
                ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256,
            }, cancellation);
            version = put.VersionId;
        }
        else version = await PutInParts(s3, bucket, key, path, length, cancellation);
        if (string.IsNullOrEmpty(version) || version == "null") throw new IOException("Book archive needs a version-pinned S3 object");
        return version;
    }

    private static async Task<string?> PutInParts(IAmazonS3 s3, string bucket, string key, string path, long length, CancellationToken cancellation)
    {
        var upload = (await s3.InitiateMultipartUploadAsync(new InitiateMultipartUploadRequest
        {
            BucketName = bucket, Key = key, ContentType = "application/zip", ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256,
        }, cancellation)).UploadId;
        try
        {
            var parts = new List<PartETag>();
            for (var offset = 0L; offset < length; offset += PartBytes)
            {
                var number = parts.Count + 1;
                var part = await s3.UploadPartAsync(new UploadPartRequest
                {
                    BucketName = bucket, Key = key, UploadId = upload, PartNumber = number,
                    FilePath = path, FilePosition = offset, PartSize = Math.Min(PartBytes, length - offset),
                }, cancellation);
                parts.Add(new PartETag(number, part.ETag));
            }
            var done = await s3.CompleteMultipartUploadAsync(new CompleteMultipartUploadRequest
            {
                BucketName = bucket, Key = key, UploadId = upload, PartETags = parts,
            }, cancellation);
            return done.VersionId;
        }
        catch
        {
            await s3.AbortMultipartUploadAsync(new AbortMultipartUploadRequest { BucketName = bucket, Key = key, UploadId = upload }, CancellationToken.None);
            throw;
        }
    }
}
