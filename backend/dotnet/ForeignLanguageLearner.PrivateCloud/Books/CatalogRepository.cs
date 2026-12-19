using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// Catalog table: <see cref="CatalogBook"/> records under <c>generation={32 hex}</c>, <c>id={book id}</c>, and the
/// <see cref="CatalogControl"/> pointer (<c>generation=control</c>, <c>id=active</c>) naming the published generation. A refresh writes
/// a whole new generation and then moves the pointer. Keys and attribute names never leave this class.
/// </summary>
internal sealed class CatalogRepository(IAmazonDynamoDB dynamo, string table)
{
    private const string ControlGeneration = "control";
    private const string ActiveId = "active";

    public async Task<string?> ActiveGeneration(CancellationToken cancellation) =>
        (await Read(ControlGeneration, ActiveId, cancellation))?.GetValueOrDefault("value")?.S;

    public async Task<CatalogBook?> Get(string generation, string id, CancellationToken cancellation) =>
        await Read(generation, id, cancellation) is { } item ? CloudDynamo.Item<CatalogBook>(item, PrivateCloudJson.Storage) : null;

    /// <summary>Up to 100 books of a generation after <paramref name="after"/>, and the id to continue from.</summary>
    public async Task<(IReadOnlyList<CatalogBook> Books, string? Next)> Page(string generation, string? after, CancellationToken cancellation)
    {
        var response = await dynamo.QueryAsync(new QueryRequest
        {
            TableName = table, Limit = 100, ConsistentRead = true, KeyConditionExpression = "generation=:g",
            ExpressionAttributeValues = new() { [":g"] = S(generation) }, ExclusiveStartKey = after is null ? null : Key(generation, after),
        }, cancellation);
        return ((response.Items ?? []).Select(item => CloudDynamo.Item<CatalogBook>(item, PrivateCloudJson.Storage)).ToArray(),
            response.LastEvaluatedKey?.GetValueOrDefault("id")?.S);
    }

    /// <summary>Writes the books of a new, unpublished generation.</summary>
    public async Task WriteGeneration(string generation, IEnumerable<CatalogBook> books, CancellationToken cancellation)
    {
        foreach (var chunk in books.Chunk(25))
        {
            var requests = chunk.Select(book => new WriteRequest
            {
                PutRequest = new PutRequest { Item = CloudDynamo.Item(book with { Generation = generation }, PrivateCloudJson.Storage) },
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
                    Item = new DynamoItem(CloudDynamo.Item(control, PrivateCloudJson.Storage)) { ["generation"] = S(ControlGeneration), ["id"] = S(ActiveId) },
                    ConditionExpression = previous is null ? "attribute_not_exists(#v)" : "#v=:previous",
                    ExpressionAttributeNames = new() { ["#v"] = "value" },
                    ExpressionAttributeValues = previous is null ? null : new() { [":previous"] = S(previous) },
                } },
            ],
        }, cancellation);

    private async Task<DynamoItem?> Read(string generation, string id, CancellationToken cancellation)
    {
        var result = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, Key = Key(generation, id), ConsistentRead = true }, cancellation);
        return result.Item is { Count: > 0 } item ? item : null;
    }

    private static DynamoItem Key(string generation, string id) => new() { ["generation"] = S(generation), ["id"] = S(id) };
    private static AttributeValue S(string value) => new() { S = value };
}
