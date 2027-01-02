using System.Globalization;
using System.Text.RegularExpressions;
using Amazon;
using Amazon.Runtime;
using Amazon.S3;
using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class OperatorLibraryTests
{
    [Fact]
    public async Task ADownloadAddressIsSignedWithAKeyItDoesNotShow()
    {
        // The SDK signs addresses with the credentials of the configuration, not with those of the constructor.
        using var s3 = new AmazonS3Client(new AmazonS3Config
        {
            RegionEndpoint = RegionEndpoint.EUNorth1, DefaultAWSCredentials = new BasicAWSCredentials("id", "secret"),
        });
        var first = await DownloadAddress.Sign(s3, "bucket", "library/book.zip", "v1", TimeProvider.System);
        var second = await DownloadAddress.Sign(s3, "bucket", "library/book.zip", "v1", TimeProvider.System);
        var query = new Uri(first.Url).Query;
        // S3 refuses a request without every signed header, so the address alone opens nothing.
        Assert.Contains("X-Amz-SignedHeaders=host%3Bx-download-key", query);
        Assert.Contains("versionId=v1", query);
        Assert.InRange(int.Parse(Regex.Match(query, "X-Amz-Expires=([0-9]+)").Groups[1].Value, CultureInfo.InvariantCulture), 890, 900);
        Assert.Equal(43, first.Headers.Key.Length);
        Assert.DoesNotContain(first.Headers.Key, first.Url);
        Assert.NotEqual(first.Headers.Key, second.Headers.Key);
        Assert.NotEqual(Regex.Match(first.Url, "X-Amz-Signature=[0-9a-f]+").Value, Regex.Match(second.Url, "X-Amz-Signature=[0-9a-f]+").Value);
    }

    [Fact]
    public async Task AMalformedBookIdIsNotFound()
    {
        // The id is checked before any storage access.
        var library = new OperatorLibrary(null!, "bucket", TimeProvider.System);
        Assert.Equal(404, (await Assert.ThrowsAsync<CloudException>(() => library.Download("../lalka", CancellationToken.None))).Status);
    }
}
