using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.Runtime;
using Xunit;

namespace ForeignLanguageLearner.Tests;

public sealed class LocalDynamoFactAttribute : FactAttribute
{
    public LocalDynamoFactAttribute()
    {
        if (Environment.GetEnvironmentVariable("DYNAMODB_LOCAL_URL") is null)
            Skip = "Requires DynamoDB Local. Run the release tool's test-cloud command.";
    }
}

internal sealed class LocalDynamo : IAsyncDisposable
{
    private readonly string prefix = $"test{Guid.NewGuid():N}";
    private readonly List<string> tables = [];
    public AmazonDynamoDBClient Client { get; }

    public LocalDynamo()
    {
        if (!Uri.TryCreate(Environment.GetEnvironmentVariable("DYNAMODB_LOCAL_URL"), UriKind.Absolute, out var address) ||
            !address.IsLoopback || address.Scheme != "http")
            throw new InvalidOperationException("DynamoDB integration tests require a local HTTP endpoint");
        Client = new AmazonDynamoDBClient(new BasicAWSCredentials("local", "local"),
            new AmazonDynamoDBConfig { ServiceURL = address.ToString(), AuthenticationRegion = "eu-north-1" });
    }

    public async Task<string> Create(string name, string key, string? sort = null)
    {
        var table = prefix + name;
        await Client.CreateTableAsync(new CreateTableRequest
        {
            TableName = table, BillingMode = BillingMode.PAY_PER_REQUEST,
            AttributeDefinitions = sort is null ? [new AttributeDefinition(key, ScalarAttributeType.S)] :
                [new AttributeDefinition(key, ScalarAttributeType.S), new AttributeDefinition(sort, ScalarAttributeType.S)],
            KeySchema = sort is null ? [new KeySchemaElement(key, KeyType.HASH)] :
                [new KeySchemaElement(key, KeyType.HASH), new KeySchemaElement(sort, KeyType.RANGE)],
        });
        tables.Add(table);
        return table;
    }

    public async ValueTask DisposeAsync()
    {
        using (Client)
            await Task.WhenAll(tables.Select(table => Client.DeleteTableAsync(table)));
    }
}
