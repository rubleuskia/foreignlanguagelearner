using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.PrivateCloud;

internal sealed partial class OperatorLibrary(IAmazonS3 s3, string bucket, TimeProvider clock)
{
    public async Task<JsonObject> Get(bool list, string? id, CancellationToken cancellation)
    {
        if (!list && !BookId().IsMatch(id ?? "")) throw new CloudException("NOT_FOUND", 404);
        using var original = await s3.GetObjectAsync(bucket, "library/catalog.json", cancellation);
        var catalog = await JsonNode.ParseAsync(original.ResponseStream, cancellationToken: cancellation);
        var books = catalog?["books"]?.AsArray() ?? throw new InvalidDataException("Invalid library catalog");
        if (list)
        {
            var entries = books.OfType<JsonObject>().Select(book =>
            {
                var published = (JsonObject)book.DeepClone();
                published.Remove("key");
                return (JsonNode)published;
            });
            return new JsonObject { ["schema_version"] = 1, ["books"] = new JsonArray(entries.ToArray()) };
        }
        var entry = books.OfType<JsonObject>().FirstOrDefault(book => book["id"]?.ToString() == id) ?? throw new CloudException("NOT_FOUND", 404);
        var key = entry.Text("key");
        if (!key.StartsWith("library/books/", StringComparison.Ordinal) || !key.EndsWith(".zip", StringComparison.Ordinal) || key.Contains("..", StringComparison.Ordinal))
            throw new InvalidDataException("Invalid catalog object key");
        await s3.GetObjectMetadataAsync(bucket, key, cancellation);
        const int expires = 900;
        var signed = await s3.GetPreSignedURLAsync(new GetPreSignedUrlRequest
        {
            BucketName = bucket, Key = key, Expires = clock.GetUtcNow().UtcDateTime.AddSeconds(expires),
        });
        return new JsonObject
        {
            ["schema_version"] = 1, ["url"] = signed, ["expires_in"] = expires, ["bytes"] = entry.Copy("bytes"), ["sha256"] = entry.Copy("sha256"),
        };
    }

    [GeneratedRegex(@"\A[a-z0-9-]{1,120}\z")]
    private static partial Regex BookId();
}
