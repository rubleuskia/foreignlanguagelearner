using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.PrivateCloud;

internal sealed partial class OperatorLibrary(IAmazonS3 s3, string bucket, TimeProvider clock)
{
    public async Task<LibraryListing> List(CancellationToken cancellation)
    {
        var books = await Catalog(cancellation);
        return new LibraryListing
        {
            Books = books.Select(book =>
            {
                var published = (JsonObject)book.DeepClone();
                published.Remove("key");
                return published;
            }).ToArray(),
        };
    }

    public async Task<LibraryDownload> Download(string? id, CancellationToken cancellation)
    {
        if (!BookId().IsMatch(id ?? "")) throw new CloudException("NOT_FOUND", 404);
        var entry = (await Catalog(cancellation)).Select(book => book.Deserialize<LibraryBook>()!).FirstOrDefault(book => book.Id == id)
            ?? throw new CloudException("NOT_FOUND", 404);
        var key = entry.Key ?? throw new InvalidDataException("Missing DynamoDB record field key");
        if (!key.StartsWith("library/books/", StringComparison.Ordinal) || !key.EndsWith(".zip", StringComparison.Ordinal) || key.Contains("..", StringComparison.Ordinal))
            throw new InvalidDataException("Invalid catalog object key");
        await s3.GetObjectMetadataAsync(bucket, key, cancellation);
        const int expires = 900;
        var signed = await s3.GetPreSignedURLAsync(new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = key, Expires = clock.GetUtcNow().UtcDateTime.AddSeconds(expires),
        });
        return new LibraryDownload { Url = signed, ExpiresIn = expires, Bytes = entry.Bytes, Sha256 = entry.Sha256 };
    }

    private async Task<IReadOnlyList<JsonObject>> Catalog(CancellationToken cancellation)
    {
        using var original = await s3.GetObjectAsync(bucket, "library/catalog.json", cancellation);
        LibraryCatalog? catalog;
        try { catalog = await JsonSerializer.DeserializeAsync<LibraryCatalog>(original.ResponseStream, cancellationToken: cancellation); }
        catch (JsonException) { throw new InvalidDataException("Invalid library catalog"); }
        return catalog?.Books ?? throw new InvalidDataException("Invalid library catalog");
    }

    [GeneratedRegex(@"\A[a-z0-9-]{1,120}\z")]
    private static partial Regex BookId();
}
