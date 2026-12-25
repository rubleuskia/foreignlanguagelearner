using Amazon;
using Amazon.Runtime;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Books;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class ArchiveUploadTests : IDisposable
{
    private readonly string file = Path.GetTempFileName();

    public void Dispose() => File.Delete(file);

    [Fact]
    public async Task SmallArchiveGoesUpInOnePut()
    {
        await File.WriteAllBytesAsync(file, new byte[1000]);
        var s3 = new Recorder();
        Assert.Equal("v-put", await ArchiveUpload.Put(s3, "library", "key", file, default));
        Assert.Equal(1, s3.Puts);
        Assert.Empty(s3.Parts);
    }

    [Fact]
    public async Task LargeArchiveGoesUpInPartsCoveringTheWholeFile()
    {
        var length = ArchiveUpload.PartBytes * 2 + 10;
        await using (var stream = File.Create(file)) stream.SetLength(length);
        var s3 = new Recorder();
        Assert.Equal("v-multipart", await ArchiveUpload.Put(s3, "library", "key", file, default));
        Assert.Equal(0, s3.Puts);
        Assert.Equal([(1, 0L, ArchiveUpload.PartBytes), (2, ArchiveUpload.PartBytes, ArchiveUpload.PartBytes), (3, ArchiveUpload.PartBytes * 2, 10L)], s3.Parts);
        Assert.Equal([1, 2, 3], s3.Completed ?? []);
        Assert.False(s3.Aborted);
    }

    [Fact]
    public async Task FailedPartAbortsTheUpload()
    {
        await using (var stream = File.Create(file)) stream.SetLength(ArchiveUpload.PartBytes + 1);
        var s3 = new Recorder { FailPart = 2 };
        await Assert.ThrowsAsync<AmazonS3Exception>(() => ArchiveUpload.Put(s3, "library", "key", file, default));
        Assert.True(s3.Aborted);
        Assert.Null(s3.Completed);
    }

    private sealed class Recorder() : AmazonS3Client(new AmazonS3Config
    {
        DefaultAWSCredentials = new BasicAWSCredentials("test", "test"), RegionEndpoint = RegionEndpoint.EUNorth1,
    })
    {
        public int Puts { get; private set; }
        public List<(int Number, long Position, long Size)> Parts { get; } = [];
        public int[]? Completed { get; private set; }
        public bool Aborted { get; private set; }
        public int? FailPart { get; init; }

        public override Task<PutObjectResponse> PutObjectAsync(PutObjectRequest request, CancellationToken cancellationToken = default)
        {
            Puts++;
            return Task.FromResult(new PutObjectResponse { VersionId = "v-put" });
        }

        public override Task<InitiateMultipartUploadResponse> InitiateMultipartUploadAsync(InitiateMultipartUploadRequest request,
            CancellationToken cancellationToken = default) => Task.FromResult(new InitiateMultipartUploadResponse { UploadId = "upload" });

        public override Task<UploadPartResponse> UploadPartAsync(UploadPartRequest request, CancellationToken cancellationToken = default)
        {
            if (request.PartNumber == FailPart) throw new AmazonS3Exception("Broken pipe");
            Parts.Add((request.PartNumber ?? 0, request.FilePosition ?? 0, request.PartSize ?? 0));
            return Task.FromResult(new UploadPartResponse { ETag = $"e{request.PartNumber}" });
        }

        public override Task<CompleteMultipartUploadResponse> CompleteMultipartUploadAsync(CompleteMultipartUploadRequest request,
            CancellationToken cancellationToken = default)
        {
            Completed = [.. request.PartETags.Select(part => part.PartNumber ?? 0)];
            return Task.FromResult(new CompleteMultipartUploadResponse { VersionId = "v-multipart" });
        }

        public override Task<AbortMultipartUploadResponse> AbortMultipartUploadAsync(AbortMultipartUploadRequest request,
            CancellationToken cancellationToken = default)
        {
            Aborted = true;
            return Task.FromResult(new AbortMultipartUploadResponse());
        }
    }
}
