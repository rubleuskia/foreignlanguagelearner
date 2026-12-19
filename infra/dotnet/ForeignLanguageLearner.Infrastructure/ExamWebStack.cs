using System.Text.RegularExpressions;
using Amazon.CDK;
using Amazon.CDK.AWS.Lambda;
using Constructs;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>
/// Isolated exam website: the private CloudFront-served site bucket with the admin SPA, the user pool with hosted login and the
/// administrator group, exam storage, the exam Lambda behind a JWT-protected HTTP API, and the site publication with its runtime
/// configuration. Each entity group is built in <c>ExamWebStackParts.cs</c>.
/// </summary>
internal sealed partial class ExamWebStack : Stack
{
    public const string DeploymentRegion = "eu-north-1";

    internal static readonly (HttpMethod Method, string Path)[] Routes =
    [
        (HttpMethod.GET, "/v1/exams"),
        (HttpMethod.GET, "/v1/exams/{id}"),
        (HttpMethod.GET, "/v1/exams/{id}/revisions/{revision}"),
        (HttpMethod.GET, "/v1/exams/{id}/revisions/{revision}/sources/{source_id}/download"),
        (HttpMethod.GET, "/v1/exam-attempts"),
        (HttpMethod.POST, "/v1/exam-attempts"),
        (HttpMethod.GET, "/v1/exam-attempts/{id}"),
        (HttpMethod.PUT, "/v1/exam-attempts/{id}"),
        (HttpMethod.POST, "/v1/exam-attempts/{id}/submit"),
    ];

    public const string AdminGroupName = "exam-admins";

    // Admin-only routes: the Lambda additionally requires AdminGroupName in cognito:groups.
    // CloudTranslationStack and OperatorStack reuse Routes, never AdminRoutes.
    internal static readonly (HttpMethod Method, string Path)[] AdminRoutes =
    [
        (HttpMethod.GET, "/v1/admin/session"),
        (HttpMethod.GET, "/v1/admin/flags"),
        (HttpMethod.GET, "/v1/admin/exams"),
        (HttpMethod.GET, "/v1/admin/exams/{id}"),
        (HttpMethod.GET, "/v1/admin/exams/{id}/revisions/{revision}"),
        (HttpMethod.GET, "/v1/admin/exams/{id}/revisions/{revision}/student"),
        (HttpMethod.GET, "/v1/admin/exams/{id}/revisions/{revision}/assets"),
        (HttpMethod.GET, "/v1/admin/exams/{id}/revisions/{revision}/export"),
        (HttpMethod.GET, "/v1/admin/exams/{id}/notes"),
        (HttpMethod.POST, "/v1/admin/exams/{id}/notes"),
        (HttpMethod.PATCH, "/v1/admin/exams/{id}/notes/{note_id}"),
        (HttpMethod.PUT, "/v1/admin/exams/{id}/canonical"),
        (HttpMethod.DELETE, "/v1/admin/exams/{id}/canonical"),
        (HttpMethod.GET, "/v1/admin/exams/{id}/drafts"),
        (HttpMethod.POST, "/v1/admin/exams/{id}/drafts"),
        (HttpMethod.GET, "/v1/admin/exams/{id}/drafts/{draft_id}"),
        (HttpMethod.PUT, "/v1/admin/exams/{id}/drafts/{draft_id}"),
        (HttpMethod.DELETE, "/v1/admin/exams/{id}/drafts/{draft_id}"),
        (HttpMethod.POST, "/v1/admin/exams/{id}/drafts/{draft_id}/publish"),
        (HttpMethod.GET, "/v1/admin/exams/{id}/audit"),
    ];

    public ExamWebStack(Construct scope, string id, StackProps props, Code code, string domainPrefix, string webRoot)
        : base(scope, id, props)
    {
        if (props.Env?.Region != DeploymentRegion) throw new ArgumentException($"Exam web requires {DeploymentRegion}");
        if (!DomainPrefixPattern().IsMatch(domainPrefix)) throw new ArgumentException("Invalid Cognito hosted-login prefix");
        var content = new ExamSiteContent(webRoot);

        var site = new ExamSite(this);
        var signIn = new ExamStudentSignIn(this, site, domainPrefix);
        var storage = new ExamStorage(this, "StudentExamStorage");
        storage.AllowBrowserDownloads(site.Origin);
        var handler = ExamHandler.Create(this, code, signIn, site.Origin, storage);
        var api = new ExamHttpApi(this, signIn, site.Origin, handler);
        site.Publish(content, signIn, api.Api);

        _ = new CfnOutput(this, "SiteUrl", new CfnOutputProps { Value = $"{site.Origin}/" });
        _ = new CfnOutput(this, "AdminUrl", new CfnOutputProps { Value = site.AdminUrl });
        _ = new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = api.Api.ApiEndpoint });
        _ = new CfnOutput(this, "UserPoolId", new CfnOutputProps { Value = signIn.Pool.UserPoolId });
    }

    [GeneratedRegex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")]
    private static partial Regex DomainPrefixPattern();
}
