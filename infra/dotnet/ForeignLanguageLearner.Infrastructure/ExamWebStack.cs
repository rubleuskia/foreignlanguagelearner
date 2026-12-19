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

    // Admin SPA routes (/admin/exams/<id>) have no file extension and are served by /admin/index.html.
    internal const string AdminRewriteFunctionCode = """
        function handler(event) {
          var request = event.request;
          var name = request.uri.substring(request.uri.lastIndexOf('/') + 1);
          if (name.indexOf('.') === -1) request.uri = '/admin/index.html';
          return request;
        }
        """;

    private static readonly string[] SiteAssetExcludes = ["*.test.mjs", "README.md", "config.example.json", "config.json"];

    public ExamWebStack(Construct scope, string id, StackProps props, Code code, string domainPrefix, string webRoot)
        : base(scope, id, props)
    {
        if (props.Env?.Region != DeploymentRegion) throw new ArgumentException($"Exam web requires {DeploymentRegion}");
        if (!DomainPrefixPattern().IsMatch(domainPrefix)) throw new ArgumentException("Invalid Cognito hosted-login prefix");
        var siteDirectories = new[] { "exams", "admin", "shared" }.ToDictionary(name => name, name => Path.Combine(webRoot, name));
        foreach (var (name, path) in siteDirectories)
            if (!Directory.Exists(path)) throw new ArgumentException($"Missing website directory web/{name}: {path}");

        var siteBucket = new Bucket(this, "SiteAssets", new BucketProps
        {
            BlockPublicAccess = BlockPublicAccess.BLOCK_ALL,
            EnforceSSL = true,
            Encryption = BucketEncryption.S3_MANAGED,
            RemovalPolicy = RemovalPolicy.RETAIN,
        });
        // Exam materials are copyrighted (decision 10): keep the managed security headers and forbid indexing.
        var headers = new CloudFront.ResponseHeadersPolicy(this, "PrivateSiteHeaders", new CloudFront.ResponseHeadersPolicyProps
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
        var siteOriginAccess = S3BucketOrigin.WithOriginAccessControl(siteBucket);
        var adminRewrite = new CloudFront.Function(this, "AdminSpaRewrite", new CloudFront.FunctionProps
        {
            Runtime = CloudFront.FunctionRuntime.JS_2_0,
            Comment = "Serve /admin/index.html for extensionless admin SPA routes",
            Code = CloudFront.FunctionCode.FromInline(AdminRewriteFunctionCode),
        });
        var distribution = new CloudFront.Distribution(this, "SiteDistribution", new CloudFront.DistributionProps
        {
            DefaultRootObject = "index.html",
            DefaultBehavior = new CloudFront.BehaviorOptions
            {
                Origin = siteOriginAccess,
                ViewerProtocolPolicy = CloudFront.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
                ResponseHeadersPolicy = headers,
            },
            AdditionalBehaviors = new Dictionary<string, CloudFront.IBehaviorOptions>
            {
                ["/admin/*"] = new CloudFront.BehaviorOptions
                {
                    Origin = siteOriginAccess,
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
        var siteOrigin = $"https://{distribution.DistributionDomainName}";
        var adminUrl = $"{siteOrigin}/admin/";
        // While the site is admin-only, accounts are created manually (decision 6); no self sign-up.
        var pool = new UserPool(this, "Students", new UserPoolProps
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
                CallbackUrls = [$"{siteOrigin}/", adminUrl],
                LogoutUrls = [$"{siteOrigin}/", adminUrl],
            },
            AccessTokenValidity = Duration.Hours(1),
            IdTokenValidity = Duration.Hours(1),
        });
        var adminGroup = new CfnUserPoolGroup(this, "ExamAdmins", new CfnUserPoolGroupProps
        {
            UserPoolId = pool.UserPoolId, GroupName = AdminGroupName,
            Description = "Exam administrators; members are added manually",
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
            // Admin packages are parsed and validated in memory; the timeout stays below the 30 s HTTP API limit.
            MemorySize = 1024,
            Timeout = Duration.Seconds(28), ReservedConcurrentExecutions = 5, LogGroup = handlerLogs,
            Environment = new Dictionary<string, string>
            {
                ["EXAMS_JWT_ISSUER"] = pool.UserPoolProviderUrl, ["EXAMS_JWT_CLIENT_ID"] = client.UserPoolClientId,
                ["EXAMS_WEB_ORIGIN"] = siteOrigin, ["EXAMS_ADMIN_GROUP"] = adminGroup.GroupName!,
            },
        });
        storage.Bind(handler);
        storage.GrantAdminWrites(handler);
        var api = new HttpApi(this, "StudentApi", new HttpApiProps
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
        var authorizer = new HttpJwtAuthorizer("StudentJwt", pool.UserPoolProviderUrl,
            new HttpJwtAuthorizerProps { JwtAudience = [client.UserPoolClientId] });
        var integration = new HttpLambdaIntegration("StudentIntegration", handler);
        foreach (var (method, route) in Routes.Concat(AdminRoutes))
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

        var cognitoDomain = $"https://{domain.DomainName}.auth.{DeploymentRegion}.amazoncognito.com";
        Dictionary<string, string> Config(string redirectUri) => new()
        {
            ["cognitoDomain"] = cognitoDomain, ["clientId"] = client.UserPoolClientId, ["redirectUri"] = redirectUri, ["apiBase"] = api.ApiEndpoint,
        };
        _ = new BucketDeployment(this, "PublishWebsite", new BucketDeploymentProps
        {
            DestinationBucket = siteBucket, Distribution = distribution, DistributionPaths = ["/*"], Prune = false,
            Sources = [SiteAsset(siteDirectories["exams"]), Source.JsonData("config.json", Config($"{siteOrigin}/"))],
        });
        _ = new BucketDeployment(this, "PublishAdmin", new BucketDeploymentProps
        {
            DestinationBucket = siteBucket, DestinationKeyPrefix = "admin/", Distribution = distribution, DistributionPaths = ["/admin/*"],
            Prune = false, Sources = [SiteAsset(siteDirectories["admin"]), Source.JsonData("config.json", Config(adminUrl))],
        });
        _ = new BucketDeployment(this, "PublishShared", new BucketDeploymentProps
        {
            DestinationBucket = siteBucket, DestinationKeyPrefix = "shared/", Distribution = distribution, DistributionPaths = ["/shared/*"],
            Prune = false, Sources = [SiteAsset(siteDirectories["shared"])],
        });
        _ = new CfnOutput(this, "SiteUrl", new CfnOutputProps { Value = $"{siteOrigin}/" });
        _ = new CfnOutput(this, "AdminUrl", new CfnOutputProps { Value = adminUrl });
        _ = new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = api.ApiEndpoint });
        _ = new CfnOutput(this, "UserPoolId", new CfnOutputProps { Value = pool.UserPoolId });
    }

    private static ISource SiteAsset(string path) =>
        Source.Asset(path, new Amazon.CDK.AWS.S3.Assets.AssetOptions { Exclude = SiteAssetExcludes });

    [GeneratedRegex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")]
    private static partial Regex DomainPrefixPattern();
}
