using System.Buffers.Text;
using System.Security.Cryptography;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Books;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// The address of a book archive for one download. It is signed together with a random key that the download sends in a header: the
/// address shows only the header's name, so passed on alone it is refused by S3. The key is stored and logged nowhere. The same app may
/// repeat the request while the address is valid, which resuming a broken download needs.
/// </summary>
internal sealed record DownloadAddress(string Url, DownloadHeaders Headers)
{
    public const int Seconds = 900;

    public static async Task<DownloadAddress> Sign(IAmazonS3 s3, string bucket, string key, string? version, TimeProvider clock)
    {
        var headers = new DownloadHeaders(Base64Url.EncodeToString(RandomNumberGenerator.GetBytes(32)));
        var request = new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = key, VersionId = version, Expires = clock.GetUtcNow().UtcDateTime.AddSeconds(Seconds),
        };
        request.Headers[DownloadHeaders.KeyName] = headers.Key;
        return new DownloadAddress(await s3.GetPreSignedURLAsync(request), headers);
    }
}
