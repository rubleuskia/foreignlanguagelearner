using Amazon.CDK;
using Amazon.CDK.AWS.Lambda;
using Constructs;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>
/// Paid translations and exams: request and temporary-content tables, inference and maintenance queues, the request API, dispatch,
/// inference and maintenance Lambdas, their routes on the foundation API and alarms. Each entity group is built in
/// <c>CloudTranslationStackParts.cs</c>.
/// </summary>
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
        var storage = new TranslationStorage(this);
        var functions = new TranslationFunctions(this, new TranslationFunctionsProps
        {
            Code = code, Foundation = foundation, Storage = storage, OpenAiSecretArn = openAiSecretArn,
        });
        TranslationRoutes.Add(this, foundation, functions.Api);
        TranslationMonitoring.Add(this, foundation, storage, functions);
    }
}
