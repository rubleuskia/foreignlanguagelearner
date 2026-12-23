using System.IO.Compression;
using System.Net;
using System.Text;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

/// <summary>Shared S3 copy of provider media, keyed by book, source version and file, so a retried import does not download again.</summary>
internal sealed record SourceCache(IAmazonS3 S3, string Bucket);

/// <summary>
/// Downloads a catalog book's text, narration and cover from the provider and stages them as one alignment input archive.
/// The cloud worker passes its <see cref="SourceCache"/>; a local run without one downloads straight from the provider.
/// </summary>
internal sealed class CatalogStaging(WolneLekturySource source, SourceCache? cache)
{
    private const int TextLimit = 10_000_000;

    public async Task<string> StageBook(CatalogBook book, string root, Func<BookJobStatus, int, Task> progress, CancellationToken cancellation)
    {
        var spec = book.Source;
        var tracks = spec.Tracks;
        if (tracks.Count > BookPackage.MaxTracks) throw new CloudException("TRACK_LIMIT_EXCEEDED");
        var limit = BookInputLimits.Catalog.Archive;
        var records = spec.Validators;
        var validators = records.GroupBy(value => value.Url, StringComparer.Ordinal)
            .ToDictionary(group => group.Key, group => group.First(), StringComparer.Ordinal);
        if (records.Sum(validator => validator.Bytes) > limit)
            throw new CloudException("INPUT_TOO_LARGE", 413);
        var input = Directory.CreateDirectory(Path.Combine(root, "source")).FullName;
        var format = spec.TextFormat;
        if (format is not ("txt" or "epub")) throw new CloudException("INVALID_TEXT");
        var text = $"text.{format}";
        var definitions = new List<(string Url, string Name)> { (spec.Text, text) };
        for (var index = 0; index < tracks.Count; index++) definitions.Add((tracks[index].Url, $"audio/{index + 1:000}.mp3"));
        long used = 0;
        var hashes = new List<ProvenanceFile>();
        for (var index = 0; index < definitions.Count; index++)
        {
            var (url, name) = definitions[index];
            var path = Path.Combine(input, name);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            var key = $"sources/{book.Id}/{book.SourceVersion}/{name}";
            var remaining = Math.Min(limit - used, index == 0 ? TextLimit : limit);
            var (bytes, hash) = await FromCacheOrSource(url, path, key, remaining, validators.GetValueOrDefault(url), cancellation);
            used += bytes;
            hashes.Add(new ProvenanceFile(name, hash));
            await progress(BookJobStatus.Downloading, 10 + 4 * (index + 1) / definitions.Count);
        }
        var provenance = new BookProvenance
        {
            Url = book.SourceUrl, Title = book.Title, Author = book.Author, SourceVersion = book.SourceVersion, Files = hashes, Narration = tracks,
        };
        if (format == "txt")
        {
            var path = Path.Combine(input, text);
            var original = (await File.ReadAllTextAsync(path, new UTF8Encoding(false, true), cancellation)).Replace("\r\n", "\n").Replace('\r', '\n');
            var notice = original.LastIndexOf("\n-----\nTa lektura, podobnie jak", StringComparison.Ordinal);
            if (notice >= 0)
            {
                provenance.OriginalNotices = original[notice..];
                original = original[..notice];
            }
            await File.WriteAllTextAsync(path, original, cancellation);
        }
        else provenance.OriginalTextUrl = spec.Text;
        if (book.CoverUrl is { Length: > 0 } cover && Path.GetExtension(cover) is ".jpg" or ".jpeg" or ".png")
        {
            var file = Path.Combine(input, "cover.jpg");
            try { await source.Download(cover, file, Math.Min(2_000_000, limit - used), null, cancellation); }
            catch (Exception error) when (error is CloudException or HttpRequestException or IOException) { File.Delete(file); }
        }
        await File.WriteAllTextAsync(Path.Combine(input, "provenance.json"), BookJson.Serialize(provenance), cancellation);
        await File.WriteAllTextAsync(Path.Combine(input, "input.json"), BookJson.Serialize(new BookInputManifest
        {
            Audio = definitions.Skip(1).Select(item => item.Name).ToArray(), Text = text,
        }), cancellation);
        var archive = Path.Combine(root, "input.zip");
        // Stored, not deflated: MP3 does not compress and a long book would spend minutes on it.
        ZipFile.CreateFromDirectory(input, archive, CompressionLevel.NoCompression, includeBaseDirectory: false);
        if (new FileInfo(archive).Length > limit) throw new CloudException("INPUT_TOO_LARGE", 413);
        return archive;
    }

    private async Task<(long Bytes, string Sha256)> FromCacheOrSource(string url, string path, string key, long limit,
        SourceValidator? expected, CancellationToken cancellation)
    {
        if (cache is null) return await source.Download(url, path, limit, expected, cancellation);
        var (s3, cacheBucket) = cache;
        GetObjectResponse? cached = null;
        try { cached = await s3.GetObjectAsync(cacheBucket, key, cancellation); }
        catch (AmazonS3Exception error) when (error.StatusCode == HttpStatusCode.NotFound) { }
        if (cached is not null)
        {
            using (cached)
            {
                var result = await WolneLekturySource.Copy(cached.ResponseStream, path, limit, cached.ContentLength, cancellation);
                if (result.Sha256 != cached.Metadata["x-amz-meta-sha256"]) throw new CloudException("CHECKSUM_MISMATCH", 409);
                return result;
            }
        }
        var downloaded = await source.Download(url, path, limit, expected, cancellation);
        await using var stream = File.OpenRead(path);
        var put = new PutObjectRequest { BucketName = cacheBucket, Key = key, InputStream = stream, ServerSideEncryptionMethod = ServerSideEncryptionMethod.AES256 };
        put.Metadata["sha256"] = downloaded.Sha256;
        await s3.PutObjectAsync(put, cancellation);
        return downloaded;
    }

}
