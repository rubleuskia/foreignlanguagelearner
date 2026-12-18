using System.Text.Json;
using System.Text.RegularExpressions;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.Events;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.Lambda.Destinations;
using Amazon.CDK.AWS.Lambda.EventSources;
using Amazon.CDK.AWS.SecretsManager;
using Amazon.CDK.AWS.SQS;
using Constructs;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;
using LambdaTarget = Amazon.CDK.AWS.Events.Targets.LambdaFunction;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed class CloudBillingStack : Stack
{
    public CloudBillingStack(Construct scope, string id, StackProps props, CloudFoundationStack foundation, Code code,
        string appleApiSecretArn, string[] products, string? appAppleId) : base(scope, id, props)
    {
        if (products.Length == 0 || products.Any(string.IsNullOrWhiteSpace))
            throw new ArgumentException("Explicit Apple product allowlist required");
        if (foundation.Common["APPLE_ENVIRONMENT"] == "Production" &&
            (appAppleId is null || !Regex.IsMatch(appAppleId, @"\A[1-9][0-9]*\z")))
            throw new ArgumentException("Production requires numeric appAppleId");
        var inbox = CloudResources.Table(this, "BillingEvents", "event_id", ttl: "delete_after", stream: StreamViewType.KEYS_ONLY);
        var deadLetters = CloudQueues.DeadLetters(this);
        var maintenance = CloudQueues.WorkQueue(this, "Maintenance", deadLetters, 30);
        var environment = new Dictionary<string, string>(foundation.Common)
        {
            ["BILLING_EVENTS_TABLE"] = inbox.TableName, ["APPLE_BUNDLE_ID"] = CloudFoundationStack.NativeClientId,
            ["APPLE_APP_ID"] = appAppleId ?? "", ["APPLE_PRODUCTS"] = JsonSerializer.Serialize(products), ["APPLE_ROOTS_PATH"] = "/var/task/apple-roots",
        };
        var sync = Lambda("PurchaseSync", "Sync", 29, credentials: true);
        var identityWebhook = Lambda("AppleIdentityWebhook", "IdentityWebhook", 15);
        var webhook = Lambda("AppleWebhook", "Webhook", 29);
        var worker = Lambda("EventWorker", "EventWorker", 180, credentials: true);
        var sweep = Lambda("Reconciliation", "Maintenance", 600, credentials: true);
        sweep.AddEnvironment("MAINTENANCE_QUEUE_URL", maintenance.QueueUrl);
        maintenance.GrantSendMessages(sweep);
        inbox.Grant(webhook, "dynamodb:PutItem");
        inbox.Grant(identityWebhook, "dynamodb:PutItem");
        sync.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps { Actions = ["cognito-idp:AdminGetUser"], Resources = [foundation.Pool.UserPoolArn] }));
        foundation.Usage.Grant(sync, "dynamodb:GetItem");
        foreach (var target in new[] { worker, sweep })
            target.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps { Actions = ["cognito-idp:AdminDeleteUser"], Resources = [foundation.Pool.UserPoolArn] }));
        var apiKey = Secret.FromSecretCompleteArn(this, "AppleApiKey", appleApiSecretArn);
        foreach (var target in new[] { sync, worker, sweep })
        {
            foundation.Accounts.GrantReadWriteData(target);
            foundation.Subscriptions.GrantReadWriteData(target);
            apiKey.GrantRead(target);
        }
        inbox.GrantReadWriteData(worker);
        inbox.GrantReadWriteData(sweep);
        CloudQueues.Stream(worker, inbox, deadLetters, 1);
        CloudQueues.Consume(sweep, maintenance);
        CloudQueues.Schedule(this, "ReconcileSchedule", sweep, deadLetters);
        new HttpRoute(this, "SyncRoute", new HttpRouteProps
        {
            HttpApi = foundation.Api, RouteKey = HttpRouteKey.With("/v1/billing/apple/sync", HttpMethod.POST),
            Authorizer = foundation.Authorizer, AuthorizationScopes = [CloudFoundationStack.ScopeName],
            Integration = new HttpLambdaIntegration("PurchaseSync", sync),
        });
        Webhook("WebhookRoute", "/v1/webhooks/apple", "AppleNotifications", webhook);
        Webhook("AppleIdentityRoute", "/v1/webhooks/apple-identity", "IdentityNotifications", identityWebhook);
        IMetric[] metrics = [deadLetters.MetricApproximateNumberOfMessagesVisible(), worker.MetricErrors(), sweep.MetricErrors(),
            worker.MetricThrottles(), sweep.MetricThrottles(), new Metric(new MetricProps
            {
                Namespace = "AWS/Lambda", MetricName = "IteratorAge",
                DimensionsMap = new Dictionary<string, string> { ["FunctionName"] = worker.FunctionName }, Statistic = "Maximum",
            })];
        CloudResources.Alarm(this, "MaintenanceBacklogAge", maintenance.MetricApproximateAgeOfOldestMessage(), foundation.Alarms, 600);
        for (var index = 0; index < metrics.Length; index++)
            CloudResources.Alarm(this, $"BillingAlarm{index}", metrics[index], foundation.Alarms, index == 5 ? 300000 : 1);

        Function Lambda(string name, string handler, int seconds, bool credentials = false)
        {
            var variables = new Dictionary<string, string>(environment);
            if (credentials) variables["APPLE_API_SECRET_ARN"] = appleApiSecretArn;
            return CloudResources.Lambda(this, name, $"{name}Logs", code, handler, seconds, variables, concurrency: 2);
        }

        void Webhook(string name, string path, string integration, Function handler) => new HttpRoute(this, name, new HttpRouteProps
        {
            HttpApi = foundation.Api, RouteKey = HttpRouteKey.With(path, HttpMethod.POST), Integration = new HttpLambdaIntegration(integration, handler),
        });
    }
}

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
