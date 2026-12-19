using System.IO.Compression;
using System.Net;
using System.Text;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.PrivateCloud;

internal sealed class CatalogWorker(WolneLekturySource source, IAmazonDynamoDB dynamo, string catalogTable, IAmazonS3 s3, string cacheBucket,
    TimeProvider clock)
{
    private const int TextLimit = 10_000_000;

    public async Task<int> Refresh(string jobsTable, JsonObject job, Func<string, int, Task> progress, CancellationToken cancellation)
    {
        var listing = await source.Listing(cancellation);
        var books = new List<JsonObject>();
        for (var index = 0; index < listing.Count; index++)
        {
            if (listing[index] is not JsonObject item) throw new CloudException("INVALID_SOURCE");
            var slug = item.Text("slug");
            var detail = await source.Detail(slug, cancellation);
            if (WolneLekturySource.Normalize(slug, detail) is { } book)
            {
                var media = book["source"]!.AsObject();
                var validators = new JsonArray();
                foreach (var url in Urls(media)) validators.Add(await source.Validator(url, cancellation));
                books.Add(WolneLekturySource.Normalize(slug, detail, validators)!);
            }
            await progress("preparing", 10 + 80 * (index + 1) / listing.Count);
        }
        await Publish(books, jobsTable, job, cancellation);
        return books.Count;
    }

    /// <summary>
    /// Writes one batch until DynamoDB has stored every item. All records of a generation share one partition key, so a refresh
    /// writes into a single partition (about 1000 WCU/s) and DynamoDB throttles whole requests, not only individual items. Throttled
    /// requests and unprocessed items are retried with backoff for about two minutes before the refresh gives up.
    /// </summary>
    internal static async Task WriteAll(Func<Dictionary<string, List<WriteRequest>>, CancellationToken, Task<BatchWriteItemResponse>> write,
        Dictionary<string, List<WriteRequest>> pending, Func<TimeSpan, CancellationToken, Task> wait, CancellationToken cancellation)
    {
        var delay = TimeSpan.FromMilliseconds(100);
        for (var attempt = 0; pending.Count > 0; attempt++)
        {
            try { pending = (await write(pending, cancellation)).UnprocessedItems ?? []; }
            catch (AmazonDynamoDBException error) when (Throttled(error) && attempt < 30) { }
            if (pending.Count == 0) return;
            if (attempt >= 30) throw new InvalidOperationException("DynamoDB kept throttling the catalog generation");
            await wait(delay, cancellation);
            delay = TimeSpan.FromMilliseconds(Math.Min(5000, delay.TotalMilliseconds * 2));
        }
    }

    private static bool Throttled(AmazonDynamoDBException error) =>
        error is ProvisionedThroughputExceededException or RequestLimitExceededException || error.ErrorCode is "ThrottlingException";

    private async Task Publish(IReadOnlyCollection<JsonObject> books, string jobsTable, JsonObject job, CancellationToken cancellation)
    {
        if (books.Count == 0 || books.Select(book => book.Text("id")).Distinct(StringComparer.Ordinal).Count() != books.Count)
            throw new CloudException("INVALID_SOURCE");
        var active = await dynamo.GetItemAsync(new GetItemRequest
        {
            TableName = catalogTable, Key = Attributes(new JsonObject { ["generation"] = "control", ["id"] = "active" }), ConsistentRead = true,
        }, cancellation);
        var previous = active.Item?.GetValueOrDefault("value")?.S;
        var generation = Guid.NewGuid().ToString("N");
        foreach (var chunk in books.Chunk(25))
        {
            var requests = chunk.Select(book =>
            {
                var record = (JsonObject)book.DeepClone();
                record["generation"] = generation;
                return new WriteRequest { PutRequest = new PutRequest { Item = Attributes(record) } };
            }).ToList();
            await WriteAll((items, token) => dynamo.BatchWriteItemAsync(new BatchWriteItemRequest { RequestItems = items }, token),
                new Dictionary<string, List<WriteRequest>> { [catalogTable] = requests }, Task.Delay, cancellation);
        }
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest
        {
            TransactItems =
            [
                new TransactWriteItem { ConditionCheck = new ConditionCheck
                {
                    TableName = jobsTable, Key = Attributes(new JsonObject { ["owner"] = job.Text("owner"), ["job_id"] = job.Text("job_id") }),
                    ConditionExpression = "lease_token=:token AND lease_until>:now",
                    ExpressionAttributeValues = Attributes(new JsonObject { [":token"] = job.Text("lease_token"), [":now"] = now }),
                } },
                new TransactWriteItem { Put = new Put
                {
                    TableName = catalogTable,
                    Item = Attributes(new JsonObject { ["generation"] = "control", ["id"] = "active", ["value"] = generation, ["updated_at"] = now, ["count"] = books.Count }),
                    ConditionExpression = previous is null ? "attribute_not_exists(#v)" : "#v=:previous",
                    ExpressionAttributeNames = new() { ["#v"] = "value" },
                    ExpressionAttributeValues = previous is null ? null : Attributes(new JsonObject { [":previous"] = previous }),
                } },
            ],
        }, cancellation);
    }

    public async Task<string> StageBook(JsonObject book, string root, Func<string, int, Task> progress, CancellationToken cancellation)
    {
        var spec = book["source"]!.AsObject();
        var tracks = spec["tracks"]!.AsArray();
        if (tracks.Count > 100) throw new CloudException("TRACK_LIMIT_EXCEEDED");
        var records = spec["validators"]?.AsArray().OfType<JsonObject>().ToArray() ?? [];
        var validators = records.GroupBy(value => value.Text("url"), StringComparer.Ordinal)
            .ToDictionary(group => group.Key, group => group.First(), StringComparer.Ordinal);
        if (records.Sum(validator => validator.Number("bytes")) > BookRepository.ArchiveLimit)
            throw new CloudException("INPUT_TOO_LARGE", 413);
        var input = Directory.CreateDirectory(Path.Combine(root, "source")).FullName;
        var format = spec.Text("textFormat");
        if (format is not ("txt" or "epub")) throw new CloudException("INVALID_TEXT");
        var text = $"text.{format}";
        var definitions = new List<(string Url, string Name)> { (spec.Text("text"), text) };
        for (var index = 0; index < tracks.Count; index++)
            definitions.Add((tracks[index]!.AsObject().Text("url"), $"audio/{index + 1:000}.mp3"));
        long used = 0;
        var hashes = new JsonArray();
        for (var index = 0; index < definitions.Count; index++)
        {
            var (url, name) = definitions[index];
            var path = Path.Combine(input, name);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            var key = $"sources/{book.Text("id")}/{book.Text("sourceVersion")}/{name}";
            var limit = Math.Min(BookRepository.ArchiveLimit - used, index == 0 ? TextLimit : BookRepository.ArchiveLimit);
            var (bytes, hash) = await FromCacheOrSource(url, path, key, limit, validators.GetValueOrDefault(url), cancellation);
            used += bytes;
            hashes.Add(new JsonObject { ["path"] = name, ["sha256"] = hash });
            await progress("downloading", 10 + 4 * (index + 1) / definitions.Count);
        }
        var provenance = new JsonObject
        {
            ["provider"] = "Wolne Lektury", ["url"] = book.Copy("sourceURL"), ["title"] = book.Copy("title"), ["author"] = book.Copy("author"),
            ["sourceVersion"] = book.Copy("sourceVersion"), ["files"] = hashes, ["narration"] = tracks.DeepClone(),
            ["licenseInfoURL"] = "https://wolnelektury.pl/info/zasady-wykorzystania/",
        };
        if (format == "txt")
        {
            var path = Path.Combine(input, text);
            var original = (await File.ReadAllTextAsync(path, new UTF8Encoding(false, true), cancellation)).Replace("\r\n", "\n").Replace('\r', '\n');
            var notice = original.LastIndexOf("\n-----\nTa lektura, podobnie jak", StringComparison.Ordinal);
            if (notice >= 0)
            {
                provenance["originalNotices"] = original[notice..];
                original = original[..notice];
            }
            await File.WriteAllTextAsync(path, original, cancellation);
        }
        else provenance["originalTextURL"] = spec.Copy("text");
        if (book["coverURL"]?.ToString() is { Length: > 0 } cover && Path.GetExtension(cover) is ".jpg" or ".jpeg" or ".png")
        {
            var file = Path.Combine(input, "cover.jpg");
            try { await source.Download(cover, file, Math.Min(2_000_000, BookRepository.ArchiveLimit - used), null, cancellation); }
            catch (Exception error) when (error is CloudException or HttpRequestException or IOException) { File.Delete(file); }
        }
        await File.WriteAllTextAsync(Path.Combine(input, "provenance.json"), provenance.ToJsonString(), cancellation);
        await File.WriteAllTextAsync(Path.Combine(input, "input.json"), new JsonObject
        {
            ["schemaVersion"] = 1, ["audio"] = new JsonArray(definitions.Skip(1).Select(item => (JsonNode?)JsonValue.Create(item.Name)).ToArray()),
            ["text"] = text,
        }.ToJsonString(), cancellation);
        var archive = Path.Combine(root, "input.zip");
        ZipFile.CreateFromDirectory(input, archive);
        if (new FileInfo(archive).Length > BookRepository.ArchiveLimit) throw new CloudException("INPUT_TOO_LARGE", 413);
        return archive;
    }

    private async Task<(long Bytes, string Sha256)> FromCacheOrSource(string url, string path, string key, long limit,
        JsonObject? expected, CancellationToken cancellation)
    {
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

    private static IEnumerable<string> Urls(JsonObject media) =>
        new[] { media.Text("text") }.Concat(media["tracks"]!.AsArray().OfType<JsonObject>().Select(track => track.Text("url")));
}
