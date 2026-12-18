using System.Text.Json;
using System.Text.RegularExpressions;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Authorizers;
using Amazon.CDK.AwsApigatewayv2Integrations;
using CloudFront = Amazon.CDK.AWS.CloudFront;
using Amazon.CDK.AWS.CloudFront.Origins;
using Amazon.CDK.AWS.Cognito;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.S3;
using Amazon.CDK.AWS.S3.Deployment;
using Constructs;
using CorsRule = Amazon.CDK.AWS.S3.CorsRule;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;


namespace ForeignLanguageLearner.Infrastructure;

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

    public ExamWebStack(Construct scope, string id, StackProps props, Code code, string domainPrefix, string sitePath)
        : base(scope, id, props)
    {
        if (props.Env?.Region != DeploymentRegion) throw new ArgumentException($"Exam web requires {DeploymentRegion}");
        if (!DomainPrefixPattern().IsMatch(domainPrefix)) throw new ArgumentException("Invalid Cognito hosted-login prefix");

        var siteBucket = new Bucket(this, "SiteAssets", new BucketProps
        {
            BlockPublicAccess = BlockPublicAccess.BLOCK_ALL,
            EnforceSSL = true,
            Encryption = BucketEncryption.S3_MANAGED,
            RemovalPolicy = RemovalPolicy.RETAIN,
        });
        var distribution = new CloudFront.Distribution(this, "SiteDistribution", new CloudFront.DistributionProps
        {
            DefaultRootObject = "index.html",
            DefaultBehavior = new CloudFront.BehaviorOptions
            {
                Origin = S3BucketOrigin.WithOriginAccessControl(siteBucket),
                ViewerProtocolPolicy = CloudFront.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
                ResponseHeadersPolicy = CloudFront.ResponseHeadersPolicy.SECURITY_HEADERS,
            },
        });
        var siteOrigin = $"https://{distribution.DistributionDomainName}";
        var pool = new UserPool(this, "Students", new UserPoolProps
        {
            SelfSignUpEnabled = true,
            SignInAliases = new SignInAliases { Email = true },
            AutoVerify = new AutoVerifiedAttrs { Email = true },
            AccountRecovery = AccountRecovery.EMAIL_ONLY,
            DeletionProtection = true,
            RemovalPolicy = RemovalPolicy.RETAIN,
            PasswordPolicy = new PasswordPolicy
            {
                MinLength = 12, RequireDigits = true, RequireLowercase = true, RequireUppercase = true, RequireSymbols = true,
            },
        });
        var domain = pool.AddDomain("HostedLogin", new UserPoolDomainOptions
        {
            CognitoDomain = new CognitoDomainOptions { DomainPrefix = domainPrefix },
        });
        var client = pool.AddClient("BrowserClient", new UserPoolClientOptions
        {
            GenerateSecret = false,
            PreventUserExistenceErrors = true,
            OAuth = new OAuthSettings
            {
                Flows = new OAuthFlows { AuthorizationCodeGrant = true },
                Scopes = [OAuthScope.OPENID, OAuthScope.EMAIL],
                CallbackUrls = [$"{siteOrigin}/"],
                LogoutUrls = [$"{siteOrigin}/"],
            },
            AccessTokenValidity = Duration.Hours(1),
            IdTokenValidity = Duration.Hours(1),
        });
        var storage = new ExamStorage(this, "StudentExamStorage");
        storage.Bucket.AddCorsRule(new CorsRule
        {
            AllowedOrigins = [siteOrigin], AllowedMethods = [HttpMethods.GET], AllowedHeaders = ["Range"],
            ExposedHeaders = ["Accept-Ranges", "Content-Range", "Content-Length", "ETag"], MaxAge = 300,
        });
        var handlerLogs = new LogGroup(this, "ExamHandlerLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK });
        var handler = new Function(this, "ExamHandler", new FunctionProps
        {
            Runtime = Runtime.PROVIDED_AL2023, Handler = "bootstrap", Code = code,
            MemorySize = 512, Timeout = Duration.Seconds(28), ReservedConcurrentExecutions = 5, LogGroup = handlerLogs,
            Environment = new Dictionary<string, string>
            {
                ["EXAMS_JWT_ISSUER"] = pool.UserPoolProviderUrl, ["EXAMS_JWT_CLIENT_ID"] = client.UserPoolClientId,
                ["EXAMS_WEB_ORIGIN"] = siteOrigin,
            },
        });
        storage.Bind(handler);
        var api = new HttpApi(this, "StudentApi", new HttpApiProps
        {
            CorsPreflight = new CorsPreflightOptions
            {
                AllowOrigins = [siteOrigin], AllowHeaders = ["authorization", "content-type"],
                AllowMethods = [CorsHttpMethod.GET, CorsHttpMethod.POST, CorsHttpMethod.PUT], MaxAge = Duration.Minutes(5),
            },
        });
        var authorizer = new HttpJwtAuthorizer("StudentJwt", pool.UserPoolProviderUrl,
            new HttpJwtAuthorizerProps { JwtAudience = [client.UserPoolClientId] });
        var integration = new HttpLambdaIntegration("StudentIntegration", handler);
        foreach (var (method, route) in Routes)
            api.AddRoutes(new AddRoutesOptions { Path = route, Methods = [method], Authorizer = authorizer, Integration = integration });
        var stage = (CfnStage)api.DefaultStage!.Node.DefaultChild!;
        stage.DefaultRouteSettings = new CfnStage.RouteSettingsProperty { ThrottlingBurstLimit = 10, ThrottlingRateLimit = 5 };
        var apiLogs = new LogGroup(this, "ApiAccessLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK });
        stage.AccessLogSettings = new CfnStage.AccessLogSettingsProperty
        {
            DestinationArn = apiLogs.LogGroupArn,
            Format = JsonSerializer.Serialize(new
            {
                requestId = "$context.requestId", status = "$context.status", routeKey = "$context.routeKey", latency = "$context.responseLatency",
            }),
        };

        _ = new BucketDeployment(this, "PublishWebsite", new BucketDeploymentProps
        {
            DestinationBucket = siteBucket, Distribution = distribution, DistributionPaths = ["/*"], Prune = false,
            Sources =
            [
                Source.Asset(sitePath, new Amazon.CDK.AWS.S3.Assets.AssetOptions
                {
                    Exclude = ["*.test.mjs", "README.md", "config.example.json", "config.json"],
                }),
                Source.JsonData("config.json", new Dictionary<string, string>
                {
                    ["cognitoDomain"] = $"https://{domain.DomainName}.auth.{DeploymentRegion}.amazoncognito.com",
                    ["clientId"] = client.UserPoolClientId, ["redirectUri"] = $"{siteOrigin}/", ["apiBase"] = api.ApiEndpoint,
                }),
            ],
        });
        _ = new CfnOutput(this, "SiteUrl", new CfnOutputProps { Value = $"{siteOrigin}/" });
        _ = new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = api.ApiEndpoint });
        _ = new CfnOutput(this, "UserPoolId", new CfnOutputProps { Value = pool.UserPoolId });
    }

    [GeneratedRegex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")]
    private static partial Regex DomainPrefixPattern();
}
