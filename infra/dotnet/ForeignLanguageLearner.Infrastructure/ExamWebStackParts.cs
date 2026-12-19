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

/// <summary>The website directories published to the site bucket: the student site, the admin SPA and their shared modules.</summary>
internal sealed class ExamSiteContent
{
    private static readonly string[] Excludes = ["*.test.mjs", "README.md", "config.example.json", "config.json"];

    public string Exams { get; }
    public string Admin { get; }
    public string Shared { get; }

    public ExamSiteContent(string webRoot)
    {
        Exams = Require(webRoot, "exams");
        Admin = Require(webRoot, "admin");
        Shared = Require(webRoot, "shared");
    }

    public static ISource Asset(string path) => Source.Asset(path, new Amazon.CDK.AWS.S3.Assets.AssetOptions { Exclude = Excludes });

    private static string Require(string webRoot, string name)
    {
        var path = Path.Combine(webRoot, name);
        return Directory.Exists(path) ? path : throw new ArgumentException($"Missing website directory web/{name}: {path}");
    }
}

/// <summary>
/// Private site bucket served through CloudFront with origin access control, noindex security headers, the admin SPA behaviour with
/// its rewrite function, and the site publication.
/// </summary>
internal sealed class ExamSite
{
    // Admin SPA routes (/admin/exams/<id>) have no file extension and are served by /admin/index.html.
    internal const string AdminRewriteFunctionCode = """
        function handler(event) {
          var request = event.request;
          var name = request.uri.substring(request.uri.lastIndexOf('/') + 1);
          if (name.indexOf('.') === -1) request.uri = '/admin/index.html';
          return request;
        }
        """;

    private readonly Stack scope;

    public Bucket Bucket { get; }
    public CloudFront.Distribution Distribution { get; }
    public string Origin => $"https://{Distribution.DistributionDomainName}";
    public string AdminUrl => $"{Origin}/admin/";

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
        var headers = PrivateHeaders(scope);
        // One origin (one origin access control) shared by the default and the admin behaviour.
        var origin = S3BucketOrigin.WithOriginAccessControl(Bucket);
        var adminRewrite = new CloudFront.Function(scope, "AdminSpaRewrite", new CloudFront.FunctionProps
        {
            Runtime = CloudFront.FunctionRuntime.JS_2_0,
            Comment = "Serve /admin/index.html for extensionless admin SPA routes",
            Code = CloudFront.FunctionCode.FromInline(AdminRewriteFunctionCode),
        });
        Distribution = new CloudFront.Distribution(scope, "SiteDistribution", new CloudFront.DistributionProps
        {
            DefaultRootObject = "index.html",
            DefaultBehavior = new CloudFront.BehaviorOptions
            {
                Origin = origin,
                ViewerProtocolPolicy = CloudFront.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
                ResponseHeadersPolicy = headers,
            },
            AdditionalBehaviors = new Dictionary<string, CloudFront.IBehaviorOptions>
            {
                ["/admin/*"] = new CloudFront.BehaviorOptions
                {
                    Origin = origin,
                    ViewerProtocolPolicy = CloudFront.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
                    ResponseHeadersPolicy = headers,
                    CachePolicy = CloudFront.CachePolicy.CACHING_DISABLED,
                    FunctionAssociations =
                    [
                        new CloudFront.FunctionAssociation { Function = adminRewrite, EventType = CloudFront.FunctionEventType.VIEWER_REQUEST },
                    ],
                },
            },
        });
    }

    /// <summary>
    /// Uploads the student site, the admin SPA and the shared modules, each site with a generated <c>config.json</c> pointing at hosted
    /// login and the API, and invalidates the distribution.
    /// </summary>
    public void Publish(ExamSiteContent content, ExamStudentSignIn signIn, HttpApi api)
    {
        var cognitoDomain = $"https://{signIn.Domain.DomainName}.auth.{ExamWebStack.DeploymentRegion}.amazoncognito.com";
        // Source.JsonData marshals a plain object through jsii, so the site configuration stays a string map here.
        Dictionary<string, string> Config(string redirectUri) => new()
        {
            ["cognitoDomain"] = cognitoDomain, ["clientId"] = signIn.Client.UserPoolClientId, ["redirectUri"] = redirectUri, ["apiBase"] = api.ApiEndpoint,
        };
        _ = new BucketDeployment(scope, "PublishWebsite", new BucketDeploymentProps
        {
            DestinationBucket = Bucket, Distribution = Distribution, DistributionPaths = ["/*"], Prune = false,
            Sources = [ExamSiteContent.Asset(content.Exams), Source.JsonData("config.json", Config($"{Origin}/"))],
        });
        _ = new BucketDeployment(scope, "PublishAdmin", new BucketDeploymentProps
        {
            DestinationBucket = Bucket, DestinationKeyPrefix = "admin/", Distribution = Distribution, DistributionPaths = ["/admin/*"],
            Prune = false, Sources = [ExamSiteContent.Asset(content.Admin), Source.JsonData("config.json", Config(AdminUrl))],
        });
        _ = new BucketDeployment(scope, "PublishShared", new BucketDeploymentProps
        {
            DestinationBucket = Bucket, DestinationKeyPrefix = "shared/", Distribution = Distribution, DistributionPaths = ["/shared/*"],
            Prune = false, Sources = [ExamSiteContent.Asset(content.Shared)],
        });
    }

    // Exam materials are copyrighted (decision 10): keep the managed security headers and forbid indexing.
    private static CloudFront.ResponseHeadersPolicy PrivateHeaders(Stack scope) =>
        new(scope, "PrivateSiteHeaders", new CloudFront.ResponseHeadersPolicyProps
        {
            Comment = "Security headers plus noindex for the private exam site",
            SecurityHeadersBehavior = new CloudFront.ResponseSecurityHeadersBehavior
            {
                ContentTypeOptions = new CloudFront.ResponseHeadersContentTypeOptions { Override = true },
                FrameOptions = new CloudFront.ResponseHeadersFrameOptions { FrameOption = CloudFront.HeadersFrameOption.SAMEORIGIN, Override = true },
                ReferrerPolicy = new CloudFront.ResponseHeadersReferrerPolicy
                {
                    ReferrerPolicy = CloudFront.HeadersReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN, Override = true,
                },
                StrictTransportSecurity = new CloudFront.ResponseHeadersStrictTransportSecurity
                {
                    AccessControlMaxAge = Duration.Days(365), IncludeSubdomains = false, Override = true,
                },
                XssProtection = new CloudFront.ResponseHeadersXSSProtection { Protection = true, ModeBlock = true, Override = true },
            },
            CustomHeadersBehavior = new CloudFront.ResponseCustomHeadersBehavior
            {
                CustomHeaders = [new CloudFront.ResponseCustomHeader { Header = "X-Robots-Tag", Value = "noindex, nofollow", Override = true }],
            },
        });
}

