using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.CloudWatch.Actions;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.Events;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.Lambda.Destinations;
using Amazon.CDK.AWS.Lambda.EventSources;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.SNS;
using Amazon.CDK.AWS.SQS;
using Constructs;
using LambdaTarget = Amazon.CDK.AWS.Events.Targets.LambdaFunction;
using ValueType = Amazon.CDK.AWS.DynamoDB.AttributeType;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>Resource defaults shared by the cloud, operator and book stacks.</summary>
internal static class CloudResources
{
    public static Table Table(Construct scope, string id, string key, string? ttl = null, StreamViewType? stream = null,
        bool temporary = false) => new(scope, id, new TableProps
    {
        PartitionKey = new Amazon.CDK.AWS.DynamoDB.Attribute { Name = key, Type = ValueType.STRING },
        BillingMode = BillingMode.PAY_PER_REQUEST, Encryption = TableEncryption.AWS_MANAGED,
        TimeToLiveAttribute = ttl, Stream = stream, RemovalPolicy = temporary ? RemovalPolicy.DESTROY : RemovalPolicy.RETAIN,
        PointInTimeRecoverySpecification = new PointInTimeRecoverySpecification { PointInTimeRecoveryEnabled = !temporary },
    });

    public static Function Lambda(Construct scope, string id, string logId, Code code, string handler, int seconds,
        IDictionary<string, string> environment, int? concurrency = null) => new(scope, id, new FunctionProps
    {
        Code = code, Runtime = Runtime.PROVIDED_AL2023, Handler = handler, Timeout = Duration.Seconds(seconds),
        MemorySize = 256, ReservedConcurrentExecutions = concurrency, Environment = environment,
        LogGroup = new LogGroup(scope, logId, new LogGroupProps { Retention = RetentionDays.ONE_WEEK }),
    });

    public static void Alarm(Construct scope, string id, IMetric metric, ITopic topic, int threshold = 1) =>
        new Alarm(scope, id, new AlarmProps
        {
            Metric = metric, Threshold = threshold, EvaluationPeriods = 1, TreatMissingData = TreatMissingData.NOT_BREACHING,
        }).AddAlarmAction(new SnsAction(topic));

    /// <summary>
    /// Alarms on the model provider metrics that <c>InferenceTelemetry</c> writes as embedded metrics (namespace <c>FLL/Inference</c>,
    /// dimension <c>Service</c> = <paramref name="service"/>): a revoked key, an exhausted budget or a retired model on any attempt,
    /// sustained rate limiting, every request answered by the fallback key, and every failure of the fallback itself.
    /// </summary>
    public static void InferenceAlarms(Construct scope, string service, ITopic topic)
    {
        (string Id, string Metric, string Dimension, string Value, int Threshold, string Description)[] alarms =
        [
            ("ProviderUnauthorizedAlarm", "ProviderFailure", "Reason", "unauthorized", 1, "OpenAI rejected a key (401/403): rotate it in the provider secret."),
            ("ProviderQuotaAlarm", "ProviderFailure", "Reason", "quota_exhausted", 1, "OpenAI credits or the project budget are exhausted."),
            ("ProviderModelAlarm", "ProviderFailure", "Reason", "model_unavailable", 1, "The configured OpenAI model is unavailable to the key."),
            ("ProviderCredentialAlarm", "ProviderFailure", "Reason", "credential_unavailable", 1, "The provider secret could not be read or is invalid."),
            ("ProviderRateLimitAlarm", "ProviderFailure", "Reason", "rate_limited", 5, "OpenAI rate limits rejected requests repeatedly."),
            ("ProviderFallbackFailureAlarm", "ProviderFailure", "Slot", "fallback", 1, "The fallback OpenAI key failed too: model requests are failing."),
            ("ProviderFallbackServedAlarm", "FallbackServed", "", "", 1, "Requests are served by the fallback key and cheaper model."),
        ];
        foreach (var (id, metric, dimension, value, threshold, description) in alarms)
        {
            var dimensions = new Dictionary<string, string> { ["Service"] = service };
            if (dimension.Length > 0) dimensions[dimension] = value;
            new Alarm(scope, id, new AlarmProps
            {
                Metric = new Metric(new MetricProps
                {
                    Namespace = "FLL/Inference", MetricName = metric, DimensionsMap = dimensions, Statistic = "Sum", Period = Duration.Minutes(5),
                }),
                Threshold = threshold, EvaluationPeriods = 1, ComparisonOperator = ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD,
                TreatMissingData = TreatMissingData.NOT_BREACHING, AlarmDescription = description,
            }).AddAlarmAction(new SnsAction(topic));
        }
    }
}

