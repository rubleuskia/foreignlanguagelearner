using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.CloudWatch.Actions;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.SNS;
using Amazon.CDK.AWS.SQS;
using Constructs;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>Resource defaults shared by the operator, alignment and book stacks.</summary>
internal static class CloudResources
{
    public static void Alarm(Construct scope, string id, IMetric metric, ITopic topic, int threshold = 1) =>
        new Alarm(scope, id, new AlarmProps
        {
            Metric = metric, Threshold = threshold, EvaluationPeriods = 1, TreatMissingData = TreatMissingData.NOT_BREACHING,
        }).AddAlarmAction(new SnsAction(topic));

    /// <summary>
    /// Alarms on the metrics of the daily model check: two warnings before an announced shutdown, and silence of the check itself. The
    /// window of two days keeps an alarm raised between daily runs, so each sends one message and not one a day.
    /// </summary>
    public static void ModelCheckAlarms(Construct scope, string service, ITopic topic)
    {
        Watch("ModelRetiringAlarm", "ModelDaysLeft", "Minimum", 90, ComparisonOperator.LESS_THAN_OR_EQUAL_TO_THRESHOLD, TreatMissingData.NOT_BREACHING, 1,
            "OpenAI shuts a configured model down within 90 days: choose its replacement. The model and the date are in the ModelCheck log.");
        Watch("ModelRetiringSoonAlarm", "ModelDaysLeft", "Minimum", 30, ComparisonOperator.LESS_THAN_OR_EQUAL_TO_THRESHOLD, TreatMissingData.NOT_BREACHING, 1,
            "OpenAI shuts a configured model down within 30 days: deploy its replacement now. The model and the date are in the ModelCheck log.");
        Watch("ModelCheckSilentAlarm", "ModelCheckPassed", "Sum", 1, ComparisonOperator.LESS_THAN_THRESHOLD, TreatMissingData.BREACHING, 2,
            "The daily check of the OpenAI models has not passed for two days: it does not run, or a key or a model fails. See the ModelCheck log.");

        void Watch(string id, string metric, string statistic, int threshold, ComparisonOperator comparison, TreatMissingData missing, int breaching,
            string description) => new Alarm(scope, id, new AlarmProps
            {
                Metric = new Metric(new MetricProps
                {
                    Namespace = "FLL/Inference", MetricName = metric, DimensionsMap = new Dictionary<string, string> { ["Service"] = service },
                    Statistic = statistic, Period = Duration.Days(1),
                }),
                Threshold = threshold, EvaluationPeriods = 2, DatapointsToAlarm = breaching, ComparisonOperator = comparison,
                TreatMissingData = missing, AlarmDescription = description,
            }).AddAlarmAction(new SnsAction(topic));
    }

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

/// <summary>Queue defaults of the book stack.</summary>
internal static class CloudQueues
{
    public static Queue DeadLetters(Construct scope) => new(scope, "DeadLetters", new QueueProps
    {
        RetentionPeriod = Duration.Days(14), Encryption = QueueEncryption.SQS_MANAGED, EnforceSSL = true,
    });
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
