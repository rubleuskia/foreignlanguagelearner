using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.PrivateCloud;

internal sealed partial class CatalogApi(IAmazonDynamoDB dynamo, string table, BookRepository jobs, IAmazonS3 s3, string library)
{
    private const string Pipeline = "wl-chapters-v1";
    private static readonly string[] PublicFields =
        ["id", "title", "language", "author", "genres", "shelves", "coverURL", "duration", "excerpt", "chapterCount", "parentID", "parentTitle", "sourceURL", "sourceVersion"];

    public async Task<JsonObject> Handle(CloudRequest request, CancellationToken cancellation)
    {
        if (request.Route == "POST /v1/catalog/refresh")
            return BookRepository.Public(await AdmitRefresh(jobs, cancellation));
        if (request.Route == "GET /v1/catalog/books") return await Page(request.Query("cursor"), cancellation);
        var id = request.Path("id") ?? "";
        if (!BookId().IsMatch(id)) throw new CloudException("NOT_FOUND", 404);
        var generation = await ActiveGeneration(cancellation) ?? throw new CloudException("NOT_FOUND", 404);
        var book = await Get(generation, id, cancellation) ?? throw new CloudException("NOT_FOUND", 404);
        var version = book.Text("sourceVersion");
        var jobId = Sha($"{id}:{version}:{Pipeline}");
        switch (request.Route)
        {
            case "GET /v1/catalog/books/{id}":
                var published = Public(book);
                published["chapters"] = new JsonArray(book["source"]!["tracks"]!.AsArray().Select(track => track?["title"]?.DeepClone()).ToArray());
                return published;
            case "GET /v1/catalog/books/{id}/import":
                return await jobs.Find(jobId, cancellation) is { } result ? BookRepository.Public(result) : new JsonObject { ["job"] = null };
            case "POST /v1/catalog/books/{id}/import":
                var previous = await jobs.Find(jobId, cancellation);
                var restart = previous is not null && BookRepository.IsTerminal(previous.Text("status")) && !await HasResult(previous, cancellation);
                var title = string.Concat(book.Text("title").EnumerateRunes().Take(200).Select(rune => rune.ToString()));
                return BookRepository.Public(await jobs.AdmitCatalog(jobId, new JsonObject
                {
                    ["kind"] = "catalog_import", ["title"] = title, ["language"] = "pl", ["catalog_id"] = id,
                    ["source_version"] = version, ["source_book"] = book, ["pipeline"] = Pipeline,
                }, restart, cancellation));
            default:
                throw new CloudException("NOT_FOUND", 404);
        }
    }

    private async Task<JsonObject> Page(string? cursor, CancellationToken cancellation)
    {
        string? after = null;
        string? generation;
        if (cursor is { Length: > 0 })
        {
            var match = Cursor().Match(cursor);
            if (!match.Success) throw new CloudException("INVALID_CURSOR");
            generation = match.Groups[1].Value;
            after = match.Groups[2].Value;
        }
        else generation = await ActiveGeneration(cancellation);
        if (generation is null) return new JsonObject { ["books"] = new JsonArray(), ["cursor"] = null };
        var response = await dynamo.QueryAsync(new QueryRequest
        {
            TableName = table, Limit = 100, ConsistentRead = true, KeyConditionExpression = "generation=:g",
            ExpressionAttributeValues = Attributes(new JsonObject { [":g"] = generation }), ExclusiveStartKey = after is null ? null : Key(generation, after),
        }, cancellation);
        var next = response.LastEvaluatedKey?.GetValueOrDefault("id")?.S;
        return new JsonObject
        {
            ["books"] = new JsonArray((response.Items ?? []).Select(item => (JsonNode)Public(Row(item))).ToArray()),
            ["cursor"] = next is null ? null : $"{generation}:{next}",
        };
    }

    private async Task<bool> HasResult(JsonObject row, CancellationToken cancellation)
    {
        if (row.Text("status") is not ("succeeded" or "succeeded_with_review") ||
            row["result"] is not JsonObject result || result["key"] is null || result["version_id"] is null) return false;
        try
        {
            await s3.GetObjectMetadataAsync(new GetObjectMetadataRequest
            {
                BucketName = library, Key = result.Text("key"), VersionId = result.Text("version_id"),
            }, cancellation);
            return true;
        }
        catch (AmazonS3Exception error) when (error.StatusCode is HttpStatusCode.NotFound or HttpStatusCode.MethodNotAllowed) { return false; }
    }

    private async Task<string?> ActiveGeneration(CancellationToken cancellation) =>
        (await Get("control", "active", cancellation))?["value"]?.ToString();

    private async Task<JsonObject?> Get(string generation, string id, CancellationToken cancellation)
    {
        var result = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, Key = Key(generation, id), ConsistentRead = true }, cancellation);
        return result.Item is { Count: > 0 } item ? Row(item) : null;
    }

    private static JsonObject Public(JsonObject book) => new(PublicFields.Where(book.ContainsKey).Select(field =>
        KeyValuePair.Create(field, field == "chapterCount" ? JsonValue.Create(book.Number(field)) : book.Copy(field))));
    private static Dictionary<string, AttributeValue> Key(string generation, string id) => Attributes(new JsonObject { ["generation"] = generation, ["id"] = id });
    internal static readonly string RefreshId = Sha("catalog-refresh");

    /// <summary>The single shared refresh job: a running refresh is joined, a finished one is restarted.</summary>
    internal static Task<JsonObject> AdmitRefresh(BookRepository jobs, CancellationToken cancellation) =>
        jobs.AdmitCatalog(RefreshId, new JsonObject { ["kind"] = "catalog_refresh", ["title"] = "Wolne Lektury catalog", ["language"] = "pl" },
            restart: true, cancellation);

    /// <summary>
    /// An import found its source gone or changed, so the catalog is probably stale (the provider moved its media once already).
    /// Queue a refresh unless one is running or finished within <paramref name="interval"/>: a book the provider really removed
    /// must not make every retry walk the whole catalog again.
    /// </summary>
    internal static async Task<bool> RefreshStaleCatalog(BookRepository jobs, TimeSpan interval, CancellationToken cancellation)
    {
        if (await jobs.Find(RefreshId, cancellation) is { } previous &&
            (!BookRepository.IsTerminal(previous.Text("status")) || jobs.Now - previous.Number("updated_at") < interval.TotalSeconds))
            return false;
        await AdmitRefresh(jobs, cancellation);
        return true;
    }

    private static string Sha(string value) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(value)));

    [GeneratedRegex(@"\A[a-z0-9-]{1,120}\z")]
    private static partial Regex BookId();
    [GeneratedRegex(@"\A([a-f0-9]{32}):([a-z0-9-]{1,120})\z")]
    private static partial Regex Cursor();
}
