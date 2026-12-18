using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.SecretsManager;
using Constructs;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed class CloudTranslationStack : Stack
{
    internal static readonly (HttpMethod Method, string Path)[] AssessmentRoutes =
    [
        (HttpMethod.GET, "/v1/exam-attempts/{id}/assessment/{task_id}"),
        (HttpMethod.POST, "/v1/exam-attempts/{id}/assessment/{task_id}"),
        (HttpMethod.POST, "/v1/exam-assessments"),
    ];

    public CloudTranslationStack(Construct scope, string id, StackProps props, CloudFoundationStack foundation, Code code,
        string openAiSecretArn) : base(scope, id, props)
    {
        var requests = CloudResources.Table(this, "Requests", "request_id", ttl: "delete_after", stream: StreamViewType.KEYS_ONLY);
        var contents = CloudResources.Table(this, "TemporaryContents", "request_id", ttl: "delete_after", temporary: true);
        Amazon.CDK.Tags.Of(contents).Add("DataClass", "temporary-content-no-backups");
        var deadLetters = CloudQueues.DeadLetters(this);
        var queue = CloudQueues.WorkQueue(this, "InferenceQueue", deadLetters, 15);
        var maintenance = CloudQueues.WorkQueue(this, "MaintenanceQueue", deadLetters, 30);
        var common = new Dictionary<string, string>(foundation.Common)
        {
            ["TRANSLATION_REQUESTS_TABLE"] = requests.TableName, ["TRANSLATION_CONTENTS_TABLE"] = contents.TableName,
        };
        var api = Lambda("RequestApi", 15);
        api.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["cognito-idp:AdminGetUser"], Resources = [foundation.Pool.UserPoolArn],
        }));
        var dispatch = Lambda("Dispatch", 30, new() { ["TRANSLATION_QUEUE_URL"] = queue.QueueUrl });
        var worker = Lambda("Inference", 90, new() { ["OPENAI_SECRET_ARN"] = openAiSecretArn });
        var sweep = Lambda("Maintenance", 300, new()
        {
            ["TRANSLATION_QUEUE_URL"] = queue.QueueUrl, ["TRANSLATION_MAINTENANCE_URL"] = maintenance.QueueUrl,
        });
        var exams = new ExamStorage(this, "Exams");
        exams.Bind(api);
        exams.Bind(worker);
        foreach (var (method, path) in ExamWebStack.Routes.Concat(AssessmentRoutes)) Route($"Exam{method}{path}", method, path);
        foreach (var target in new[] { api, worker, sweep })
        {
            requests.GrantReadWriteData(target);
            contents.GrantReadWriteData(target);
            foundation.Usage.GrantReadWriteData(target);
            foundation.Accounts.GrantReadData(target);
            foundation.Subscriptions.GrantReadData(target);
        }
        Secret.FromSecretCompleteArn(this, "ProviderKey", openAiSecretArn).GrantRead(worker);
        queue.GrantSendMessages(dispatch);
        queue.GrantSendMessages(sweep);
        maintenance.GrantSendMessages(sweep);
        CloudQueues.Stream(dispatch, requests, deadLetters, 10);
        CloudQueues.Consume(worker, queue);
        CloudQueues.Consume(sweep, maintenance);
        CloudQueues.Schedule(this, "MaintenanceSchedule", sweep, deadLetters);

        (HttpMethod Method, string Path)[] routes =
        [
            (HttpMethod.POST, "/v1/context-analyses"), (HttpMethod.POST, "/v1/word-explanations"), (HttpMethod.GET, "/v1/requests/{id}"),
            (HttpMethod.POST, "/v1/requests/{id}/cancel"), (HttpMethod.GET, "/v1/requests/by-key/{key}"),
        ];
        foreach (var (method, path) in routes) Route($"{method}{path}", method, path);
        IMetric[] metrics = [deadLetters.MetricApproximateNumberOfMessagesVisible(), worker.MetricErrors(), worker.MetricThrottles(),
            queue.MetricApproximateAgeOfOldestMessage(), maintenance.MetricApproximateAgeOfOldestMessage(), sweep.MetricErrors(), dispatch.MetricErrors()];
        for (var index = 0; index < metrics.Length; index++)
            CloudResources.Alarm(this, $"Alarm{index}", metrics[index], foundation.Alarms, index is 3 or 4 ? 600 : 1);

        Function Lambda(string name, int timeout, Dictionary<string, string>? environment = null)
        {
            var variables = new Dictionary<string, string>(common);
            if (environment is not null)
                foreach (var (key, value) in environment) variables[key] = value;
            return CloudResources.Lambda(this, name, $"{name}Logs", code, name, timeout, variables, concurrency: 2);
        }

        void Route(string name, HttpMethod method, string path) => new HttpRoute(this, name, new HttpRouteProps
        {
            HttpApi = foundation.Api, RouteKey = HttpRouteKey.With(path, method), Authorizer = foundation.Authorizer,
            AuthorizationScopes = [CloudFoundationStack.ScopeName], Integration = new HttpLambdaIntegration(name, api),
        });
    }
}
