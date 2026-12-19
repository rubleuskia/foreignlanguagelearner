using System.Text.Json;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.SecretsManager;
using Amazon.CDK.AWS.SQS;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;

namespace ForeignLanguageLearner.Infrastructure;

// Plain builders creating resources in the stack scope with their original construct IDs, so logical IDs stay unchanged.

/// <summary>Billing notification inbox with its stream, the shared dead-letter queue and the maintenance queue.</summary>
internal sealed class BillingStorage
{
    public Table Inbox { get; }
    public Queue DeadLetters { get; }
    public Queue Maintenance { get; }

    public BillingStorage(Stack scope)
    {
        Inbox = CloudResources.Table(scope, "BillingEvents", "event_id", ttl: "delete_after", stream: StreamViewType.KEYS_ONLY);
        DeadLetters = CloudQueues.DeadLetters(scope);
        Maintenance = CloudQueues.WorkQueue(scope, "Maintenance", DeadLetters, 30);
    }
}

internal sealed record BillingFunctionsProps
{
    public required Code Code { get; init; }
    public required CloudFoundationStack Foundation { get; init; }
    public required BillingStorage Storage { get; init; }
    public required CloudBillingOptions Options { get; init; }
}

/// <summary>Billing Lambdas with their account, inbox, Cognito and App Store API key permissions, and their stream, queue and
/// schedule triggers. Only sync, the event worker and reconciliation receive the App Store API key.</summary>
internal sealed class BillingFunctions
{
    public Function Sync { get; }
    public Function IdentityWebhook { get; }
    public Function Webhook { get; }
    public Function Worker { get; }
    public Function Sweep { get; }

    public BillingFunctions(Stack scope, BillingFunctionsProps props)
    {
        var (foundation, storage, options) = (props.Foundation, props.Storage, props.Options);
        var environment = new Dictionary<string, string>(foundation.Common)
        {
            ["BILLING_EVENTS_TABLE"] = storage.Inbox.TableName, ["APPLE_BUNDLE_ID"] = CloudFoundationStack.NativeClientId,
            ["APPLE_APP_ID"] = options.AppAppleId ?? "", ["APPLE_PRODUCTS"] = JsonSerializer.Serialize(options.Products),
            ["APPLE_ROOTS_PATH"] = "/var/task/apple-roots",
        };
        Sync = Lambda("PurchaseSync", "Sync", 29, credentials: true);
        IdentityWebhook = Lambda("AppleIdentityWebhook", "IdentityWebhook", 15);
        Webhook = Lambda("AppleWebhook", "Webhook", 29);
        Worker = Lambda("EventWorker", "EventWorker", 180, credentials: true);
        Sweep = Lambda("Reconciliation", "Maintenance", 600, credentials: true);
        Sweep.AddEnvironment("MAINTENANCE_QUEUE_URL", storage.Maintenance.QueueUrl);
        storage.Maintenance.GrantSendMessages(Sweep);
        storage.Inbox.Grant(Webhook, "dynamodb:PutItem");
        storage.Inbox.Grant(IdentityWebhook, "dynamodb:PutItem");
        Sync.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps { Actions = ["cognito-idp:AdminGetUser"], Resources = [foundation.Pool.UserPoolArn] }));
        foundation.Usage.Grant(Sync, "dynamodb:GetItem");
        foreach (var target in new[] { Worker, Sweep })
            target.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps { Actions = ["cognito-idp:AdminDeleteUser"], Resources = [foundation.Pool.UserPoolArn] }));
        var apiKey = Secret.FromSecretCompleteArn(scope, "AppleApiKey", options.AppleApiSecretArn);
        foreach (var target in new[] { Sync, Worker, Sweep })
        {
            foundation.Accounts.GrantReadWriteData(target);
            foundation.Subscriptions.GrantReadWriteData(target);
            apiKey.GrantRead(target);
        }
        storage.Inbox.GrantReadWriteData(Worker);
        storage.Inbox.GrantReadWriteData(Sweep);
        CloudQueues.Stream(Worker, storage.Inbox, storage.DeadLetters, 1);
        CloudQueues.Consume(Sweep, storage.Maintenance);
        CloudQueues.Schedule(scope, "ReconcileSchedule", Sweep, storage.DeadLetters);

        Function Lambda(string name, string handler, int seconds, bool credentials = false)
        {
            var variables = new Dictionary<string, string>(environment);
            if (credentials) variables["APPLE_API_SECRET_ARN"] = options.AppleApiSecretArn;
            return CloudResources.Lambda(scope, name, $"{name}Logs", props.Code, handler, seconds, variables, concurrency: 2);
        }
    }
}

/// <summary>Billing routes on the foundation API: the JWT-protected purchase sync and the unauthenticated Apple webhooks.</summary>
internal static class BillingRoutes
{
    public static void Add(Stack scope, CloudFoundationStack foundation, BillingFunctions functions)
    {
        new HttpRoute(scope, "SyncRoute", new HttpRouteProps
        {
            HttpApi = foundation.Api, RouteKey = HttpRouteKey.With("/v1/billing/apple/sync", HttpMethod.POST),
            Authorizer = foundation.Authorizer, AuthorizationScopes = [CloudFoundationStack.ScopeName],
            Integration = new HttpLambdaIntegration("PurchaseSync", functions.Sync),
        });
        Webhook("WebhookRoute", "/v1/webhooks/apple", "AppleNotifications", functions.Webhook);
        Webhook("AppleIdentityRoute", "/v1/webhooks/apple-identity", "IdentityNotifications", functions.IdentityWebhook);

        void Webhook(string name, string path, string integration, Function handler) => new HttpRoute(scope, name, new HttpRouteProps
        {
            HttpApi = foundation.Api, RouteKey = HttpRouteKey.With(path, HttpMethod.POST), Integration = new HttpLambdaIntegration(integration, handler),
        });
    }
}

/// <summary>Dead-letter, error, throttle, stream-age and maintenance-backlog alarms on the foundation alarm topic.</summary>
internal static class BillingMonitoring
{
    public static void Add(Stack scope, CloudFoundationStack foundation, BillingStorage storage, BillingFunctions functions)
    {
        var (worker, sweep) = (functions.Worker, functions.Sweep);
        IMetric[] metrics = [storage.DeadLetters.MetricApproximateNumberOfMessagesVisible(), worker.MetricErrors(), sweep.MetricErrors(),
            worker.MetricThrottles(), sweep.MetricThrottles(), new Metric(new MetricProps
            {
                Namespace = "AWS/Lambda", MetricName = "IteratorAge",
                DimensionsMap = new Dictionary<string, string> { ["FunctionName"] = worker.FunctionName }, Statistic = "Maximum",
            })];
        CloudResources.Alarm(scope, "MaintenanceBacklogAge", storage.Maintenance.MetricApproximateAgeOfOldestMessage(), foundation.Alarms, 600);
        for (var index = 0; index < metrics.Length; index++)
            CloudResources.Alarm(scope, $"BillingAlarm{index}", metrics[index], foundation.Alarms, index == 5 ? 300000 : 1);
    }
}
