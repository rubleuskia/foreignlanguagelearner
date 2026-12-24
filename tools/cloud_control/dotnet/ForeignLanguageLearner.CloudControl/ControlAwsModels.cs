using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.CloudControl;

// Typed views of the AWS CLI JSON output that Cloud Control reads. Only the fields the panel uses are declared.

internal sealed record StackResources(
    [property: JsonPropertyName("StackResourceSummaries")] IReadOnlyList<StackResource>? StackResourceSummaries);

internal sealed record StackResource
{
    [JsonPropertyName("LogicalResourceId")] public string? LogicalResourceId { get; init; }
    [JsonPropertyName("PhysicalResourceId")] public string? PhysicalResourceId { get; init; }
    [JsonPropertyName("ResourceType")] public string? ResourceType { get; init; }
}

/// <summary><c>cloudformation get-template</c>: the body is a parsed template, or a string for YAML/legacy templates.</summary>
internal sealed record StackTemplate([property: JsonPropertyName("TemplateBody")] System.Text.Json.Nodes.JsonNode? TemplateBody);

internal sealed record MetricAlarms([property: JsonPropertyName("MetricAlarms")] IReadOnlyList<MetricAlarm>? Alarms);

internal sealed record MetricAlarm(
    [property: JsonPropertyName("AlarmName")] string? AlarmName,
    [property: JsonPropertyName("StateValue")] string? StateValue);

/// <summary><c>secretsmanager describe-secret</c>; only the presence of <c>DeletedDate</c> matters, whatever its format.</summary>
internal sealed record SecretDescription(
    [property: JsonPropertyName("DeletedDate")] JsonElement? DeletedDate,
    [property: JsonPropertyName("VersionIdsToStages")] IReadOnlyDictionary<string, IReadOnlyList<string>?>? VersionIdsToStages);

/// <summary><c>ecr batch-get-image</c>; failures are only counted.</summary>
internal sealed record EcrImages(
    [property: JsonPropertyName("images")] IReadOnlyList<EcrImage>? Images,
    [property: JsonPropertyName("failures")] IReadOnlyList<JsonElement>? Failures);

internal sealed record EcrImage(
    [property: JsonPropertyName("imageId")] EcrImageId? ImageId,
    [property: JsonPropertyName("imageManifest")] string? ImageManifest);

internal sealed record EcrImageId([property: JsonPropertyName("imageDigest")] string? ImageDigest);

/// <summary>An OCI/Docker image manifest or image index, as stored in ECR.</summary>
internal sealed record ImageManifest
{
    [JsonPropertyName("schemaVersion")] public int? SchemaVersion { get; init; }
    [JsonPropertyName("mediaType")] public string? MediaType { get; init; }
    [JsonPropertyName("config")] public ImageDescriptor? Config { get; init; }
    [JsonPropertyName("manifests")] public IReadOnlyList<ImageDescriptor>? Manifests { get; init; }
}

internal sealed record ImageDescriptor
{
    [JsonPropertyName("digest")] public string? Digest { get; init; }
    [JsonPropertyName("size")] public int? Size { get; init; }
    [JsonPropertyName("platform")] public ImagePlatform? Platform { get; init; }
}

internal sealed record ImagePlatform(
    [property: JsonPropertyName("os")] string? Os,
    [property: JsonPropertyName("architecture")] string? Architecture);

internal sealed record LayerDownload(
    [property: JsonPropertyName("layerDigest")] string? LayerDigest,
    [property: JsonPropertyName("downloadUrl")] string? DownloadUrl);

/// <summary>The OCI image configuration blob.</summary>
internal sealed record ImageConfiguration
{
    [JsonPropertyName("os")] public string? Os { get; init; }
    [JsonPropertyName("architecture")] public string? Architecture { get; init; }
    [JsonPropertyName("config")] public required ImageSettings Config { get; init; }
}

internal sealed record ImageSettings
{
    [JsonPropertyName("Labels")] public IReadOnlyDictionary<string, string>? Labels { get; init; }
    [JsonPropertyName("Entrypoint")] public IReadOnlyList<string?>? Entrypoint { get; init; }
    [JsonPropertyName("Cmd")] public IReadOnlyList<string?>? Cmd { get; init; }
}

internal sealed record AvailabilityZones([property: JsonPropertyName("AvailabilityZones")] IReadOnlyList<AvailabilityZone>? Zones);

internal sealed record AvailabilityZone(
    [property: JsonPropertyName("ZoneName")] string? ZoneName,
    [property: JsonPropertyName("ZoneType")] string? ZoneType);

internal sealed record EcsServices([property: JsonPropertyName("services")] IReadOnlyList<EcsService>? Services);

internal sealed record EcsService
{
    [JsonPropertyName("runningCount")] public int? RunningCount { get; init; }
    [JsonPropertyName("pendingCount")] public int? PendingCount { get; init; }
    [JsonPropertyName("desiredCount")] public int? DesiredCount { get; init; }
}

/// <summary><c>application-autoscaling describe-scalable-targets</c>; targets are only counted.</summary>
internal sealed record ScalableTargets([property: JsonPropertyName("ScalableTargets")] IReadOnlyList<JsonElement>? Targets);

/// <summary><c>dynamodb update-item --expression-attribute-values</c> for the worker admission gate.</summary>
internal sealed record AdmissionValues(
    [property: JsonPropertyName(":paused")] DynamoValue Paused,
    [property: JsonPropertyName(":zero")] DynamoValue Zero,
    [property: JsonPropertyName(":one")] DynamoValue One);

