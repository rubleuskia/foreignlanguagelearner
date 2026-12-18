using System.Globalization;
using System.Text.RegularExpressions;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Authorizers;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.Cognito;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.S3;
using Amazon.CDK.AWS.SecretsManager;
using Amazon.CDK.AWS.SNS;
using Constructs;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed class OperatorStack : Stack
{
    public const string ScopeName = "aws.cognito.signin.user.admin";
    public HttpApi Api { get; }
    public HttpJwtAuthorizer Authorizer { get; }
    public Table Table { get; }
    public Dictionary<string, string> Common { get; }
    public Topic Alarms { get; }

    public OperatorStack(Construct scope, string id, StackProps props, Code code, string username, int dailyModelLimit,
        string openAiSecretArn, bool alignmentEnabled) : base(scope, id, props)
    {
        if (props.Env?.Region != ExamWebStack.DeploymentRegion) throw new ArgumentException("Operator requires eu-north-1");
        if (!Regex.IsMatch(username, @"\A[A-Za-z0-9_.@+-]{1,64}\z")) throw new ArgumentException("Invalid operatorUsername");
        if (dailyModelLimit is < 1 or > 1000) throw new ArgumentException("dailyModelLimit must be 1..1000");
        if (!Regex.IsMatch(openAiSecretArn, $@"\Aarn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:{Regex.Escape(Account)}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
            throw new ArgumentException("openaiSecretArn must be a complete secret ARN in the selected project and Region");
        var pool = new UserPool(this, "OperatorPool", new UserPoolProps
        {
            SelfSignUpEnabled = false, SignInAliases = new SignInAliases { Username = true }, SignInCaseSensitive = true,
            AccountRecovery = AccountRecovery.NONE, DeletionProtection = true, RemovalPolicy = RemovalPolicy.RETAIN,
            PasswordPolicy = new PasswordPolicy
            {
                MinLength = 14, RequireDigits = true, RequireLowercase = true, RequireUppercase = true, RequireSymbols = true,
            },
        });
        var client = pool.AddClient("OperatorClient", new UserPoolClientOptions
        {
            GenerateSecret = false, PreventUserExistenceErrors = true, EnableTokenRevocation = true, DisableOAuth = true,
            AuthFlows = new AuthFlow { UserSrp = true, UserPassword = true }, AccessTokenValidity = Duration.Minutes(15),
            IdTokenValidity = Duration.Minutes(15),
            // Cloud Control keeps an operator session for smoke checks; one sign-in per month. Access tokens stay 15 minutes.
            RefreshTokenValidity = Duration.Days(30),
        });
        Table = new Table(this, "OperatorRequests", new TableProps
        {
            PartitionKey = new Amazon.CDK.AWS.DynamoDB.Attribute { Name = "id", Type = AttributeType.STRING },
            BillingMode = BillingMode.PAY_PER_REQUEST, Encryption = TableEncryption.AWS_MANAGED, TimeToLiveAttribute = "delete_after",
            RemovalPolicy = RemovalPolicy.RETAIN, PointInTimeRecoverySpecification = new PointInTimeRecoverySpecification { PointInTimeRecoveryEnabled = false },
        });
        Api = new HttpApi(this, "OperatorApi");
        Authorizer = new HttpJwtAuthorizer("OperatorJwt", pool.UserPoolProviderUrl, new HttpJwtAuthorizerProps { JwtAudience = [client.UserPoolClientId] });
        var stage = (CfnStage)Api.DefaultStage!.Node.DefaultChild!;
        stage.DefaultRouteSettings = new CfnStage.RouteSettingsProperty { ThrottlingBurstLimit = 4, ThrottlingRateLimit = 2 };
        var accessLogs = new LogGroup(this, "AccessLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK });
        stage.AccessLogSettings = new CfnStage.AccessLogSettingsProperty
        {
            DestinationArn = accessLogs.LogGroupArn,
            Format = """{"requestId":"$context.requestId","status":"$context.status","routeKey":"$context.routeKey","latency":"$context.responseLatency"}""",
        };
        Common = new Dictionary<string, string>
        {
            ["JWT_ISSUER"] = pool.UserPoolProviderUrl, ["JWT_CLIENT_ID"] = client.UserPoolClientId,
            ["OPERATOR_USERNAME"] = username, ["OPERATOR_TABLE"] = Table.TableName,
            ["DAILY_MODEL_LIMIT"] = dailyModelLimit.ToString(CultureInfo.InvariantCulture), ["OPERATOR_ALIGNMENT"] = alignmentEnabled ? "true" : "false",
        };
        var handlerLogs = new LogGroup(this, "HandlerLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK });
        var handler = new Function(this, "OperatorHandler", new FunctionProps
        {
            Runtime = Runtime.PROVIDED_AL2023, Code = code, Handler = "Operator", MemorySize = 256,
            Timeout = Duration.Seconds(28), ReservedConcurrentExecutions = 2, Environment = Common, LogGroup = handlerLogs,
        });
        var library = Bucket.FromBucketName(this, "BookLibrary", $"fll-book-library-{Account}-{Region}");
        handler.AddEnvironment("BOOK_LIBRARY_BUCKET", library.BucketName);
        library.GrantRead(handler, "library/*");
        new CfnOutput(this, "BookLibraryBucket", new CfnOutputProps { Value = library.BucketName });
        Table.GrantReadWriteData(handler);
        var exams = new ExamStorage(this, "Exams");
        exams.Bind(handler);
        handler.AddEnvironment("OPENAI_SECRET_ARN", openAiSecretArn);
        Secret.FromSecretCompleteArn(this, "OpenAIKey", openAiSecretArn).GrantRead(handler);
        var integration = new HttpLambdaIntegration("OperatorIntegration", handler);
        (HttpMethod Method, string Path)[] routes =
        [
            (HttpMethod.GET, "/v1/library/books"), (HttpMethod.GET, "/v1/library/books/{id}/download"), (HttpMethod.GET, "/v1/health"),
            (HttpMethod.GET, "/v1/me"), (HttpMethod.POST, "/v1/context-analyses"), (HttpMethod.POST, "/v1/word-explanations"),
            (HttpMethod.GET, "/v1/requests/{id}"), (HttpMethod.GET, "/v1/requests/by-key/{key}"),
        ];
        foreach (var (method, path) in ExamWebStack.Routes.Concat(CloudTranslationStack.AssessmentRoutes).Concat(routes))
            Api.AddRoutes(new AddRoutesOptions { Path = path, Methods = [method], Authorizer = Authorizer, AuthorizationScopes = [ScopeName], Integration = integration });
        Alarms = new Topic(this, "OperatorAlarms");
        var modelFailures = Filter("ModelFailures", "model_failed", "1");
        var apiFailures = Filter("ApiFailures", "operator_api_error", "1");
        var modelLatency = Filter("ModelLatency", "model_completed", "$.duration_ms", Unit.MILLISECONDS);
        foreach (var field in new[] { "input_tokens", "output_tokens" }) Filter(field, "model_completed", $"$.{field}");
        IMetric[] metrics = [handler.MetricErrors(), handler.MetricThrottles(), Api.MetricServerError(), modelFailures.Metric(), apiFailures.Metric()];
        for (var index = 0; index < metrics.Length; index++) CloudResources.Alarm(this, $"Alarm{index}", metrics[index], Alarms);
        CloudResources.Alarm(this, "ModelLatencyAlarm", modelLatency.Metric(new MetricOptions { Statistic = "Maximum" }), Alarms, 20000);
        new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = Api.ApiEndpoint });
        new CfnOutput(this, "UserPoolId", new CfnOutputProps { Value = pool.UserPoolId });
        new CfnOutput(this, "ClientId", new CfnOutputProps { Value = client.UserPoolClientId });
        new CfnOutput(this, "OperatorUsername", new CfnOutputProps { Value = username });
        new CfnOutput(this, "OpenAIModelId", new CfnOutputProps { Value = "gpt-5-mini" });
        new CfnOutput(this, "AlarmTopicArn", new CfnOutputProps { Value = Alarms.TopicArn });

        MetricFilter Filter(string name, string eventName, string value, Unit? unit = null) => new(this, name, new MetricFilterProps
        {
            LogGroup = handlerLogs, FilterPattern = FilterPattern.StringValue("$.event", "=", eventName),
            MetricNamespace = "FLL/Operator", MetricName = name, MetricValue = value, Unit = unit,
        });
    }
}
