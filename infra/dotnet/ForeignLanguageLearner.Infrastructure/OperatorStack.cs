using System.Text.RegularExpressions;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Authorizers;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.SNS;
using Constructs;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed record OperatorOptions
{
    public required string GoogleClientId { get; init; }
    public required string GoogleClientSecretArn { get; init; }
    public required string LoginDomainPrefix { get; init; }
    public required int DailyModelLimit { get; init; }
    public required string OpenAiSecretArn { get; init; }
    public required bool AlignmentEnabled { get; init; }
    /// <summary>Library book IDs anyone may list and download without signing in (first-run tutorial books).</summary>
    public IReadOnlyList<string> FreeLibraryBooks { get; init; } = DefaultFreeLibraryBooks;
    public static readonly IReadOnlyList<string> DefaultFreeLibraryBooks = ["saint-exupery-maly-ksiaze"];
}

/// <summary>
/// Operator backend: the Google-federated operator user pool, request and sync report tables, the throttled JWT-protected HTTP API, the operator Lambda with
/// library, exam and model access, and its alarms. Each entity group is built in <c>OperatorStackParts.cs</c>.
/// </summary>
internal sealed class OperatorStack : Stack
{
    public const string ScopeName = "aws.cognito.signin.user.admin";
    public HttpApi Api { get; }
    public HttpJwtAuthorizer Authorizer { get; }
    public Table Table { get; }
    public Dictionary<string, string> Common { get; }
    public Topic Alarms { get; }

    public OperatorStack(Construct scope, string id, StackProps props, Code code, OperatorOptions options) : base(scope, id, props)
    {
        if (props.Env?.Region != ExamWebStack.DeploymentRegion) throw new ArgumentException("Operator requires eu-north-1");
        if (!Regex.IsMatch(options.GoogleClientId, @"\A[0-9]+-[a-z0-9]+\.apps\.googleusercontent\.com\z"))
            throw new ArgumentException("googleClientId must be a Google OAuth web client ID");
        if (!Regex.IsMatch(options.GoogleClientSecretArn, $@"\Aarn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:{Regex.Escape(Account)}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
            throw new ArgumentException("googleClientSecretArn must be a complete secret ARN in the selected project and Region");
        if (!Regex.IsMatch(options.LoginDomainPrefix, @"\A[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\z")) throw new ArgumentException("Invalid operatorLoginDomainPrefix");
        if (options.DailyModelLimit is < 1 or > 1000) throw new ArgumentException("dailyModelLimit must be 1..1000");
        if (!Regex.IsMatch(options.OpenAiSecretArn, $@"\Aarn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:{Regex.Escape(Account)}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
            throw new ArgumentException("openaiSecretArn must be a complete secret ARN in the selected project and Region");
        if (options.FreeLibraryBooks.Any(book => !Regex.IsMatch(book, @"\A[a-z0-9-]{1,120}\z")))
            throw new ArgumentException("freeLibraryBooks must be comma-separated library book IDs");
        var signIn = new OperatorSignIn(this, options);
        Table = OperatorStorage.Requests(this);
        var syncReports = OperatorStorage.SyncReports(this);
        var api = new OperatorHttpApi(this, signIn);
        (Api, Authorizer) = (api.Api, api.Authorizer);
        Common = OperatorEnvironment.Common(options, signIn, Table);
        var handler = new OperatorHandler(this, new OperatorHandlerProps { Code = code, Environment = Common, Table = Table, SyncReports = syncReports, Options = options });
        api.AddRoutes(handler.Function);
        Alarms = new OperatorMonitoring(this, handler, Api).Topic;

        new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = Api.ApiEndpoint });
        new CfnOutput(this, "UserPoolId", new CfnOutputProps { Value = signIn.Pool.UserPoolId });
        new CfnOutput(this, "ClientId", new CfnOutputProps { Value = signIn.Client.UserPoolClientId });
        new CfnOutput(this, "LoginUrl", new CfnOutputProps { Value = signIn.Domain.BaseUrl() });
        new CfnOutput(this, "OperatorGroupName", new CfnOutputProps { Value = OperatorSignIn.GroupName });
        new CfnOutput(this, "OpenAIModelId", new CfnOutputProps { Value = "gpt-5-mini" });
        new CfnOutput(this, "AlarmTopicArn", new CfnOutputProps { Value = Alarms.TopicArn });
    }
}
