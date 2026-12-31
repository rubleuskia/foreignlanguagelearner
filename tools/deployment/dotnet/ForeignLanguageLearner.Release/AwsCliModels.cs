using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Release;

// Typed views of the AWS CLI JSON output read by the release and Cloud Control tools. Only the fields the tools use are declared;
// AWS PascalCase/camelCase names are spelled out so the models do not depend on serializer naming policies.

internal sealed record CloudFormationStacks([property: JsonPropertyName("Stacks")] IReadOnlyList<CloudFormationStack>? Stacks)
{
    public IReadOnlyList<CloudFormationStack> Items => Stacks ?? [];
}

internal sealed record CloudFormationStack
{
    [JsonPropertyName("StackId")] public string? StackId { get; init; }
    [JsonPropertyName("StackName")] public string? StackName { get; init; }
    [JsonPropertyName("StackStatus")] public string? StackStatus { get; init; }
    [JsonPropertyName("CreationTime")] public string? CreationTime { get; init; }
    [JsonPropertyName("LastUpdatedTime")] public string? LastUpdatedTime { get; init; }
    [JsonPropertyName("Tags")] public IReadOnlyList<CloudFormationTag>? Tags { get; init; }
    [JsonPropertyName("Outputs")] public IReadOnlyList<CloudFormationOutput>? Outputs { get; init; }
}

internal sealed record CloudFormationTag(
    [property: JsonPropertyName("Key")] string? Key,
    [property: JsonPropertyName("Value")] string? Value);

internal sealed record CloudFormationOutput(
    [property: JsonPropertyName("OutputKey")] string? OutputKey,
    [property: JsonPropertyName("OutputValue")] string? OutputValue);

internal sealed record EcsTaskList([property: JsonPropertyName("taskArns")] IReadOnlyList<string>? TaskArns);

internal sealed record S3ObjectList([property: JsonPropertyName("Contents")] IReadOnlyList<S3ObjectKey>? Contents);

internal sealed record S3ObjectKey([property: JsonPropertyName("Key")] string Key);

/// <summary><c>secretsmanager get-secret-value</c>. The value is a credential: it is never logged or written to a report.</summary>
internal sealed record SecretValue([property: JsonPropertyName("SecretString")] string? Text);