/// <summary>A DynamoDB attribute value in the AWS CLI JSON format; exactly one member is set.</summary>
internal sealed record DynamoValue
{
    [JsonPropertyName("S"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? S { get; init; }
    [JsonPropertyName("N"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? N { get; init; }
    [JsonPropertyName("BOOL"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? Bool { get; init; }
    [JsonPropertyName("M"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public Dictionary<string, DynamoValue>? M { get; init; }
    [JsonPropertyName("L"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public List<DynamoValue>? L { get; init; }
    [JsonPropertyName("SS"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public List<string>? StringSet { get; init; }

    public static DynamoValue Number(long value) => new() { N = value.ToString(System.Globalization.CultureInfo.InvariantCulture) };
}

/// <summary>One element of <c>dynamodb transact-write-items --transact-items</c>.</summary>
internal sealed record DynamoTransactItem([property: JsonPropertyName("Update")] DynamoUpdate Update);

internal sealed record DynamoUpdate
{
    [JsonPropertyName("TableName")] public required string TableName { get; init; }
    [JsonPropertyName("Key")] public required Dictionary<string, DynamoValue> Key { get; init; }
    [JsonPropertyName("UpdateExpression")] public required string UpdateExpression { get; init; }
    [JsonPropertyName("ConditionExpression"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ConditionExpression { get; init; }
    [JsonPropertyName("ExpressionAttributeNames"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public Dictionary<string, string>? ExpressionAttributeNames { get; init; }
    [JsonPropertyName("ExpressionAttributeValues")] public required Dictionary<string, DynamoValue> ExpressionAttributeValues { get; init; }
}

internal sealed record DynamoScan(
    [property: JsonPropertyName("Items")] IReadOnlyList<Dictionary<string, DynamoValue>>? Items,
    [property: JsonPropertyName("LastEvaluatedKey")] Dictionary<string, DynamoValue>? LastEvaluatedKey);

internal sealed record S3Listing(
    [property: JsonPropertyName("Contents")] IReadOnlyList<S3Object>? Contents,
    [property: JsonPropertyName("NextToken")] string? NextToken);

internal sealed record S3Object
{
    [JsonPropertyName("Key")] public string? Key { get; init; }
    [JsonPropertyName("Size")] public long? Size { get; init; }
    [JsonPropertyName("LastModified")] public string? LastModified { get; init; }
    [JsonPropertyName("StorageClass")] public string? StorageClass { get; init; }
}

internal sealed record CostAndUsage(
    [property: JsonPropertyName("NextPageToken")] string? NextPageToken,
    [property: JsonPropertyName("ResultsByTime")] IReadOnlyList<CostPeriod>? ResultsByTime);

internal sealed record CostPeriod(
    [property: JsonPropertyName("Estimated")] bool? Estimated,
    [property: JsonPropertyName("TimePeriod")] CostTimePeriod TimePeriod,
    [property: JsonPropertyName("Groups")] IReadOnlyList<CostGroup>? Groups);

internal sealed record CostTimePeriod([property: JsonPropertyName("Start")] string Start);

internal sealed record CostGroup(
    [property: JsonPropertyName("Keys")] IReadOnlyList<string> Keys,
    [property: JsonPropertyName("Metrics")] IReadOnlyDictionary<string, CostMetric> Metrics);

internal sealed record CostMetric(
    [property: JsonPropertyName("Amount")] string? Amount,
    [property: JsonPropertyName("Unit")] string? Unit);

internal sealed record AccountPlanState
{
    [JsonPropertyName("accountId")] public string? AccountId { get; init; }
    [JsonPropertyName("accountPlanType")] public string? AccountPlanType { get; init; }
    [JsonPropertyName("accountPlanStatus")] public string? AccountPlanStatus { get; init; }
    [JsonPropertyName("accountPlanRemainingCredits")] public PlanCredits? AccountPlanRemainingCredits { get; init; }
    [JsonPropertyName("accountPlanExpirationDate")] public string? AccountPlanExpirationDate { get; init; }
}

internal sealed record PlanCredits(
    [property: JsonPropertyName("amount")] JsonElement? Amount,
    [property: JsonPropertyName("unit")] string? Unit);

internal sealed record ApiRoutes([property: JsonPropertyName("Items")] IReadOnlyList<ApiRoute>? Items);

internal sealed record ApiRoute(
    [property: JsonPropertyName("RouteKey")] string? RouteKey,
    [property: JsonPropertyName("AuthorizationType")] string? AuthorizationType);

internal sealed record MetricStatistics([property: JsonPropertyName("Datapoints")] IReadOnlyList<MetricDatapoint>? Datapoints);

internal sealed record MetricDatapoint([property: JsonPropertyName("Sum")] double Sum);

internal sealed record LogEvents(
    [property: JsonPropertyName("nextToken")] string? NextToken,
    [property: JsonPropertyName("events")] IReadOnlyList<LogEvent>? Events);

internal sealed record LogEvent
{
    [JsonPropertyName("timestamp")] public long? Timestamp { get; init; }
    [JsonPropertyName("logStreamName")] public string? LogStreamName { get; init; }
    [JsonPropertyName("message")] public string? Message { get; init; }
    [JsonPropertyName("eventId")] public string? EventId { get; init; }
}

/// <summary>An API Gateway access-log line; only the HTTP status is needed to keep 5xx events.</summary>
internal sealed record AccessLogLine(
    [property: JsonPropertyName("status"), JsonNumberHandling(JsonNumberHandling.AllowReadingFromString)] int? Status);
