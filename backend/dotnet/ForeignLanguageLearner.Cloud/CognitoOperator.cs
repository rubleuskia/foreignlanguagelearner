using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Cloud;

public static class CognitoOperator
{
    public const string Scope = "aws.cognito.signin.user.admin";

    public static async Task Pin(IAmazonDynamoDB dynamo, string table, string subject, CancellationToken cancellation)
    {
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = table, Item = Attributes(new JsonObject { ["id"] = "operator", ["subject"] = subject }),
                ConditionExpression = "attribute_not_exists(id)",
            }, cancellation);
        }
        catch (ConditionalCheckFailedException)
        {
            var stored = await dynamo.GetItemAsync(new GetItemRequest
            {
                TableName = table, ConsistentRead = true, Key = Attributes(new JsonObject { ["id"] = "operator" }),
            }, cancellation);
            if (stored.Item?.GetValueOrDefault("subject")?.S != subject) throw new CloudException("OPERATOR_SUBJECT_CHANGED", 403);
        }
    }
}
