using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Authorizers;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.Cognito;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.SecretsManager;
using Amazon.CDK.AWS.SNS;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;
using ValueType = Amazon.CDK.AWS.DynamoDB.AttributeType;

namespace ForeignLanguageLearner.Infrastructure;

// Like the alignment builders, these are plain classes that create resources directly in the stack scope with their original
// construct IDs; a child Construct would change every logical ID and make CloudFormation replace the retained tables and user pool.

/// <summary>Retained account, usage-counter and subscription tables.</summary>
internal sealed class CloudAccountStorage
{
    public Table Accounts { get; }
    public Table Usage { get; }
    public Table Subscriptions { get; }

    public CloudAccountStorage(Stack scope)
    {
        Accounts = CloudResources.Table(scope, "Accounts", "user_id");
        Accounts.AddGlobalSecondaryIndex(new GlobalSecondaryIndexProps
        {
            IndexName = "AppleSubject", PartitionKey = new Amazon.CDK.AWS.DynamoDB.Attribute { Name = "apple_subject", Type = ValueType.STRING },
            ProjectionType = ProjectionType.KEYS_ONLY,
        });
        Usage = CloudResources.Table(scope, "Usage", "counter_id", ttl: "delete_after");
        Subscriptions = CloudResources.Table(scope, "Subscriptions", "chain_key");
    }
}

/// <summary>Cognito user pool federated with Sign in with Apple, its resource-server scope, native client and hosted domain.</summary>
internal sealed class CloudSignIn
{
    public UserPool Pool { get; }
    public UserPoolClient Client { get; }
    public UserPoolDomain Domain { get; }

    public CloudSignIn(Stack scope, CloudConfiguration configuration)
    {
        Pool = new UserPool(scope, "AccountsPool", new UserPoolProps
        {
            SelfSignUpEnabled = false, AccountRecovery = AccountRecovery.NONE, DeletionProtection = true, RemovalPolicy = RemovalPolicy.RETAIN,
        });
        var apple = new UserPoolIdentityProviderApple(scope, "AppleSignIn", new UserPoolIdentityProviderAppleProps
        {
            UserPool = Pool, ClientId = configuration.AppleClientId, TeamId = configuration.AppleTeamId, KeyId = configuration.AppleKeyId,
            PrivateKeyValue = SecretValue.SecretsManager(configuration.SignInSecretArn, new SecretsManagerSecretOptions { JsonField = "private_key" }),
            Scopes = ["email", "name"], AttributeMapping = new AttributeMapping { Email = ProviderAttribute.APPLE_EMAIL },
        });
        var access = new ResourceServerScope(new ResourceServerScopeProps { ScopeName = "access", ScopeDescription = "Access own cloud account" });
        var resource = Pool.AddResourceServer("PaidCloudScope", new UserPoolResourceServerOptions { Identifier = "paid-cloud", Scopes = [access] });
        Client = Pool.AddClient("NativeApp", new UserPoolClientOptions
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
        Client.Node.AddDependency(apple);
        Domain = Pool.AddDomain("Login", new UserPoolDomainOptions { CognitoDomain = new CognitoDomainOptions { DomainPrefix = configuration.DomainPrefix } });
    }
}

/// <summary>Default cloud product policy used when the deployment supplies none; serialized into <c>CLOUD_POLICY</c>.</summary>
internal sealed record CloudPolicyDefaults
{
    [JsonPropertyName("version")] public string Version { get; init; } = "cloud-v1";
    [JsonPropertyName("products")] public Dictionary<string, string> Products { get; init; } = [];
    [JsonPropertyName("daily_limit")] public int DailyLimit { get; init; } = 20;
    [JsonPropertyName("concurrent_limit")] public int ConcurrentLimit { get; init; } = 2;
    [JsonPropertyName("per_user_concurrent")] public int PerUserConcurrent { get; init; } = 1;
    [JsonPropertyName("per_user_minute")] public int PerUserMinute { get; init; } = 5;
    [JsonPropertyName("model")] public string Model { get; init; } = "gpt-5-mini";
    [JsonPropertyName("output_tokens")] public int OutputTokens { get; init; } = 2048;
}

/// <summary>Environment shared by every paid-cloud Lambda, in this and the dependent cloud stacks.</summary>
internal static class CloudFoundationEnvironment
{
    public static Dictionary<string, string> Common(CloudConfiguration configuration, CloudAccountStorage storage, CloudSignIn signIn) => new()
    {
        ["CLOUD_POLICY"] = configuration.Policy ?? JsonSerializer.Serialize(new CloudPolicyDefaults()),
        ["ACCEPT_TRANSLATIONS"] = configuration.AcceptTranslations ? "true" : "false",
        ["ACCEPT_ALIGNMENTS"] = configuration.AcceptAlignments ? "true" : "false",
        ["USAGE_TABLE"] = storage.Usage.TableName, ["ACCOUNTS_TABLE"] = storage.Accounts.TableName,
        ["SUBSCRIPTIONS_TABLE"] = storage.Subscriptions.TableName,
        ["APPLE_ENVIRONMENT"] = configuration.Stage == "prod" ? "Production" : "Sandbox",
        ["JWT_ISSUER"] = signIn.Pool.UserPoolProviderUrl, ["JWT_CLIENT_ID"] = signIn.Client.UserPoolClientId,
        ["JWT_SCOPE"] = CloudFoundationStack.ScopeName,
        ["USER_POOL_ID"] = signIn.Pool.UserPoolId, ["APPLE_PRODUCTS"] = JsonSerializer.Serialize(configuration.Products),
        ["APPLE_IDENTITY_AUDIENCES"] = JsonSerializer.Serialize(new[] { configuration.AppleClientId, CloudFoundationStack.NativeClientId }),
    };
}

internal sealed record CloudAccountFunctionsProps
{
    public required Code Code { get; init; }
    public required CloudConfiguration Configuration { get; init; }
    public required IReadOnlyDictionary<string, string> Environment { get; init; }
    public required CloudAccountStorage Storage { get; init; }
    public required UserPool Pool { get; init; }
}

/// <summary>The account API and account-deletion Lambdas with their table, Cognito and Apple sign-in key permissions.</summary>
internal sealed class CloudAccountFunctions
{
    public Function Account { get; }
    public Function Deletion { get; }

