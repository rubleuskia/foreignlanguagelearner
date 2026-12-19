using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Authorizers;
using Amazon.CDK.AWS.Cognito;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.SNS;
using Constructs;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed record CloudConfiguration(string Stage, string AppleClientId, string AppleTeamId, string AppleKeyId,
    string SignInSecretArn, string CallbackUrl, string DomainPrefix, string[] Products, string? Policy,
    bool AcceptTranslations, bool AcceptAlignments);

/// <summary>
/// Paid cloud foundation: account tables, Sign in with Apple user pool, the shared JWT-protected HTTP API, the account Lambdas and
/// the alarm topic other cloud stacks publish to. Each entity group is built in <c>CloudFoundationStackParts.cs</c>.
/// </summary>
internal sealed class CloudFoundationStack : Stack
{
    public const string ScopeName = "paid-cloud/access";
    public const string NativeClientId = "com.rubleuskia.foreignlanguagelearner";

    public Table Accounts { get; }
    public Table Usage { get; }
    public Table Subscriptions { get; }
    public UserPool Pool { get; }
    public HttpApi Api { get; }
    public HttpJwtAuthorizer Authorizer { get; }
    public Dictionary<string, string> Common { get; }
    public Topic Alarms { get; }

    public CloudFoundationStack(Construct scope, string id, StackProps props, Code code, CloudConfiguration configuration) : base(scope, id, props)
    {
        if (props.Env?.Region != ExamWebStack.DeploymentRegion) throw new ArgumentException("Cloud requires eu-north-1");
        var storage = new CloudAccountStorage(this);
        (Accounts, Usage, Subscriptions) = (storage.Accounts, storage.Usage, storage.Subscriptions);
        var signIn = new CloudSignIn(this, configuration);
        Pool = signIn.Pool;
        var api = new CloudAccountApi(this, signIn);
        (Api, Authorizer) = (api.Api, api.Authorizer);
        Common = CloudFoundationEnvironment.Common(configuration, storage, signIn);
        var functions = new CloudAccountFunctions(this, new CloudAccountFunctionsProps
        {
            Code = code, Configuration = configuration, Environment = Common, Storage = storage, Pool = Pool,
        });
        api.AddRoutes(functions);
        var monitoring = new CloudFoundationMonitoring(this, functions, Api);
        Alarms = monitoring.Topic;

        new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = Api.ApiEndpoint });
        new CfnOutput(this, "UserPoolId", new CfnOutputProps { Value = Pool.UserPoolId });
        new CfnOutput(this, "ClientId", new CfnOutputProps { Value = signIn.Client.UserPoolClientId });
        new CfnOutput(this, "LoginUrl", new CfnOutputProps { Value = signIn.Domain.BaseUrl() });
        new CfnOutput(this, "AlarmTopicArn", new CfnOutputProps { Value = Alarms.TopicArn });
    }
}
