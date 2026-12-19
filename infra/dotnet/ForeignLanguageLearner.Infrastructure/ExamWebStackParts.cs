using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Authorizers;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.CloudFront.Origins;
using Amazon.CDK.AWS.Cognito;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.S3;
using Amazon.CDK.AWS.S3.Deployment;
using CloudFront = Amazon.CDK.AWS.CloudFront;

namespace ForeignLanguageLearner.Infrastructure;

// Plain builders creating resources in the stack scope with their original construct IDs, so logical IDs stay unchanged and the
// retained buckets and user pool are not replaced.

/// <summary>Private site bucket served through CloudFront with origin access control, and the site publication.</summary>
internal sealed class ExamSite
{
    private readonly Stack scope;

    public Bucket Bucket { get; }
    public CloudFront.Distribution Distribution { get; }
    public string Origin => $"https://{Distribution.DistributionDomainName}";

    public ExamSite(Stack scope)
    {
        this.scope = scope;
        Bucket = new Bucket(scope, "SiteAssets", new BucketProps
        {
            BlockPublicAccess = BlockPublicAccess.BLOCK_ALL,
            EnforceSSL = true,
            Encryption = BucketEncryption.S3_MANAGED,
            RemovalPolicy = RemovalPolicy.RETAIN,
        });
        Distribution = new CloudFront.Distribution(scope, "SiteDistribution", new CloudFront.DistributionProps
        {
            DefaultRootObject = "index.html",
            DefaultBehavior = new CloudFront.BehaviorOptions
            {
                Origin = S3BucketOrigin.WithOriginAccessControl(Bucket),
                ViewerProtocolPolicy = CloudFront.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
                ResponseHeadersPolicy = CloudFront.ResponseHeadersPolicy.SECURITY_HEADERS,
            },
        });
    }

    /// <summary>Uploads the static site with a generated <c>config.json</c> pointing at hosted login and the API, and invalidates the
    /// distribution.</summary>
    public void Publish(string sitePath, ExamStudentSignIn signIn, HttpApi api) =>
        _ = new BucketDeployment(scope, "PublishWebsite", new BucketDeploymentProps
        {
            DestinationBucket = Bucket, Distribution = Distribution, DistributionPaths = ["/*"], Prune = false,
            Sources =
            [
                Source.Asset(sitePath, new Amazon.CDK.AWS.S3.Assets.AssetOptions
                {
                    Exclude = ["*.test.mjs", "README.md", "config.example.json", "config.json"],
                }),
                // Source.JsonData marshals a plain object through jsii, so the site configuration stays a string map here.
                Source.JsonData("config.json", new Dictionary<string, string>
                {
                    ["cognitoDomain"] = $"https://{signIn.Domain.DomainName}.auth.{ExamWebStack.DeploymentRegion}.amazoncognito.com",
                    ["clientId"] = signIn.Client.UserPoolClientId, ["redirectUri"] = $"{Origin}/", ["apiBase"] = api.ApiEndpoint,
                }),
            ],
        });
}

/// <summary>Self-service student user pool with e-mail verification, hosted login domain and the browser OAuth client.</summary>
internal sealed class ExamStudentSignIn
{
    public UserPool Pool { get; }
    public UserPoolDomain Domain { get; }
    public UserPoolClient Client { get; }

    public ExamStudentSignIn(Stack scope, string siteOrigin, string domainPrefix)
    {
        Pool = new UserPool(scope, "Students", new UserPoolProps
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
        Domain = Pool.AddDomain("HostedLogin", new UserPoolDomainOptions
        {
            CognitoDomain = new CognitoDomainOptions { DomainPrefix = domainPrefix },
        });
        Client = Pool.AddClient("BrowserClient", new UserPoolClientOptions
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
    }
}

internal static class ExamHandler
{
    /// <summary>The exam Lambda with its log group, JWT settings and exam storage access.</summary>
    public static Function Create(Stack scope, Code code, ExamStudentSignIn signIn, string siteOrigin, ExamStorage storage)
    {
        var handler = new Function(scope, "ExamHandler", new FunctionProps
        {
            Runtime = Runtime.PROVIDED_AL2023, Handler = "bootstrap", Code = code,
            MemorySize = 512, Timeout = Duration.Seconds(28), ReservedConcurrentExecutions = 5,
            LogGroup = new LogGroup(scope, "ExamHandlerLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK }),
            Environment = new Dictionary<string, string>
            {
                ["EXAMS_JWT_ISSUER"] = signIn.Pool.UserPoolProviderUrl, ["EXAMS_JWT_CLIENT_ID"] = signIn.Client.UserPoolClientId,
                ["EXAMS_WEB_ORIGIN"] = siteOrigin,
            },
        });
        storage.Bind(handler);
        return handler;
    }
}

/// <summary>Student HTTP API with CORS for the site origin, JWT authorizer, exam routes, stage throttling and access logs.</summary>
internal sealed class ExamHttpApi
{
    public HttpApi Api { get; }

    public ExamHttpApi(Stack scope, ExamStudentSignIn signIn, string siteOrigin, Function handler)
    {
        Api = new HttpApi(scope, "StudentApi", new HttpApiProps
        {
            CorsPreflight = new CorsPreflightOptions
            {
                AllowOrigins = [siteOrigin], AllowHeaders = ["authorization", "content-type"],
                AllowMethods = [CorsHttpMethod.GET, CorsHttpMethod.POST, CorsHttpMethod.PUT], MaxAge = Duration.Minutes(5),
            },
        });
        var authorizer = new HttpJwtAuthorizer("StudentJwt", signIn.Pool.UserPoolProviderUrl,
            new HttpJwtAuthorizerProps { JwtAudience = [signIn.Client.UserPoolClientId] });
        var integration = new HttpLambdaIntegration("StudentIntegration", handler);
        foreach (var (method, route) in ExamWebStack.Routes)
            Api.AddRoutes(new AddRoutesOptions { Path = route, Methods = [method], Authorizer = authorizer, Integration = integration });
        var stage = HttpApiStage.Throttle(Api, burst: 10, rate: 5);
        HttpApiStage.LogAccess(stage, new LogGroup(scope, "ApiAccessLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK }));
    }
}