/// <summary>Queue, stream and schedule wiring shared by the billing, translation and book stacks.</summary>
internal static class CloudQueues
{
    public static Queue DeadLetters(Construct scope) => new(scope, "DeadLetters", new QueueProps
    {
        RetentionPeriod = Duration.Days(14), Encryption = QueueEncryption.SQS_MANAGED, EnforceSSL = true,
    });

    public static Queue WorkQueue(Construct scope, string id, IQueue deadLetters, int minutes) => new(scope, id, new QueueProps
    {
        VisibilityTimeout = Duration.Minutes(minutes), Encryption = QueueEncryption.SQS_MANAGED, EnforceSSL = true,
        DeadLetterQueue = new DeadLetterQueue { Queue = deadLetters, MaxReceiveCount = 3 },
    });

    public static void Stream(Function target, ITable table, IQueue deadLetters, int batchSize) =>
        target.AddEventSource(new DynamoEventSource(table, new DynamoEventSourceProps
        {
            StartingPosition = StartingPosition.TRIM_HORIZON, BatchSize = batchSize, ReportBatchItemFailures = true,
            RetryAttempts = 5, MaxRecordAge = Duration.Hours(6), OnFailure = new SqsDlq(deadLetters),
        }));

    public static void Consume(Function target, IQueue queue) => target.AddEventSource(new SqsEventSource(queue, new SqsEventSourceProps
    {
        BatchSize = 1, MaxConcurrency = 2, ReportBatchItemFailures = true,
    }));

    public static void Schedule(Construct scope, string id, Function target, IQueue deadLetters)
    {
        new Rule(scope, id, new RuleProps
        {
            Schedule = Amazon.CDK.AWS.Events.Schedule.Rate(Duration.Minutes(5)),
            Targets = [new LambdaTarget(target, new Amazon.CDK.AWS.Events.Targets.LambdaFunctionProps { DeadLetterQueue = deadLetters, RetryAttempts = 2 })],
        });
        target.ConfigureAsyncInvoke(new EventInvokeConfigOptions { OnFailure = new SqsDestination(deadLetters), RetryAttempts = 2 });
    }
}

/// <summary>Default-stage settings of an HTTP API: route throttling and, optionally, JSON access logs.</summary>
internal static class HttpApiStage
{
    public static CfnStage Throttle(HttpApi api, int burst, int rate)
    {
        var stage = (CfnStage)api.DefaultStage!.Node.DefaultChild!;
        stage.DefaultRouteSettings = new CfnStage.RouteSettingsProperty { ThrottlingBurstLimit = burst, ThrottlingRateLimit = rate };
        return stage;
    }

    public static void LogAccess(CfnStage stage, ILogGroup destination) => stage.AccessLogSettings = new CfnStage.AccessLogSettingsProperty
    {
        DestinationArn = destination.LogGroupArn, Format = JsonSerializer.Serialize(new HttpApiAccessLogFormat()),
    };
}

/// <summary>API Gateway access-log line: each value is an API Gateway <c>$context</c> variable substituted per request.</summary>
internal sealed record HttpApiAccessLogFormat
{
    [JsonPropertyName("requestId")] public string RequestId { get; init; } = "$context.requestId";
    [JsonPropertyName("status")] public string Status { get; init; } = "$context.status";
    [JsonPropertyName("routeKey")] public string RouteKey { get; init; } = "$context.routeKey";
    [JsonPropertyName("latency")] public string Latency { get; init; } = "$context.responseLatency";
}
