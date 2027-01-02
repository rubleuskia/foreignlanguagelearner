using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon.CDK;
using Amazon.CDK.Assertions;
using Amazon.CDK.AWS.Lambda;
using Xunit;

namespace ForeignLanguageLearner.Infrastructure.Tests;

public sealed class CloudStackTests
{
    private const string Account = "123456789012";
    private const string Region = "eu-north-1";
    private const string OpenAi = "arn:aws:secretsmanager:eu-north-1:123456789012:secret:openai-AbCdEf";
    private const string GoogleSecret = "arn:aws:secretsmanager:eu-north-1:123456789012:secret:google-operator-AbCdEf";
    private static readonly string[] Zones = ["eu-north-1a", "eu-north-1b"];
    private static readonly StackProps Env = new() { Env = new Amazon.CDK.Environment { Account = Account, Region = Region } };
    private static readonly string Digest = $"sha256:{new string('a', 64)}";

    [Fact]
    public void OperatorSeparatesItsModelCredentialsFromQueueWorkers()
    {
        using var fixture = new Fixture();
        var app = fixture.App;
        var account = new OperatorStack(app, "Operator", Env, fixture.Code, new OperatorOptions
        {
            GoogleClientId = "123-abc.apps.googleusercontent.com", GoogleClientSecretArn = GoogleSecret,
            LoginDomainPrefix = "fll-operator-123456789012", DailyModelLimit = 50, OpenAiSecretArn = OpenAi, AlignmentEnabled = true,
        });
        var alignment = new AlignmentStack(app, "OperatorAlignment", Env, fixture.Code, operatorStack: account, availabilityZones: Zones, bookCode: fixture.Code);
        var foundation = Template.FromStack(account);
        var audio = Template.FromStack(alignment);
        foundation.ResourceCountIs("AWS::Cognito::UserPoolIdentityProvider", 1);
        foundation.HasResourceProperties("AWS::Cognito::UserPoolIdentityProvider", new Dictionary<string, object> { ["ProviderType"] = "Google" });
        foundation.HasResourceProperties("AWS::Cognito::UserPoolGroup", new Dictionary<string, object> { ["GroupName"] = "operator" });
        foundation.HasResourceProperties("AWS::Cognito::UserPoolDomain", new Dictionary<string, object> { ["Domain"] = "fll-operator-123456789012" });
        foundation.ResourceCountIs("AWS::DynamoDB::Table", 4);
        foundation.ResourceCountIs("AWS::SQS::Queue", 0);
        foundation.ResourceCountIs("AWS::ApiGatewayV2::Route", 31);
        foundation.HasResourceProperties("AWS::ApiGatewayV2::Route", new Dictionary<string, object> { ["RouteKey"] = "POST /v1/listening-choices" });
        foundation.HasResourceProperties("AWS::ApiGatewayV2::Route", new Dictionary<string, object> { ["RouteKey"] = "POST /v1/sentence-questions" });
        var providerAlarms = OfType(Resources(foundation), "AWS::CloudWatch::Alarm").Where(alarm => alarm["Namespace"]?.ToString() == "FLL/Inference").ToArray();
        Assert.Equal(10, providerAlarms.Length);
        Assert.All(providerAlarms, alarm => Assert.Contains(alarm["Dimensions"]!.AsArray(),
            dimension => dimension!["Name"]!.ToString() == "Service" && dimension["Value"]!.ToString() == "operator"));
        Assert.Contains(providerAlarms, alarm => alarm["MetricName"]!.ToString() == "FallbackServed");
        var stage = Assert.Single(OfType(Resources(foundation), "AWS::ApiGatewayV2::Stage"))["DefaultRouteSettings"]!;
        Assert.Equal((20, 40), (stage["ThrottlingRateLimit"]!.GetValue<int>(), stage["ThrottlingBurstLimit"]!.GetValue<int>()));
        var operatorHandler = Assert.Single(OfType(Resources(foundation), "AWS::Lambda::Function"), function => function["Handler"]?.ToString() == "Operator");
        Assert.Equal((20, 1024), (operatorHandler["ReservedConcurrentExecutions"]!.GetValue<int>(), operatorHandler["MemorySize"]!.GetValue<int>()));
        // The alarms fire at 80% of each limit, while requests are still served.
        foreach (var (metric, statistic, threshold) in new[] { ("Count", "Sum", 960), ("ConcurrentExecutions", "Maximum", 16) })
            foundation.HasResourceProperties("AWS::CloudWatch::Alarm", new Dictionary<string, object>
            {
                ["MetricName"] = metric, ["Statistic"] = statistic, ["Threshold"] = threshold, ["Period"] = 60,
                ["ComparisonOperator"] = "GreaterThanOrEqualToThreshold", ["AlarmActions"] = Match.AnyValue(),
            });
        var operatorEnvironment = OfType(Resources(foundation), "AWS::Lambda::Function")
            .Select(function => function["Environment"]?["Variables"]).Single(variables => variables?["DAILY_MODEL_LIMIT"] is not null)!;
        Assert.Equal(("100", "3000", "gpt-6-luna", "30"), (operatorEnvironment["TRIAL_REQUESTS"]!.ToString(),
            operatorEnvironment["TRIAL_DAILY_LIMIT"]!.ToString(), operatorEnvironment["TRIAL_MODEL"]!.ToString(), operatorEnvironment["QUESTION_DAILY_LIMIT"]!.ToString()));
        Assert.Equal(("5000", "25000"), (operatorEnvironment["PREMIUM_REQUESTS"]!.ToString(), operatorEnvironment["PREMIUM_DAILY_LIMIT"]!.ToString()));
        Assert.All(OfType(Resources(foundation), "AWS::Lambda::Function").Concat(OfType(Resources(audio), "AWS::Lambda::Function"))
            .Where(function => function["Handler"]?.ToString() is "Operator" or "BookApi").Select(function => function["Environment"]!["Variables"]!),
            variables =>
            {
                Assert.Equal(("3", "15", "10"), (variables["FREE_CATALOG_BOOKS"]!.ToString(),
                    variables["PREMIUM_CATALOG_BOOKS"]!.ToString(), variables["SHORT_WORK_MINUTES"]!.ToString()));
                Assert.Equal(("10", "20", "10", "5"), (variables["PREMIUM_STORAGE_GIGABYTES"]!.ToString(), variables["PREMIUM_ALIGNMENT_HOURS"]!.ToString(),
                    variables["ALIGNMENT_DAILY_LIMIT"]!.ToString(), variables["DOWNLOAD_DAILY_GIGABYTES"]!.ToString()));
                Assert.Equal(("150", "600"), (variables["TRIAL_DAILY_ATTEMPTS"]!.ToString(), variables["PREMIUM_DAILY_ATTEMPTS"]!.ToString()));
                Assert.Null(variables["FREE_LIBRARY_BOOKS"]);
            });
        // The owner hears of the daily limits of all users together at 80%, before they refuse everyone.
        foreach (var (metric, threshold) in new[] { ("TrialUnits", 2400), ("PremiumUnits", 20000) })
            foundation.HasResourceProperties("AWS::CloudWatch::Alarm", new Dictionary<string, object>
            {
                ["MetricName"] = metric, ["Namespace"] = "FLL/Operator", ["Statistic"] = "Sum", ["Threshold"] = threshold, ["Period"] = 86400,
                ["ComparisonOperator"] = "GreaterThanOrEqualToThreshold", ["AlarmActions"] = Match.AnyValue(),
            });
        Assert.Contains(OfType(Resources(audio), "AWS::ApiGatewayV2::Route"), route => route["RouteKey"]?.ToString() == "DELETE /v1/book-alignments/{id}");
        Assert.Contains(OfType(Resources(audio), "AWS::ApiGatewayV2::Route"), route => route["RouteKey"]?.ToString() == "GET /v1/book-alignments/usage");
        Assert.Contains(OfType(Resources(foundation), "AWS::ApiGatewayV2::Route"), route => route["RouteKey"]?.ToString() == "POST /v1/page-translations");
        audio.ResourceCountIs("AWS::ApiGatewayV2::Route", 18);
        audio.ResourceCountIs("AWS::SQS::Queue", 2);
        audio.ResourceCountIs("AWS::ECS::Service", 1);
        audio.ResourceCountIs("AWS::EC2::NatGateway", 0);
        var baseResources = Resources(foundation);
        var audioResources = Resources(audio);
        var pool = Assert.Single(OfType(baseResources, "AWS::Cognito::UserPool"));
        Assert.True(pool["AdminCreateUserConfig"]!["AllowAdminCreateUserOnly"]!.GetValue<bool>());
        var client = Assert.Single(OfType(baseResources, "AWS::Cognito::UserPoolClient"));
        Assert.False(client["GenerateSecret"]!.GetValue<bool>());
        Assert.Equal(["code"], client["AllowedOAuthFlows"]!.Deserialize<string[]>()!);
        Assert.Equal(["Google"], client["SupportedIdentityProviders"]!.Deserialize<string[]>()!);
        Assert.Equal(["fll://operator/callback", "http://localhost:53180/callback"], client["CallbackURLs"]!.Deserialize<string[]>()!);
        Assert.Equal(["fll://operator/callback"], client["LogoutURLs"]!.Deserialize<string[]>()!);
        Assert.Equal(["ALLOW_REFRESH_TOKEN_AUTH", "ALLOW_ADMIN_USER_PASSWORD_AUTH"], client["ExplicitAuthFlows"]!.Deserialize<string[]>()!);
        Assert.True(client["EnableTokenRevocation"]!.GetValue<bool>());
        Assert.Equal((15, 15, 365 * 24 * 60), (client["AccessTokenValidity"]!.GetValue<int>(), client["IdTokenValidity"]!.GetValue<int>(),
            client["RefreshTokenValidity"]!.GetValue<int>()));
        Assert.Equal(("minutes", "minutes", "minutes"), (client["TokenValidityUnits"]!["AccessToken"]!.ToString(),
            client["TokenValidityUnits"]!["IdToken"]!.ToString(), client["TokenValidityUnits"]!["RefreshToken"]!.ToString()));
        var api = Assert.Single(OfType(baseResources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == "Operator");
        // The daily model check: reads only the provider secret, warns before a shutdown and when it stops passing.
        var check = Assert.Single(OfType(baseResources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == "ModelCheck");
        Assert.Equal((OpenAi, "gpt-6-luna"), (check["Environment"]!["Variables"]!["OPENAI_SECRET_ARN"]!.ToString(), check["Environment"]!["Variables"]!["TRIAL_MODEL"]!.ToString()));
        Assert.All(PolicyFor(baseResources, check)["PolicyDocument"]!["Statement"]!.AsArray(), statement => Assert.Equal(OpenAi, statement!["Resource"]!.ToString()));
        Assert.Equal("cron(0 6 * * ? *)", Assert.Single(OfType(baseResources, "AWS::Events::Rule"))["ScheduleExpression"]!.ToString());
        Assert.Equal([90, 30], providerAlarms.Where(alarm => alarm["MetricName"]!.ToString() == "ModelDaysLeft")
            .Select(alarm => alarm["Threshold"]!.GetValue<int>()).OrderDescending());
        var silent = Assert.Single(providerAlarms, alarm => alarm["MetricName"]!.ToString() == "ModelCheckPassed");
        Assert.Equal(("breaching", 2), (silent["TreatMissingData"]!.ToString(), silent["DatapointsToAlarm"]!.GetValue<int>()));
        Assert.All(providerAlarms, alarm => Assert.NotEmpty(alarm["AlarmActions"]!.AsArray()));
        Assert.Equal("Operator", api["Handler"]!.ToString());
        Assert.Equal("provided.al2023", api["Runtime"]!.ToString());
        foreach (var name in new[] { "BookApi", "BookDispatch", "BookScale" })
            Assert.Equal("provided.al2023", Assert.Single(OfType(audioResources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == name)["Runtime"]!.ToString());
        Assert.Equal(OpenAi, api["Environment"]!["Variables"]!["OPENAI_SECRET_ARN"]!.ToString());
        // Sync reports: their own retained table with a TTL, reachable only from the operator handler.
        Assert.NotNull(api["Environment"]!["Variables"]!["SYNC_REPORTS_TABLE"]);
        var reports = Assert.Single(baseResources, entry => entry.Key.StartsWith("SyncReports", StringComparison.Ordinal)).Value!;
        Assert.Equal("AWS::DynamoDB::Table", reports["Type"]!.ToString());
        Assert.Equal("Retain", reports["DeletionPolicy"]!.ToString());
        Assert.Equal("delete_after", reports["Properties"]!["TimeToLiveSpecification"]!["AttributeName"]!.ToString());
        Assert.Contains(OfType(baseResources, "AWS::ApiGatewayV2::Route"), route => route["RouteKey"]!.ToString() == "POST /v1/sync-reports");
        // Feedback: a retained table without a TTL, because the answers exist nowhere else.
        Assert.NotNull(api["Environment"]!["Variables"]!["FEEDBACK_TABLE"]);
        var feedback = Assert.Single(baseResources, entry => entry.Key.StartsWith("Feedback", StringComparison.Ordinal)).Value!;
        Assert.Equal("Retain", feedback["DeletionPolicy"]!.ToString());
        Assert.Null(feedback["Properties"]!["TimeToLiveSpecification"]);
        Assert.Equal(["owner", "id"], feedback["Properties"]!["KeySchema"]!.AsArray().Select(key => key!["AttributeName"]!.ToString()));
        Assert.All(["GET /v1/feedback", "POST /v1/feedback"], key =>
            Assert.Contains(OfType(baseResources, "AWS::ApiGatewayV2::Route"), route => route["RouteKey"]!.ToString() == key));
        Assert.Contains("secretsmanager:GetSecretValue", PolicyFor(baseResources, api).ToJsonString());
        Assert.DoesNotContain("secretsmanager:GetSecretValue", audioResources.ToJsonString());
        Assert.DoesNotContain("APPLE_API_SECRET_ARN", (baseResources.ToJsonString() + audioResources.ToJsonString()));
        Assert.DoesNotContain("GOOGLE_SERVICE_ACCOUNT_SECRET_ARN", (baseResources.ToJsonString() + audioResources.ToJsonString()));
        // Only the function that serves the catalog needs the popular books.
        Assert.Null(api["Environment"]!["Variables"]!["POPULAR_BOOKS"]);
        var anonymous = OfType(baseResources, "AWS::ApiGatewayV2::Route").Where(route => route["AuthorizationType"]?.ToString() is null or "NONE").ToArray();
        Assert.Equal(["POST /v1/purchases/apple/notifications", "POST /v1/purchases/google/notifications"],
            anonymous.Select(route => route["RouteKey"]!.ToString()).Order(StringComparer.Ordinal).ToArray());
        var openCatalog = OfType(audioResources, "AWS::ApiGatewayV2::Route").Where(route => route["AuthorizationType"]?.ToString() is null or "NONE").ToArray();
        Assert.Equal(["GET /v1/catalog/public-books", "GET /v1/catalog/public-books/{id}"],
            openCatalog.Select(route => route["RouteKey"]!.ToString()).Order(StringComparer.Ordinal).ToArray());
        foreach (var route in OfType(baseResources, "AWS::ApiGatewayV2::Route").Except(anonymous)
                     .Concat(OfType(audioResources, "AWS::ApiGatewayV2::Route").Except(openCatalog)))
        {
            Assert.DoesNotContain("/v1/admin/", route["RouteKey"]!.ToString());
            Assert.Equal("JWT", route["AuthorizationType"]!.ToString());
            Assert.Equal([OperatorStack.ScopeName], route["AuthorizationScopes"]!.Deserialize<string[]>()!);
        }
        Assert.All(OfType(audioResources, "AWS::ApiGatewayV2::Route"), route =>
            Assert.Matches("/v1/(book-alignments|catalog)|DELETE /v1/me", route["RouteKey"]!.ToString()));
        // Account deletion reaches feedback and people's files, never the shared ones under books/system/.
        var bookApi = Assert.Single(OfType(audioResources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == "BookApi");
        Assert.NotNull(bookApi["Environment"]!["Variables"]!["FEEDBACK_TABLE"]);
        var popular = bookApi["Environment"]!["Variables"]!["POPULAR_BOOKS"]!.ToString().Split(',');
        Assert.Equal((20, "wl-sniezka-041b2569", "wl-orwell-rok-1984-fdc8bc68"), (popular.Length, popular[0], popular[^1]));
        // The use of the free catalog books and the subscriptions that follow are counted from the log.
        string[] Counted(JsonObject resources, string space) => [.. OfType(resources, "AWS::Logs::MetricFilter")
            .Where(filter => filter["MetricTransformations"]![0]!["MetricNamespace"]!.ToString() == space)
            .Select(filter => filter["MetricTransformations"]![0]!["MetricName"]!.ToString()).Order(StringComparer.Ordinal)];
        Assert.Equal(["CatalogFirstPlaceTaken", "CatalogLastPlaceTaken", "CatalogLimitReached", "CatalogPlaceTaken"], Counted(audioResources, "FLL/Catalog"));
        Assert.Equal(["PremiumStarted", "PremiumStartedAtLimit"],
            Counted(baseResources, "FLL/Operator").Where(name => name.StartsWith("PremiumStarted", StringComparison.Ordinal)));
        // People wait for this function, so a new instance needs the processor share; the background ones do not.
        Assert.Equal([1024, 256, 256], new[] { "BookApi", "BookDispatch", "BookScale" }.Select(name => Assert.Single(OfType(audioResources, "AWS::Lambda::Function"),
            item => item["Handler"]?.ToString() == name)["MemorySize"]!.GetValue<int>()));
        var statements = PolicyFor(audioResources, bookApi)["PolicyDocument"]!["Statement"]!.AsArray();
        var delete = Assert.Single(statements, item => item!["Action"]!.ToJsonString().Contains("s3:DeleteObject", StringComparison.Ordinal))!;
        Assert.Contains("/books/user-*", delete["Resource"]!.ToJsonString());
        var versions = Assert.Single(statements, item => item!["Action"]!.ToJsonString().Contains("s3:ListBucketVersions", StringComparison.Ordinal))!;
        Assert.Equal("books/user-*", versions["Condition"]!["StringLike"]!["s3:prefix"]!.ToString());
        AssertScaleToZero(audio, audioResources);
        AssertWorkerLimit(audioResources, 1);
        Assert.Contains(OfType(audioResources, "AWS::DynamoDB::Table"), table =>
            table["DeletionProtectionEnabled"]?.GetValue<bool>() == true && table["StreamSpecification"]?["StreamViewType"]?.ToString() == "NEW_AND_OLD_IMAGES");
        var tasks = OfType(audioResources, "AWS::ECS::TaskDefinition").Select(task => task["ContainerDefinitions"]!.ToJsonString());
        Assert.Contains(tasks, task => task.Contains("BOOK_ALIGNMENT_QUEUE", StringComparison.Ordinal) && !task.Contains("OPERATOR_ALIGNMENT_PILOT", StringComparison.Ordinal));
        Assert.Contains(tasks, task => task.Contains("OPERATOR_ALIGNMENT_PILOT", StringComparison.Ordinal) && task.Contains("pl-300-v1", StringComparison.Ordinal));
        Assert.Empty(app.Synth().Manifest.Missing ?? []);
    }

    [Fact]
    public void BookWorkerLimitReachesTheControllerTheApiAndTheConcurrencyAlarm()
    {
        using var fixture = new Fixture();
        var account = new OperatorStack(fixture.App, "Operator", Env, fixture.Code, new OperatorOptions
        {
            GoogleClientId = "123-abc.apps.googleusercontent.com", GoogleClientSecretArn = GoogleSecret,
            LoginDomainPrefix = "fll-operator-123456789012", DailyModelLimit = 50, OpenAiSecretArn = OpenAi, AlignmentEnabled = true,
            BookWorkerLimit = 4,
        });
        var alignment = new AlignmentStack(fixture.App, "OperatorAlignment", Env, fixture.Code, operatorStack: account, availabilityZones: Zones,
            bookCode: fixture.Code);
        AssertWorkerLimit(Resources(Template.FromStack(alignment)), 4);
        using var invalid = new Fixture();
        Assert.Throws<ArgumentException>(() => new OperatorStack(invalid.App, "Operator", Env, invalid.Code, new OperatorOptions
        {
            GoogleClientId = "123-abc.apps.googleusercontent.com", GoogleClientSecretArn = GoogleSecret,
            LoginDomainPrefix = "fll-operator-123456789012", DailyModelLimit = 50, OpenAiSecretArn = OpenAi, AlignmentEnabled = true,
            BookWorkerLimit = 0,
        }));
    }

    [Fact]
    public void CatalogLimitsComeFromTheContextWithinTheirRanges()
    {
        using var fixture = new Fixture();
        OperatorStack Stack(string id, params (string, string)[] context) => new(fixture.App, id, Env, fixture.Code, Options(context));
        var stack = Stack("Catalog", ("freeCatalogBooks", "5"), ("premiumCatalogBooks", "30"), ("shortWorkMinutes", "15"), ("popularBooks", "wl-b,wl-a"));
        Assert.Equal(["wl-b", "wl-a"], stack.PopularBooks);
        var variables = Assert.Single(OfType(Resources(Template.FromStack(stack)), "AWS::Lambda::Function"),
            function => function["Handler"]?.ToString() == "Operator")["Environment"]!["Variables"]!;
        Assert.Equal(("5", "30", "15"), (variables["FREE_CATALOG_BOOKS"]!.ToString(), variables["PREMIUM_CATALOG_BOOKS"]!.ToString(),
            variables["SHORT_WORK_MINUTES"]!.ToString()));
        var tooMany = string.Join(',', Enumerable.Range(1, 41).Select(index => $"wl-{index}"));
        var tooLong = string.Join(',', Enumerable.Range(1, 20).Select(index => $"wl-{index}-{new string('a', 110)}"));
        foreach (var (index, (name, value)) in new[]
        {
            ("freeCatalogBooks", "0"), ("freeCatalogBooks", "101"), ("premiumCatalogBooks", "0"), ("premiumCatalogBooks", "1001"),
            ("shortWorkMinutes", "0"), ("shortWorkMinutes", "121"), ("popularBooks", "wl-a,wl-a"), ("popularBooks", "wl-a, wl-b"),
            ("popularBooks", tooMany), ("popularBooks", tooLong),
        }.Index())
            Assert.Throws<ArgumentException>(() => Stack($"Invalid{index}", (name, value)));
    }

    [Fact]
    public void BookFilesHaveNoExpiry()
    {
        using var fixture = new Fixture();
        var account = new OperatorStack(fixture.App, "Operator", Env, fixture.Code, new OperatorOptions
        {
            GoogleClientId = "123-abc.apps.googleusercontent.com", GoogleClientSecretArn = GoogleSecret,
            LoginDomainPrefix = "fll-operator-123456789012", DailyModelLimit = 50, OpenAiSecretArn = OpenAi, AlignmentEnabled = true,
        });
        var alignment = new AlignmentStack(fixture.App, "OperatorAlignment", Env, fixture.Code, operatorStack: account, availabilityZones: Zones,
            bookCode: fixture.Code);
        var bucket = Assert.Single(Resources(Template.FromStack(alignment)), item =>
            item.Key.StartsWith("BooksArtifacts", StringComparison.Ordinal) && item.Value!["Type"]!.ToString() == "AWS::S3::Bucket");
        Assert.Equal("Retain", bucket.Value!["DeletionPolicy"]!.ToString());
        // Uploads, results and catalog sources stay; only the parts of an unfinished upload are dropped.
        var rule = Assert.Single(bucket.Value["Properties"]!["LifecycleConfiguration"]!["Rules"]!.AsArray())!.AsObject();
        Assert.Equal(["AbortIncompleteMultipartUpload", "Id", "Status"], rule.Select(field => field.Key).Order(StringComparer.Ordinal));
        Assert.Equal(1, rule["AbortIncompleteMultipartUpload"]!["DaysAfterInitiation"]!.GetValue<int>());
    }

    private static void AssertWorkerLimit(JsonObject resources, int limit)
    {
        foreach (var handler in new[] { "BookScale", "BookApi" })
        {
            var function = Assert.Single(OfType(resources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == handler);
            Assert.Equal(limit.ToString(System.Globalization.CultureInfo.InvariantCulture),
                function["Environment"]!["Variables"]!["BOOK_WORKER_LIMIT"]!.ToString());
        }
        var concurrency = Assert.Single(OfType(resources, "AWS::CloudWatch::Alarm"), alarm =>
            alarm["MetricName"]?.ToString() == "WorkerTasks" && alarm["Statistic"]?.ToString() == "Maximum");
        Assert.Equal(limit, concurrency["Threshold"]!.GetValue<int>());
        Assert.Equal("GreaterThanThreshold", concurrency["ComparisonOperator"]!.ToString());
    }

    [Fact]
    public void SignInWithAppleNeedsACompleteSetup()
    {
        using var fixture = new Fixture();
        const string secret = "arn:aws:secretsmanager:eu-north-1:123456789012:secret:apple-sign-in-AbCdEf";
        (string, string)[] complete = [("appleSignInSecretArn", secret), ("appleSignInServicesId", "com.example.reader.login"),
            ("appleSignInTeamId", "ABCDE12345"), ("appleSignInKeyId", "KEY1234567")];
        (string, string)[] With(string name, string value) => [.. complete.Where(item => item.Item1 != name), (name, value)];
        OperatorStack Stack(string id, OperatorOptions options) => new(fixture.App, id, Env, fixture.Code, options);

        Assert.Null(Options().AppleSignIn);
        var template = Template.FromStack(Stack("Apple", Options(complete)));
        template.HasResourceProperties("AWS::Cognito::UserPoolIdentityProvider", new Dictionary<string, object>
        {
            ["ProviderName"] = "SignInWithApple", ["ProviderType"] = "SignInWithApple",
            ["AttributeMapping"] = new Dictionary<string, object> { ["email"] = "email", ["name"] = "name" },
            ["ProviderDetails"] = new Dictionary<string, object>
            {
                ["client_id"] = "com.example.reader.login", ["team_id"] = "ABCDE12345", ["key_id"] = "KEY1234567", ["authorize_scopes"] = "email name",
                ["private_key"] = $"{{{{resolve:secretsmanager:{secret}:SecretString:private_key::}}}}",
            },
        });
        template.HasResourceProperties("AWS::Cognito::UserPoolClient",
            new Dictionary<string, object> { ["SupportedIdentityProviders"] = new[] { "Google", "SignInWithApple" } });

        Assert.Throws<ArgumentException>(() => Options(("appleSignInSecretArn", secret)));
        Assert.Throws<ArgumentException>(() => Stack("Bundle", Options(With("appleSignInServicesId", "com.rubleuskia.foreignlanguagelearner"))));
        Assert.Throws<ArgumentException>(() => Stack("Team", Options(With("appleSignInTeamId", "short"))));
        Assert.Throws<ArgumentException>(() => Stack("Foreign", Options(With("appleSignInSecretArn", secret.Replace("eu-north-1", "us-east-1")))));
    }

    [Fact]
    public void PremiumIsSoldOnlyWithACompleteAppleSetup()
    {
        using var fixture = new Fixture();
        const string secret = "arn:aws:secretsmanager:eu-north-1:123456789012:secret:apple-iap-AbCdEf";
        OperatorStack Stack(string id, OperatorOptions options) => new(fixture.App, id, Env, fixture.Code, options);

        Assert.Null(Options(("appleEnvironments", "Sandbox")).Apple);
        var resources = Resources(Template.FromStack(Stack("Sale", Options(("appleApiSecretArn", secret),
            ("appleEnvironments", "Production,Sandbox"), ("appleAppId", "1234567890")))));
        var handler = Assert.Single(OfType(resources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == "Operator");
        var environment = handler["Environment"]!["Variables"]!;
        Assert.Equal((secret, "Production,Sandbox", "1234567890"), (environment["APPLE_API_SECRET_ARN"]!.ToString(),
            environment["APPLE_ENVIRONMENTS"]!.ToString(), environment["APPLE_APP_ID"]!.ToString()));
        Assert.Equal("com.rubleuskia.foreignlanguagelearner.premium.monthly,com.rubleuskia.foreignlanguagelearner.premium.yearly",
            environment["APPLE_PRODUCTS"]!.ToString());
        Assert.Contains(secret, PolicyFor(resources, handler).ToJsonString());

        Assert.Equal(["Sandbox"], Options(("appleApiSecretArn", secret)).Apple!.Environments);
        Assert.Throws<ArgumentException>(() => Stack("NoAppId", Options(("appleApiSecretArn", secret), ("appleEnvironments", "Production"))));
        Assert.Throws<ArgumentException>(() => Stack("Xcode", Options(("appleApiSecretArn", secret), ("appleEnvironments", "Xcode"))));
        Assert.Throws<ArgumentException>(() => Stack("Foreign", Options(("appleApiSecretArn", secret.Replace("eu-north-1", "us-east-1")))));
    }

    [Fact]
    public void GooglePlaySellsOnlyWithACompleteGoogleSetup()
    {
        using var fixture = new Fixture();
        const string secret = "arn:aws:secretsmanager:eu-north-1:123456789012:secret:google-play-AbCdEf";
        const string push = "play-push@reader-123.iam.gserviceaccount.com";
        OperatorStack Stack(string id, OperatorOptions options) => new(fixture.App, id, Env, fixture.Code, options);

        Assert.Null(Options(("googlePlayPushAccount", push)).GooglePlay);
        var resources = Resources(Template.FromStack(Stack("Sale", Options(("googlePlaySecretArn", secret), ("googlePlayPushAccount", push)))));
        var handler = Assert.Single(OfType(resources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == "Operator");
        var environment = handler["Environment"]!["Variables"]!;
        Assert.Equal((secret, push, "com.rubleuskia.foreignlanguagelearner", "premium"), (environment["GOOGLE_SERVICE_ACCOUNT_SECRET_ARN"]!.ToString(),
            environment["GOOGLE_PUSH_SERVICE_ACCOUNT"]!.ToString(), environment["GOOGLE_PACKAGE_NAME"]!.ToString(), environment["GOOGLE_PRODUCTS"]!.ToString()));
        Assert.Null(environment["APPLE_API_SECRET_ARN"]);
        Assert.Contains(secret, PolicyFor(resources, handler).ToJsonString());

        Assert.Throws<ArgumentException>(() => Options(("googlePlaySecretArn", secret)));
        Assert.Throws<ArgumentException>(() => Stack("Person", Options(("googlePlaySecretArn", secret), ("googlePlayPushAccount", "someone@example.com"))));
        Assert.Throws<ArgumentException>(() => Stack("Foreign",
            Options(("googlePlaySecretArn", secret.Replace("eu-north-1", "us-east-1")), ("googlePlayPushAccount", push))));
    }

    /// <summary>Operator options read from a minimal CDK context with these purchase settings.</summary>
    private static OperatorOptions Options(params (string Name, string Value)[] purchases)
    {
        var app = new App(new AppProps
        {
            Context = new Dictionary<string, object>(purchases.Select(item => KeyValuePair.Create(item.Name, (object)item.Value)))
            {
                ["googleClientId"] = "123-abc.apps.googleusercontent.com", ["googleClientSecretArn"] = GoogleSecret, ["openaiSecretArn"] = OpenAi,
                ["operatorAlignment"] = "false",
            },
        });
        return OperatorAssemblyOptions.FromContext(new CdkContext(app), Account).Operator;
    }

    private static void AssertScaleToZero(Template audio, JsonObject resources)
    {
        // The service starts and idles at zero; the old queue-only scale-out and its capacity floor of one are gone.
        audio.ResourceCountIs("AWS::ApplicationAutoScaling::ScalableTarget", 0);
        audio.ResourceCountIs("AWS::ApplicationAutoScaling::ScalingPolicy", 0);
        var service = Assert.Single(OfType(resources, "AWS::ECS::Service"));
        Assert.Equal(0, service["DesiredCount"]!.GetValue<int>());
        Assert.Equal(0, service["DeploymentConfiguration"]!["MinimumHealthyPercent"]!.GetValue<int>());
        Assert.Equal(100, service["DeploymentConfiguration"]!["MaximumPercent"]!.GetValue<int>());
        // 8 vCPU per worker: four workers fill the project's Fargate quota of 32 vCPU, and a deployment never adds tasks above the limit.
        var worker = Assert.Single(OfType(resources, "AWS::ECS::TaskDefinition"),
            item => item["ContainerDefinitions"]!.ToJsonString().Contains("book-worker", StringComparison.Ordinal));
        Assert.Equal("8192", worker["Cpu"]!.ToString());
        Assert.Equal("16384", worker["Memory"]!.ToString());

        var controller = Assert.Single(OfType(resources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == "BookScale");
        Assert.Equal(1, controller["ReservedConcurrentExecutions"]!.GetValue<int>());
        Assert.NotNull(controller["Environment"]!["Variables"]!["BOOK_WORKER_SERVICE"]);
        var policy = PolicyFor(resources, controller).ToJsonString();
        Assert.Contains("ecs:UpdateService", policy);
        Assert.Contains("ecs:cluster", policy);
        Assert.Contains("cloudwatch:PutMetricData", policy);
        Assert.Contains("FLL/BookWorker", policy);
        // The controller publishes the metrics of the queue itself; only the use of the catalog is counted from a log.
        Assert.All(OfType(resources, "AWS::Logs::MetricFilter"), filter =>
            Assert.Equal("FLL/Catalog", filter["MetricTransformations"]![0]!["MetricNamespace"]!.ToString()));
        Assert.DoesNotContain("iam:PassRole", policy);
        var statements = PolicyFor(resources, controller)["PolicyDocument"]!["Statement"]!.AsArray();
        // The idle sweep deletes stale pointers from the book queue only; the controller never sends work.
        Assert.DoesNotContain("sqs:SendMessage", policy);
        var sweep = Assert.Single(statements, row => row!["Action"]!.ToJsonString().Contains("sqs:DeleteMessage", StringComparison.Ordinal));
        Assert.Contains("BooksQueue", sweep!["Resource"]!.ToJsonString());
        Assert.DoesNotContain("DeadLetters", sweep["Resource"]!.ToJsonString());
        var update = Assert.Single(statements, row => row!["Action"]!.ToJsonString().Contains("ecs:UpdateService", StringComparison.Ordinal));
        Assert.NotEqual("*", update!["Resource"]!.ToString());

        var mappings = OfType(resources, "AWS::Lambda::EventSourceMapping").ToArray();
        Assert.Equal(2, mappings.Length);
        foreach (var mapping in mappings)
        {
            // Only transitions into queued: a queued insert, or a modify away from another status (not a dispatch reservation).
            var patterns = mapping["FilterCriteria"]!["Filters"]!.AsArray()
                .Select(filter => System.Text.Json.Nodes.JsonNode.Parse(filter!["Pattern"]!.ToString())!).ToArray();
            Assert.Equal(2, patterns.Length);
            var insert = Assert.Single(patterns, pattern => pattern["eventName"]![0]!.ToString() == "INSERT");
            Assert.Equal("queued", insert["dynamodb"]!["NewImage"]!["status"]!["S"]![0]!.ToString());
            var modify = Assert.Single(patterns, pattern => pattern["eventName"]![0]!.ToString() == "MODIFY");
            Assert.Equal("queued", modify["dynamodb"]!["NewImage"]!["status"]!["S"]![0]!.ToString());
            Assert.Equal("""[{"anything-but":["queued"]}]""", modify["dynamodb"]!["OldImage"]!["status"]!["S"]!.ToJsonString());
        }
        var schedule = Assert.Single(OfType(resources, "AWS::Events::Rule"), rule => rule["ScheduleExpression"]?.ToString() == "rate(1 minute)");
        Assert.Equal(2, schedule["Targets"]!.AsArray().Count);
        var refresh = Assert.Single(OfType(resources, "AWS::Events::Rule"), rule => rule["ScheduleExpression"]?.ToString() == "cron(0 3 ? * MON *)");
        Assert.Contains("catalog_refresh", Assert.Single(refresh["Targets"]!.AsArray())!["Input"]!.ToJsonString());
        var dispatcher = PolicyFor(resources, Assert.Single(OfType(resources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == "BookDispatch")).ToJsonString();
        Assert.Contains("dynamodb:PutItem", dispatcher);
        Assert.Contains("dynamodb:UpdateItem", dispatcher);
        Assert.DoesNotContain("dynamodb:DeleteItem", dispatcher);

        var protection = Assert.Single(OfType(resources, "AWS::IAM::Policy"),
            row => row["PolicyDocument"]!.ToJsonString().Contains("ecs:UpdateTaskProtection", StringComparison.Ordinal));
        Assert.Contains(":task/", protection["PolicyDocument"]!.ToJsonString());

        var alarms = OfType(resources, "AWS::CloudWatch::Alarm").Select(alarm => alarm["MetricName"]?.ToString()).ToHashSet();
        foreach (var metric in new[] { "IdleCompute", "StarvedDemand", "WorkerTasks" }) Assert.Contains(metric, alarms);
        var idle = Assert.Single(OfType(resources, "AWS::CloudWatch::Alarm"), alarm => alarm["MetricName"]?.ToString() == "IdleCompute");
        Assert.Equal(5, idle["EvaluationPeriods"]!.GetValue<int>());
        Assert.Contains(OfType(resources, "AWS::CloudWatch::Alarm"), alarm =>
            alarm["MetricName"]?.ToString() == "WorkerTasks" && alarm["TreatMissingData"]?.ToString() == "breaching");

        var oneShot = Assert.Single(OfType(resources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == "Api");
        Assert.Equal("false", oneShot["Environment"]!["Variables"]!["ACCEPT_NEW_JOBS"]!.ToString());
    }

    [Fact]
    public void PublicAlignmentKeepsItsWorkflowPoliciesAndCapabilityRoutes()
    {
        using var fixture = new Fixture();
        var stack = new AlignmentStack(fixture.App, "PublicTest", Env, fixture.Code);
        Assert.Throws<ArgumentException>(() => new AlignmentStack(new App(), "WrongRegion",
            new StackProps { Env = new Amazon.CDK.Environment { Region = "eu-central-1" } }, fixture.Code));
        var template = Template.FromStack(stack);
        template.ResourceCountIs("AWS::EC2::NatGateway", 0);
        template.ResourceCountIs("AWS::EC2::SecurityGroupIngress", 0);
        template.ResourceCountIs("AWS::Budgets::Budget", 0);
        template.ResourceCountIs("AWS::StepFunctions::StateMachineVersion", 1);
        template.ResourceCountIs("AWS::ApiGatewayV2::Api", 1);
        template.ResourceCountIs("AWS::ApiGatewayV2::Route", 9);
        var resources = Resources(template);
        foreach (var name in new[] { "Api", "Finalize", "Reconcile" })
            Assert.Equal("provided.al2023", Assert.Single(OfType(resources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == name)["Runtime"]!.ToString());
        var definition = Assert.Single(OfType(resources, "AWS::StepFunctions::StateMachine"))["DefinitionString"]!.ToJsonString();
        Assert.Contains("ecs:runTask.sync", definition);
        Assert.Contains("13500", definition);
        Assert.Contains("AssignPublicIp", definition);
        Assert.Contains("JobId", definition);
        var task = Assert.Single(OfType(resources, "AWS::ECS::TaskDefinition"));
        Assert.Equal("2048", task["Cpu"]!.ToString());
        Assert.Equal("8192", task["Memory"]!.ToString());
        Assert.Equal("X86_64", task["RuntimePlatform"]!["CpuArchitecture"]!.ToString());
        Assert.True(Assert.Single(OfType(resources, "AWS::S3::Bucket"))["PublicAccessBlockConfiguration"]!["BlockPublicPolicy"]!.GetValue<bool>());
        Assert.All(OfType(resources, "AWS::ApiGatewayV2::Route"), route =>
        {
            Assert.Equal("NONE", route["AuthorizationType"]!.ToString());
            Assert.Contains(" /v1/alignments", route["RouteKey"]!.ToString());
        });
    }

    [Fact]
    public void BenchmarkRemainsAStandalonePrivateTask()
    {
        using var fixture = new Fixture();
        fixture.App.Node.SetContext("benchmarkProject", Account);
        fixture.App.Node.SetContext("benchmarkZone", Zones[0]);
        BenchmarkAssembly.Define(fixture.App);
        var stack = Assert.IsType<Stack>(fixture.App.Node.FindChild("ForeignLanguageLearnerAudioBenchmark"));
        var template = Template.FromStack(stack);
        foreach (var type in new[] { "AWS::ApiGatewayV2::Api", "AWS::ECS::Service", "AWS::EC2::NatGateway", "AWS::Lambda::Function" })
            template.ResourceCountIs(type, 0);
        template.ResourceCountIs("AWS::ECS::TaskDefinition", 1);
        template.ResourceCountIs("AWS::IAM::Role", 2);
        var resources = Resources(template);
        Assert.True(Assert.Single(OfType(resources, "AWS::S3::Bucket"))["PublicAccessBlockConfiguration"]!["RestrictPublicBuckets"]!.GetValue<bool>());
        var task = Assert.Single(OfType(resources, "AWS::ECS::TaskDefinition"));
        Assert.Equal("2048", task["Cpu"]!.ToString());
        Assert.Equal("8192", task["Memory"]!.ToString());
    }

    private static JsonObject Resources(Template template) => JsonSerializer.SerializeToNode(template.ToJSON())!["Resources"]!.AsObject();
    private static IEnumerable<JsonNode> OfType(JsonObject resources, string type) => resources
        .Where(pair => pair.Value!["Type"]!.ToString() == type).Select(pair => pair.Value!["Properties"]!);

    private static JsonNode PolicyFor(JsonObject resources, JsonNode function)
    {
        var role = function["Role"]!["Fn::GetAtt"]![0]!.ToString();
        return Assert.Single(OfType(resources, "AWS::IAM::Policy"),
            policy => policy["Roles"]!.AsArray().Any(reference => reference?["Ref"]?.ToString() == role));
    }

    private sealed class Fixture : IDisposable
    {
        private readonly DirectoryInfo path = Directory.CreateTempSubdirectory("cloud-template-test-");
        public App App { get; }
        public Code Code => Amazon.CDK.AWS.Lambda.Code.FromAsset(Path.Combine(path.FullName, "asset"));

        public Fixture()
        {
            var asset = path.CreateSubdirectory("asset");
            File.WriteAllText(Path.Combine(asset.FullName, "index.py"), "# Test asset\n");
            App = new App(new AppProps
            {
                Outdir = Path.Combine(path.FullName, "cdk.out"),
                Context = new Dictionary<string, object>
                {
                    ["workerRepositoryName"] = "worker", ["workerImageDigest"] = Digest,
                    [$"availability-zones:account={Account}:region={Region}"] = Zones,
                },
            });
        }

        public void Dispose() => path.Delete(recursive: true);
    }
}
