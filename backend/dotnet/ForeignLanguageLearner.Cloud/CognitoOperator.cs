using System.Text.Json.Serialization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Cloud;

public static class CognitoOperator
{
    public const string Scope = "aws.cognito.signin.user.admin";

    /// <summary>Binds the operator role to the first Cognito subject that uses it and rejects any other subject later.</summary>
    public static async Task Pin(IAmazonDynamoDB dynamo, string table, string subject, CancellationToken cancellation)
    {
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = table, Item = Item(new OperatorPin { Subject = subject }, CloudJsonOptions.Storage),
                ConditionExpression = "attribute_not_exists(id)",
            }, cancellation);
        }
        catch (ConditionalCheckFailedException)
        {
            var stored = await dynamo.GetItemAsync(new GetItemRequest
            {
                TableName = table, ConsistentRead = true, Key = new() { ["id"] = new AttributeValue { S = OperatorPin.Id } },
            }, cancellation);
            var pinned = stored.Item is { Count: > 0 } item ? Item<OperatorPin>(item, CloudJsonOptions.Storage).Subject : null;
            if (pinned != subject) throw new CloudException("OPERATOR_SUBJECT_CHANGED", 403);
        }
    }

    /// <summary>Operator binding record, <c>id=operator</c>, in the operator table.</summary>
    private sealed record OperatorPin
    {
        public const string Id = "operator";

        [JsonPropertyName("id")] public string Key { get; init; } = Id;
        [JsonPropertyName("subject")] public string? Subject { get; init; }
    }
}
