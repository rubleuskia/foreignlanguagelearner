using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Books;

/// <summary>
/// Catalog table: <see cref="CatalogBook"/> records under <c>generation={32 hex}</c>, <c>id={book id}</c>, and the
/// <see cref="CatalogControl"/> pointer (<c>generation=control</c>, <c>id=active</c>) naming the published generation. A refresh writes
/// a whole new generation and then moves the pointer. A third kind of record, <c>generation=tracks</c>, <c>id={SHA-256}</c>, names the
/// books a provider's audio file belongs to (<see cref="CatalogRecognition"/>); it outlives generations, because the file stays that
/// book's recording. Keys and attribute names never leave this class.
/// </summary>
internal sealed class CatalogRepository(IAmazonDynamoDB dynamo, string table)
{
    private const string ControlGeneration = "control";
    private const string ActiveId = "active";
    private const string TracksGeneration = "tracks";

    public async Task<string?> ActiveGeneration(CancellationToken cancellation) =>
        (await Read(ControlGeneration, ActiveId, cancellation))?.GetValueOrDefault("value")?.S;

    public async Task<CatalogBook?> Get(string generation, string id, CancellationToken cancellation) =>
        await Read(generation, id, cancellation) is { } item ? CloudDynamo.Item<CatalogBook>(item, BookJson.Storage) : null;

    /// <summary>Up to 100 books of a generation after <paramref name="after"/>, and the id to continue from.</summary>
    public async Task<(IReadOnlyList<CatalogBook> Books, string? Next)> Page(string generation, string? after, CancellationToken cancellation)
    {
        var response = await dynamo.QueryAsync(new QueryRequest
        {
            TableName = table, Limit = 100, ConsistentRead = true, KeyConditionExpression = "generation=:g",
            ExpressionAttributeValues = new() { [":g"] = S(generation) }, ExclusiveStartKey = after is null ? null : Key(generation, after),
        }, cancellation);
        return ((response.Items ?? []).Select(item => CloudDynamo.Item<CatalogBook>(item, BookJson.Storage)).ToArray(),
            response.LastEvaluatedKey?.GetValueOrDefault("id")?.S);
    }

    /// <summary>The source versions of these books in a generation; a book it does not have is left out. At most 100 different ids.</summary>
    public async Task<IReadOnlyDictionary<string, string>> SourceVersions(string generation, IReadOnlyCollection<string> ids, CancellationToken cancellation)
    {
        var found = new Dictionary<string, string>(StringComparer.Ordinal);
        await ReadAll(ids.Select(id => Key(generation, id)).ToList(), "id, sourceVersion",
            item => found[item["id"].S] = item["sourceVersion"].S, cancellation);
        return found;
    }

    /// <summary>Writes the books of a new, unpublished generation.</summary>
    public async Task WriteGeneration(string generation, IEnumerable<CatalogBook> books, CancellationToken cancellation)
    {
        foreach (var chunk in books.Chunk(25))
        {
            var requests = chunk.Select(book => new WriteRequest
            {
                PutRequest = new PutRequest { Item = CloudDynamo.Item(book with { Generation = generation }, BookJson.Storage) },
            }).ToList();
            await CatalogWorker.WriteAll((items, token) => dynamo.BatchWriteItemAsync(new BatchWriteItemRequest { RequestItems = items }, token),
                new Dictionary<string, List<WriteRequest>> { [table] = requests }, Task.Delay, cancellation);
        }
    }

    /// <summary>
    /// Points the catalog at <paramref name="control"/>'s generation, provided the pointer still names <paramref name="previous"/> and
    /// <paramref name="lease"/> (a check on the refresh job) holds.
    /// </summary>
    public Task Activate(CatalogControl control, string? previous, TransactWriteItem lease, CancellationToken cancellation) =>
        dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest
        {
            TransactItems =
            [
                lease,
                new TransactWriteItem { Put = new Put
                {
                    TableName = table,
                    Item = new DynamoItem(CloudDynamo.Item(control, BookJson.Storage)) { ["generation"] = S(ControlGeneration), ["id"] = S(ActiveId) },
                    ConditionExpression = previous is null ? "attribute_not_exists(#v)" : "#v=:previous",
                    ExpressionAttributeNames = new() { ["#v"] = "value" },
                    ExpressionAttributeValues = previous is null ? null : new() { [":previous"] = S(previous) },
                } },
            ],
        }, cancellation);

    /// <summary>Records that the provider's audio files with these SHA-256 belong to a book. Repeating it changes nothing.</summary>
    public async Task IndexTracks(string book, IEnumerable<string> hashes, CancellationToken cancellation)
    {
        foreach (var hash in hashes.Distinct(StringComparer.Ordinal))
        {
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = Key(TracksGeneration, hash), UpdateExpression = "ADD books :book",
                ExpressionAttributeValues = new() { [":book"] = new AttributeValue { SS = [book] } },
            }, cancellation);
        }
    }

    /// <summary>The books each of these audio files belongs to; a file no book has is left out.</summary>
    public async Task<IReadOnlyDictionary<string, IReadOnlyList<string>>> TrackBooks(IReadOnlyCollection<string> hashes, CancellationToken cancellation)
    {
        var found = new Dictionary<string, IReadOnlyList<string>>(StringComparer.Ordinal);
        foreach (var chunk in hashes.Distinct(StringComparer.Ordinal).Chunk(100))
        {
            await ReadAll(chunk.Select(hash => Key(TracksGeneration, hash)).ToList(), null, item =>
            {
                if (item.GetValueOrDefault("books")?.SS is { Count: > 0 } books) found[item["id"].S] = books;
            }, cancellation);
        }
        return found;
    }

    /// <summary>Reads up to 100 records at once, asking again for those DynamoDB left out.</summary>
    private async Task ReadAll(List<DynamoItem> keys, string? projection, Action<DynamoItem> read, CancellationToken cancellation)
    {
        for (var attempt = 0; keys.Count > 0; attempt++)
        {
            if (attempt > 0) await Task.Delay(TimeSpan.FromMilliseconds(100 * attempt), cancellation);
            if (attempt == 5) throw new CloudException("INFRASTRUCTURE_FAILURE", 503);
            var response = await dynamo.BatchGetItemAsync(new BatchGetItemRequest
            {
                RequestItems = new() { [table] = new KeysAndAttributes { Keys = keys, ProjectionExpression = projection } },
            }, cancellation);
            foreach (var item in response.Responses?.GetValueOrDefault(table) ?? []) read(item);
            keys = response.UnprocessedKeys?.GetValueOrDefault(table)?.Keys ?? [];
        }
    }

    private async Task<DynamoItem?> Read(string generation, string id, CancellationToken cancellation)
    {
        var result = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, Key = Key(generation, id), ConsistentRead = true }, cancellation);
        return result.Item is { Count: > 0 } item ? item : null;
    }

    private static DynamoItem Key(string generation, string id) => new() { ["generation"] = S(generation), ["id"] = S(id) };
    private static AttributeValue S(string value) => new() { S = value };
}
