using System.Text.Json;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Authorizers;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.CloudWatch.Actions;
using Amazon.CDK.AWS.Cognito;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.SecretsManager;
using Amazon.CDK.AWS.SNS;
using Constructs;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;
using ValueType = Amazon.CDK.AWS.DynamoDB.AttributeType;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed record CloudConfiguration(string Stage, string AppleClientId, string AppleTeamId, string AppleKeyId,
    string SignInSecretArn, string CallbackUrl, string DomainPrefix, string[] Products, string? Policy,
    bool AcceptTranslations, bool AcceptAlignments);

internal sealed class CloudFoundationStack : Stack
{
    public const string ScopeName = "paid-cloud/access";
    public const string NativeClientId = "com.rubleuskia.foreignlanguagelearner";
    private const string DefaultPolicy = """
        {"version":"cloud-v1","products":{},"daily_limit":20,"concurrent_limit":2,"per_user_concurrent":1,"per_user_minute":5,"model":"gpt-5-mini","output_tokens":2048}
        """;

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
        Accounts = CloudResources.Table(this, "Accounts", "user_id");
        Accounts.AddGlobalSecondaryIndex(new GlobalSecondaryIndexProps
        {
            IndexName = "AppleSubject", PartitionKey = new Amazon.CDK.AWS.DynamoDB.Attribute { Name = "apple_subject", Type = ValueType.STRING },
            ProjectionType = ProjectionType.KEYS_ONLY,
        });
        Usage = CloudResources.Table(this, "Usage", "counter_id", ttl: "delete_after");
        Subscriptions = CloudResources.Table(this, "Subscriptions", "chain_key");
        Pool = new UserPool(this, "AccountsPool", new UserPoolProps
        {
            SelfSignUpEnabled = false, AccountRecovery = AccountRecovery.NONE, DeletionProtection = true, RemovalPolicy = RemovalPolicy.RETAIN,
        });
        var apple = new UserPoolIdentityProviderApple(this, "AppleSignIn", new UserPoolIdentityProviderAppleProps
        {
            UserPool = Pool, ClientId = configuration.AppleClientId, TeamId = configuration.AppleTeamId, KeyId = configuration.AppleKeyId,
            PrivateKeyValue = SecretValue.SecretsManager(configuration.SignInSecretArn, new SecretsManagerSecretOptions { JsonField = "private_key" }),
            Scopes = ["email", "name"], AttributeMapping = new AttributeMapping { Email = ProviderAttribute.APPLE_EMAIL },
        });
        var access = new ResourceServerScope(new ResourceServerScopeProps { ScopeName = "access", ScopeDescription = "Access own cloud account" });
        var resource = Pool.AddResourceServer("PaidCloudScope", new UserPoolResourceServerOptions { Identifier = "paid-cloud", Scopes = [access] });
        var client = Pool.AddClient("NativeApp", new UserPoolClientOptions
        {
            GenerateSecret = false, SupportedIdentityProviders = [UserPoolClientIdentityProvider.APPLE], PreventUserExistenceErrors = true,
            EnableTokenRevocation = true, AccessTokenValidity = Duration.Minutes(15), IdTokenValidity = Duration.Minutes(15),
            RefreshTokenValidity = Duration.Days(30),
            OAuth = new OAuthSettings
            {
                Flows = new OAuthFlows { AuthorizationCodeGrant = true }, CallbackUrls = [configuration.CallbackUrl],
                Scopes = [OAuthScope.OPENID, OAuthScope.EMAIL, OAuthScope.COGNITO_ADMIN, OAuthScope.ResourceServer(resource, access)],
            },
        });
        client.Node.AddDependency(apple);
        var domain = Pool.AddDomain("Login", new UserPoolDomainOptions { CognitoDomain = new CognitoDomainOptions { DomainPrefix = configuration.DomainPrefix } });
        Api = new HttpApi(this, "CloudApi");
        Authorizer = new HttpJwtAuthorizer("Sessions", Pool.UserPoolProviderUrl, new HttpJwtAuthorizerProps { JwtAudience = [client.UserPoolClientId] });
        Common = new Dictionary<string, string>
        {
            ["CLOUD_POLICY"] = configuration.Policy ?? DefaultPolicy,
            ["ACCEPT_TRANSLATIONS"] = configuration.AcceptTranslations ? "true" : "false",
            ["ACCEPT_ALIGNMENTS"] = configuration.AcceptAlignments ? "true" : "false",
            ["USAGE_TABLE"] = Usage.TableName, ["ACCOUNTS_TABLE"] = Accounts.TableName, ["SUBSCRIPTIONS_TABLE"] = Subscriptions.TableName,
            ["APPLE_ENVIRONMENT"] = configuration.Stage == "prod" ? "Production" : "Sandbox",
            ["JWT_ISSUER"] = Pool.UserPoolProviderUrl, ["JWT_CLIENT_ID"] = client.UserPoolClientId, ["JWT_SCOPE"] = ScopeName,
            ["USER_POOL_ID"] = Pool.UserPoolId, ["APPLE_PRODUCTS"] = JsonSerializer.Serialize(configuration.Products),
            ["APPLE_IDENTITY_AUDIENCES"] = JsonSerializer.Serialize(new[] { configuration.AppleClientId, NativeClientId }),
        };
        var account = CloudResources.Lambda(this, "AccountApi", "AccountLogs", code, "Account", 15, Common);
        account.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps { Actions = ["cognito-idp:AdminGetUser"], Resources = [Pool.UserPoolArn] }));
        Accounts.GrantReadWriteData(account);
        Subscriptions.GrantReadData(account);
        Usage.GrantReadData(account);

        var deletionEnvironment = new Dictionary<string, string>(Common)
        {
            ["APPLE_SIGNIN_SECRET_ARN"] = configuration.SignInSecretArn, ["APPLE_NATIVE_CLIENT_ID"] = NativeClientId,
            ["APPLE_TEAM_ID"] = configuration.AppleTeamId, ["APPLE_SIGNIN_KEY_ID"] = configuration.AppleKeyId,
        };
        var deletion = CloudResources.Lambda(this, "DeleteAccount", "DeletionLogs", code, "DeleteAccount", 29, deletionEnvironment);
        Accounts.GrantReadWriteData(deletion);
        deletion.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["cognito-idp:AdminDeleteUser", "cognito-idp:AdminGetUser"], Resources = [Pool.UserPoolArn],
        }));
        Secret.FromSecretCompleteArn(this, "AppleDeletionKey", configuration.SignInSecretArn).GrantRead(deletion);
        AddRoute(HttpMethod.DELETE, "/v1/me", "DeleteAccount", deletion);
        foreach (var route in new[] { "/v1/me", "/v1/me/entitlements", "/v1/products" })
            AddRoute(HttpMethod.GET, route, $"GET{route}", account);
        ((CfnStage)Api.DefaultStage!.Node.DefaultChild!).DefaultRouteSettings = new CfnStage.RouteSettingsProperty
        {
            ThrottlingBurstLimit = 10, ThrottlingRateLimit = 5,
        };

        Alarms = new Topic(this, "OperationsAlarms");
        CloudResources.Alarm(this, "AccountErrors", account.MetricErrors(), Alarms);
        CloudResources.Alarm(this, "CloudApiServerErrors", Api.MetricServerError(), Alarms);
        new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = Api.ApiEndpoint });
        new CfnOutput(this, "UserPoolId", new CfnOutputProps { Value = Pool.UserPoolId });
        new CfnOutput(this, "ClientId", new CfnOutputProps { Value = client.UserPoolClientId });
        new CfnOutput(this, "LoginUrl", new CfnOutputProps { Value = domain.BaseUrl() });
        new CfnOutput(this, "AlarmTopicArn", new CfnOutputProps { Value = Alarms.TopicArn });
    }

    private void AddRoute(HttpMethod method, string path, string id, Function handler) => Api.AddRoutes(new AddRoutesOptions
    {
        Path = path, Methods = [method], Authorizer = Authorizer, AuthorizationScopes = [ScopeName],
        Integration = new HttpLambdaIntegration(id, handler),
    });
}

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
}