    public CloudAccountFunctions(Stack scope, CloudAccountFunctionsProps props)
    {
        var (storage, configuration, pool) = (props.Storage, props.Configuration, props.Pool);
        var common = new Dictionary<string, string>(props.Environment);
        Account = CloudResources.Lambda(scope, "AccountApi", "AccountLogs", props.Code, "Account", 15, common);
        Account.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps { Actions = ["cognito-idp:AdminGetUser"], Resources = [pool.UserPoolArn] }));
        storage.Accounts.GrantReadWriteData(Account);
        storage.Subscriptions.GrantReadData(Account);
        storage.Usage.GrantReadData(Account);

        var deletionEnvironment = new Dictionary<string, string>(props.Environment)
        {
            ["APPLE_SIGNIN_SECRET_ARN"] = configuration.SignInSecretArn, ["APPLE_NATIVE_CLIENT_ID"] = CloudFoundationStack.NativeClientId,
            ["APPLE_TEAM_ID"] = configuration.AppleTeamId, ["APPLE_SIGNIN_KEY_ID"] = configuration.AppleKeyId,
        };
        Deletion = CloudResources.Lambda(scope, "DeleteAccount", "DeletionLogs", props.Code, "DeleteAccount", 29, deletionEnvironment);
        storage.Accounts.GrantReadWriteData(Deletion);
        Deletion.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["cognito-idp:AdminDeleteUser", "cognito-idp:AdminGetUser"], Resources = [pool.UserPoolArn],
        }));
        Secret.FromSecretCompleteArn(scope, "AppleDeletionKey", configuration.SignInSecretArn).GrantRead(Deletion);
    }
}

/// <summary>The shared paid-cloud HTTP API, its JWT authorizer and stage throttling, and the account routes.</summary>
internal sealed class CloudAccountApi
{
    public HttpApi Api { get; }
    public HttpJwtAuthorizer Authorizer { get; }

    public CloudAccountApi(Stack scope, CloudSignIn signIn)
    {
        Api = new HttpApi(scope, "CloudApi");
        Authorizer = new HttpJwtAuthorizer("Sessions", signIn.Pool.UserPoolProviderUrl,
            new HttpJwtAuthorizerProps { JwtAudience = [signIn.Client.UserPoolClientId] });
    }

    public void AddRoutes(CloudAccountFunctions functions)
    {
        Route(HttpMethod.DELETE, "/v1/me", "DeleteAccount", functions.Deletion);
        foreach (var route in new[] { "/v1/me", "/v1/me/entitlements", "/v1/products" })
            Route(HttpMethod.GET, route, $"GET{route}", functions.Account);
        HttpApiStage.Throttle(Api, burst: 10, rate: 5);
    }

    private void Route(HttpMethod method, string path, string id, Function handler) => Api.AddRoutes(new AddRoutesOptions
    {
        Path = path, Methods = [method], Authorizer = Authorizer, AuthorizationScopes = [CloudFoundationStack.ScopeName],
        Integration = new HttpLambdaIntegration(id, handler),
    });
}

/// <summary>Operations alarm topic shared by all cloud stacks, with the account and API error alarms.</summary>
internal sealed class CloudFoundationMonitoring
{
    public Topic Topic { get; }

    public CloudFoundationMonitoring(Stack scope, CloudAccountFunctions functions, HttpApi api)
    {
        Topic = new Topic(scope, "OperationsAlarms");
        CloudResources.Alarm(scope, "AccountErrors", functions.Account.MetricErrors(), Topic);
        CloudResources.Alarm(scope, "CloudApiServerErrors", api.MetricServerError(), Topic);
    }
}
