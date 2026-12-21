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

/// <summary>Request table with its stream, the backup-free temporary-content table and the inference and maintenance queues.</summary>
internal sealed class TranslationStorage
{
    public Table Requests { get; }
    public Table Contents { get; }
    public Queue DeadLetters { get; }
    public Queue Inference { get; }
    public Queue Maintenance { get; }

    public TranslationStorage(Stack scope)
    {
        Requests = CloudResources.Table(scope, "Requests", "request_id", ttl: "delete_after", stream: StreamViewType.KEYS_ONLY);
        Contents = CloudResources.Table(scope, "TemporaryContents", "request_id", ttl: "delete_after", temporary: true);
        Amazon.CDK.Tags.Of(Contents).Add("DataClass", "temporary-content-no-backups");
        DeadLetters = CloudQueues.DeadLetters(scope);
        Inference = CloudQueues.WorkQueue(scope, "InferenceQueue", DeadLetters, 15);
        Maintenance = CloudQueues.WorkQueue(scope, "MaintenanceQueue", DeadLetters, 30);
    }
}

internal sealed record TranslationFunctionsProps
{
    public required Code Code { get; init; }
    public required CloudFoundationStack Foundation { get; init; }
    public required TranslationStorage Storage { get; init; }
    public required string OpenAiSecretArn { get; init; }
}

/// <summary>Request API, dispatch, inference and maintenance Lambdas with exam storage, table, queue and model-key permissions and
/// their stream, queue and schedule triggers. Only the inference worker can read the model provider key.</summary>
internal sealed class TranslationFunctions
{
    public Function Api { get; }
    public Function Dispatch { get; }
    public Function Worker { get; }
    public Function Sweep { get; }

    public TranslationFunctions(Stack scope, TranslationFunctionsProps props)
    {
        var (foundation, storage) = (props.Foundation, props.Storage);
        var common = new Dictionary<string, string>(foundation.Common)
        {
            ["TRANSLATION_REQUESTS_TABLE"] = storage.Requests.TableName, ["TRANSLATION_CONTENTS_TABLE"] = storage.Contents.TableName,
        };
        Api = Lambda("RequestApi", 15);
        Api.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["cognito-idp:AdminGetUser"], Resources = [foundation.Pool.UserPoolArn],
        }));
        Dispatch = Lambda("Dispatch", 30, new() { ["TRANSLATION_QUEUE_URL"] = storage.Inference.QueueUrl });
        Worker = Lambda("Inference", 90, new() { ["OPENAI_SECRET_ARN"] = props.OpenAiSecretArn });
        Sweep = Lambda("Maintenance", 300, new()
        {
            ["TRANSLATION_QUEUE_URL"] = storage.Inference.QueueUrl, ["TRANSLATION_MAINTENANCE_URL"] = storage.Maintenance.QueueUrl,
        });
        var exams = new ExamStorage(scope, "Exams");
        exams.Bind(Api);
        exams.Bind(Worker);
        foreach (var target in new[] { Api, Worker, Sweep })
        {
            storage.Requests.GrantReadWriteData(target);
            storage.Contents.GrantReadWriteData(target);
            foundation.Usage.GrantReadWriteData(target);
            foundation.Accounts.GrantReadData(target);
            foundation.Subscriptions.GrantReadData(target);
        }
        Secret.FromSecretCompleteArn(scope, "ProviderKey", props.OpenAiSecretArn).GrantRead(Worker);
        storage.Inference.GrantSendMessages(Dispatch);
        storage.Inference.GrantSendMessages(Sweep);
        storage.Maintenance.GrantSendMessages(Sweep);
        CloudQueues.Stream(Dispatch, storage.Requests, storage.DeadLetters, 10);
        CloudQueues.Consume(Worker, storage.Inference);
        CloudQueues.Consume(Sweep, storage.Maintenance);
        CloudQueues.Schedule(scope, "MaintenanceSchedule", Sweep, storage.DeadLetters);

        Function Lambda(string name, int timeout, Dictionary<string, string>? environment = null)
        {
            var variables = new Dictionary<string, string>(common);
            if (environment is not null)
                foreach (var (key, value) in environment) variables[key] = value;
            return CloudResources.Lambda(scope, name, $"{name}Logs", props.Code, name, timeout, variables, concurrency: 2);
        }
    }
}

/// <summary>JWT-protected exam, assessment and translation request routes on the foundation API, all served by the request API.</summary>
internal static class TranslationRoutes
{
    private static readonly (HttpMethod Method, string Path)[] Requests =
    [
        (HttpMethod.POST, "/v1/context-analyses"), (HttpMethod.POST, "/v1/word-explanations"), (HttpMethod.GET, "/v1/requests/{id}"),
        (HttpMethod.POST, "/v1/requests/{id}/cancel"), (HttpMethod.GET, "/v1/requests/by-key/{key}"),
    ];

    public static void Add(Stack scope, CloudFoundationStack foundation, Function api)
    {
        foreach (var (method, path) in ExamWebStack.Routes.Concat(CloudTranslationStack.AssessmentRoutes)) Route($"Exam{method}{path}", method, path);
        foreach (var (method, path) in Requests) Route($"{method}{path}", method, path);

        void Route(string name, HttpMethod method, string path) => new HttpRoute(scope, name, new HttpRouteProps
        {
            HttpApi = foundation.Api, RouteKey = HttpRouteKey.With(path, method), Authorizer = foundation.Authorizer,
            AuthorizationScopes = [CloudFoundationStack.ScopeName], Integration = new HttpLambdaIntegration(name, api),
        });
    }
}

/// <summary>Dead-letter, worker, queue-age, maintenance and model provider alarms on the foundation alarm topic.</summary>
internal static class TranslationMonitoring
{
    public static void Add(Stack scope, CloudFoundationStack foundation, TranslationStorage storage, TranslationFunctions functions)
    {
        IMetric[] metrics = [storage.DeadLetters.MetricApproximateNumberOfMessagesVisible(), functions.Worker.MetricErrors(),
            functions.Worker.MetricThrottles(), storage.Inference.MetricApproximateAgeOfOldestMessage(),
            storage.Maintenance.MetricApproximateAgeOfOldestMessage(), functions.Sweep.MetricErrors(), functions.Dispatch.MetricErrors()];
        for (var index = 0; index < metrics.Length; index++)
            CloudResources.Alarm(scope, $"Alarm{index}", metrics[index], foundation.Alarms, index is 3 or 4 ? 600 : 1);
        CloudResources.InferenceAlarms(scope, "translation", foundation.Alarms);
    }
}