/// <summary>
/// User pool with e-mail sign-in, hosted login domain, the browser OAuth client for the student site and the admin SPA, and the
/// administrator group. While the site is admin-only, accounts are created manually (decision 6); no self sign-up.
/// </summary>
internal sealed class ExamStudentSignIn
{
    public UserPool Pool { get; }
    public UserPoolDomain Domain { get; }
    public UserPoolClient Client { get; }
    public CfnUserPoolGroup AdminGroup { get; }

    public ExamStudentSignIn(Stack scope, ExamSite site, string domainPrefix)
    {
        Pool = new UserPool(scope, "Students", new UserPoolProps
        {
            SelfSignUpEnabled = false,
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
                CallbackUrls = [$"{site.Origin}/", site.AdminUrl],
                LogoutUrls = [$"{site.Origin}/", site.AdminUrl],
            },
            AccessTokenValidity = Duration.Hours(1),
            IdTokenValidity = Duration.Hours(1),
        });
        AdminGroup = new CfnUserPoolGroup(scope, "ExamAdmins", new CfnUserPoolGroupProps
        {
            UserPoolId = Pool.UserPoolId, GroupName = ExamWebStack.AdminGroupName,
            Description = "Exam administrators; members are added manually",
        });
    }
}

internal static class ExamHandler
{
    /// <summary>The exam Lambda with its log group, JWT and admin-group settings, exam storage access and admin publication writes.</summary>
    public static Function Create(Stack scope, Code code, ExamStudentSignIn signIn, string siteOrigin, ExamStorage storage)
    {
        var handler = new Function(scope, "ExamHandler", new FunctionProps
        {
            Runtime = Runtime.PROVIDED_AL2023, Handler = "bootstrap", Code = code,
            // Admin packages are parsed and validated in memory; the timeout stays below the 30 s HTTP API limit.
            MemorySize = 1024, Timeout = Duration.Seconds(28), ReservedConcurrentExecutions = 5,
            LogGroup = new LogGroup(scope, "ExamHandlerLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK }),
            Environment = new Dictionary<string, string>
            {
                ["EXAMS_JWT_ISSUER"] = signIn.Pool.UserPoolProviderUrl, ["EXAMS_JWT_CLIENT_ID"] = signIn.Client.UserPoolClientId,
                ["EXAMS_WEB_ORIGIN"] = siteOrigin, ["EXAMS_ADMIN_GROUP"] = signIn.AdminGroup.GroupName!,
            },
        });
        storage.Bind(handler);
        storage.GrantAdminWrites(handler);
        return handler;
    }
}

/// <summary>HTTP API with CORS for the site origin, JWT authorizer, student and admin routes, stage throttling and access logs.</summary>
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
                AllowMethods =
                [
                    CorsHttpMethod.GET, CorsHttpMethod.POST, CorsHttpMethod.PUT, CorsHttpMethod.PATCH, CorsHttpMethod.DELETE,
                ],
                MaxAge = Duration.Minutes(5),
            },
        });
        var authorizer = new HttpJwtAuthorizer("StudentJwt", signIn.Pool.UserPoolProviderUrl,
            new HttpJwtAuthorizerProps { JwtAudience = [signIn.Client.UserPoolClientId] });
        var integration = new HttpLambdaIntegration("StudentIntegration", handler);
        foreach (var (method, route) in ExamWebStack.Routes.Concat(ExamWebStack.AdminRoutes))
            Api.AddRoutes(new AddRoutesOptions { Path = route, Methods = [method], Authorizer = authorizer, Integration = integration });
        var stage = HttpApiStage.Throttle(Api, burst: 10, rate: 5);
        HttpApiStage.LogAccess(stage, new LogGroup(scope, "ApiAccessLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK }));
    }
}
