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
    private const string AppleKey = "arn:aws:secretsmanager:eu-north-1:123456789012:secret:apple-AbCdEf";
    private static readonly string[] Zones = ["eu-north-1a", "eu-north-1b"];
    private static readonly StackProps Env = new() { Env = new Amazon.CDK.Environment { Account = Account, Region = Region } };
    private static readonly string Digest = $"sha256:{new string('a', 64)}";

    [Theory]
    [InlineData("dev", "Sandbox")]
    [InlineData("prod", "Production")]
    public void BillingAndTranslationRetainAuthorizationAndResourceBoundaries(string stage, string appleEnvironment)
    {
        using var fixture = new Fixture();
        var (foundation, billing, translation) = Subscription(fixture, stage);
        Assert.Equal(appleEnvironment, foundation.Common["APPLE_ENVIRONMENT"]);
        Assert.Equal("false", foundation.Common["ACCEPT_TRANSLATIONS"]);
        Assert.Equal("false", foundation.Common["ACCEPT_ALIGNMENTS"]);

        var baseTemplate = Template.FromStack(foundation);
        var billTemplate = Template.FromStack(billing);
        var aiTemplate = Template.FromStack(translation);
        baseTemplate.ResourceCountIs("AWS::Lambda::Function", 2);
        billTemplate.ResourceCountIs("AWS::Lambda::Function", 5);
        aiTemplate.ResourceCountIs("AWS::Lambda::Function", 4);
        aiTemplate.ResourceCountIs("AWS::ApiGatewayV2::Route", 17);
        aiTemplate.ResourceCountIs("AWS::EC2::NatGateway", 0);
        aiTemplate.ResourceCountIs("AWS::ECS::TaskDefinition", 0);

        var baseResources = Resources(baseTemplate);
        var billResources = Resources(billTemplate);
        var aiResources = Resources(aiTemplate);
        foreach (var lambda in OfType(baseResources, "AWS::Lambda::Function")
            .Concat(OfType(billResources, "AWS::Lambda::Function")).Concat(OfType(aiResources, "AWS::Lambda::Function")))
            Assert.Equal("provided.al2023", lambda["Runtime"]?.ToString());
        foreach (var route in OfType(baseResources, "AWS::ApiGatewayV2::Route")
            .Concat(OfType(billResources, "AWS::ApiGatewayV2::Route")).Concat(OfType(aiResources, "AWS::ApiGatewayV2::Route")))
        {
            Assert.DoesNotContain("/v1/admin/", route["RouteKey"]!.ToString());
            var webhook = route["RouteKey"]!.ToString().StartsWith("POST /v1/webhooks/", StringComparison.Ordinal);
            Assert.Equal(webhook ? "NONE" : "JWT", route["AuthorizationType"]!.ToString());
            if (!webhook) Assert.Equal(["paid-cloud/access"], route["AuthorizationScopes"]!.Deserialize<string[]>()!);
        }
        var web = Assert.Single(OfType(billResources, "AWS::Lambda::Function"), resource => resource["Handler"]?.ToString() == "Webhook");
        Assert.Null(web["Environment"]!["Variables"]!["APPLE_API_SECRET_ARN"]);
        var webhookPolicy = PolicyFor(billResources, web).ToJsonString();
        Assert.Contains("dynamodb:PutItem", webhookPolicy);
        Assert.DoesNotContain("dynamodb:UpdateItem", webhookPolicy);
        Assert.DoesNotContain("secretsmanager:GetSecretValue", webhookPolicy);
        var worker = Assert.Single(OfType(aiResources, "AWS::Lambda::Function"), resource => resource["Handler"]?.ToString() == "Inference");
        var secret = Assert.Single(OfType(aiResources, "AWS::IAM::Policy"),
            resource => resource["PolicyDocument"]!.ToJsonString().Contains("secretsmanager:GetSecretValue", StringComparison.Ordinal));
        Assert.Same(secret, PolicyFor(aiResources, worker));
        Assert.Contains(OfType(aiResources, "AWS::DynamoDB::Table"), table =>
            table["DeletionProtectionEnabled"]?.GetValue<bool>() == true && table["PointInTimeRecoverySpecification"]?["PointInTimeRecoveryEnabled"]?.GetValue<bool>() == true);
        Assert.Contains(OfType(aiResources, "AWS::DynamoDB::Table"), table =>
            table["TimeToLiveSpecification"]?["AttributeName"]?.ToString() == "delete_after" &&
            table["PointInTimeRecoverySpecification"]?["PointInTimeRecoveryEnabled"]?.GetValue<bool>() == false);
    }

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
        foundation.ResourceCountIs("AWS::DynamoDB::Table", 3);
        foundation.ResourceCountIs("AWS::SQS::Queue", 0);
        foundation.ResourceCountIs("AWS::ApiGatewayV2::Route", 24);
        foundation.HasResourceProperties("AWS::ApiGatewayV2::Route", new Dictionary<string, object> { ["RouteKey"] = "POST /v1/listening-choices" });
        var providerAlarms = OfType(Resources(foundation), "AWS::CloudWatch::Alarm").Where(alarm => alarm["Namespace"]?.ToString() == "FLL/Inference").ToArray();
        Assert.Equal(7, providerAlarms.Length);
        Assert.All(providerAlarms, alarm => Assert.Contains(alarm["Dimensions"]!.AsArray(),
            dimension => dimension!["Name"]!.ToString() == "Service" && dimension["Value"]!.ToString() == "operator"));
        Assert.Contains(providerAlarms, alarm => alarm["MetricName"]!.ToString() == "FallbackServed");
        var operatorEnvironment = OfType(Resources(foundation), "AWS::Lambda::Function")
            .Select(function => function["Environment"]?["Variables"]).Single(variables => variables?["DAILY_MODEL_LIMIT"] is not null)!;
        Assert.Equal(("100", "1000", "gpt-5-nano"), (operatorEnvironment["TRIAL_REQUESTS"]!.ToString(),
            operatorEnvironment["TRIAL_DAILY_LIMIT"]!.ToString(), operatorEnvironment["TRIAL_MODEL"]!.ToString()));
        audio.ResourceCountIs("AWS::ApiGatewayV2::Route", 12);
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
        Assert.Equal(["ALLOW_REFRESH_TOKEN_AUTH"], client["ExplicitAuthFlows"]!.Deserialize<string[]>()!);
        Assert.True(client["EnableTokenRevocation"]!.GetValue<bool>());
        Assert.Equal((15, 15, 365 * 24 * 60), (client["AccessTokenValidity"]!.GetValue<int>(), client["IdTokenValidity"]!.GetValue<int>(),
            client["RefreshTokenValidity"]!.GetValue<int>()));
        Assert.Equal(("minutes", "minutes", "minutes"), (client["TokenValidityUnits"]!["AccessToken"]!.ToString(),
            client["TokenValidityUnits"]!["IdToken"]!.ToString(), client["TokenValidityUnits"]!["RefreshToken"]!.ToString()));
        var api =Assert.Single(OfType(baseResources, "AWS::Lambda::Function"));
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
        Assert.Contains("secretsmanager:GetSecretValue", PolicyFor(baseResources, api).ToJsonString());
        Assert.DoesNotContain("secretsmanager:GetSecretValue", audioResources.ToJsonString());
        Assert.DoesNotContain("APPLE_API_SECRET_ARN", (baseResources.ToJsonString() + audioResources.ToJsonString()));
        Assert.Equal("saint-exupery-maly-ksiaze", api["Environment"]!["Variables"]!["FREE_LIBRARY_BOOKS"]!.ToString());
        var anonymous = OfType(baseResources, "AWS::ApiGatewayV2::Route").Where(route => route["AuthorizationType"]?.ToString() is null or "NONE").ToArray();
        Assert.Equal(["GET /v1/library/free-books", "GET /v1/library/free-books/{id}/download"],
            anonymous.Select(route => route["RouteKey"]!.ToString()).Order(StringComparer.Ordinal).ToArray());
        foreach (var route in OfType(baseResources, "AWS::ApiGatewayV2::Route").Except(anonymous).Concat(OfType(audioResources, "AWS::ApiGatewayV2::Route")))
        {
            Assert.DoesNotContain("/v1/admin/", route["RouteKey"]!.ToString());
            Assert.Equal("JWT", route["AuthorizationType"]!.ToString());
            Assert.Equal([OperatorStack.ScopeName], route["AuthorizationScopes"]!.Deserialize<string[]>()!);
        }
        Assert.All(OfType(audioResources, "AWS::ApiGatewayV2::Route"), route =>
            Assert.Matches("/v1/(book-alignments|catalog)", route["RouteKey"]!.ToString()));
        AssertScaleToZero(audio, audioResources);
        Assert.Contains(OfType(audioResources, "AWS::DynamoDB::Table"), table =>
            table["DeletionProtectionEnabled"]?.GetValue<bool>() == true && table["StreamSpecification"]?["StreamViewType"]?.ToString() == "NEW_AND_OLD_IMAGES");
        var tasks = OfType(audioResources, "AWS::ECS::TaskDefinition").Select(task => task["ContainerDefinitions"]!.ToJsonString());
        Assert.Contains(tasks, task => task.Contains("BOOK_ALIGNMENT_QUEUE", StringComparison.Ordinal) && !task.Contains("OPERATOR_ALIGNMENT_PILOT", StringComparison.Ordinal));
        Assert.Contains(tasks, task => task.Contains("OPERATOR_ALIGNMENT_PILOT", StringComparison.Ordinal) && task.Contains("pl-300-v1", StringComparison.Ordinal));
        Assert.Empty(app.Synth().Manifest.Missing ?? []);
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

        var controller = Assert.Single(OfType(resources, "AWS::Lambda::Function"), item => item["Handler"]?.ToString() == "BookScale");
        Assert.Equal(1, controller["ReservedConcurrentExecutions"]!.GetValue<int>());
        Assert.NotNull(controller["Environment"]!["Variables"]!["BOOK_WORKER_SERVICE"]);
        var policy = PolicyFor(resources, controller).ToJsonString();
        Assert.Contains("ecs:UpdateService", policy);
        Assert.Contains("ecs:cluster", policy);
        Assert.Contains("cloudwatch:PutMetricData", policy);
        Assert.Contains("FLL/BookWorker", policy);
        Assert.Empty(OfType(resources, "AWS::Logs::MetricFilter"));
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
    public void AlignmentKeepsItsWorkflowPoliciesAndPaidRoutes()
    {
        using var fixture = new Fixture();
        var (foundation, _, _) = Subscription(fixture, "dev");
        var paid = new AlignmentStack(fixture.App, "Paid", Env, fixture.Code, foundation);
        var publicTest = new AlignmentStack(fixture.App, "PublicTest", Env, fixture.Code);
        Assert.Throws<ArgumentException>(() => new AlignmentStack(new App(), "WrongRegion",
            new StackProps { Env = new Amazon.CDK.Environment { Region = "eu-central-1" } }, fixture.Code));
        foreach (var stack in new Stack[] { paid, publicTest })
        {
            var template = Template.FromStack(stack);
            template.ResourceCountIs("AWS::EC2::NatGateway", 0);
            template.ResourceCountIs("AWS::EC2::SecurityGroupIngress", 0);
            template.ResourceCountIs("AWS::Budgets::Budget", 0);
            template.ResourceCountIs("AWS::StepFunctions::StateMachineVersion", 1);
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
        }
        var paidTemplate = Template.FromStack(paid);
        paidTemplate.ResourceCountIs("AWS::ApiGatewayV2::Api", 0);
        Assert.All(OfType(Resources(paidTemplate), "AWS::ApiGatewayV2::Route"), route =>
        {
            Assert.Equal("JWT", route["AuthorizationType"]!.ToString());
            Assert.Contains("/v2/alignments", route["RouteKey"]!.ToString());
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

    private static (CloudFoundationStack, CloudBillingStack, CloudTranslationStack) Subscription(Fixture fixture, string stage)
    {
        var configuration = new CloudConfiguration(stage, "app", "team", "key", AppleKey, "fll://auth", "cloud-test", ["monthly"], null, false, false);
        var foundation = new CloudFoundationStack(fixture.App, "Foundation", Env, fixture.Code, configuration);
        return (foundation, new CloudBillingStack(fixture.App, "Billing", Env, foundation, fixture.Code,
                new CloudBillingOptions { AppleApiSecretArn = AppleKey, Products = ["monthly"], AppAppleId = "12345" }),
            new CloudTranslationStack(fixture.App, "Translation", Env, foundation, fixture.Code, OpenAi));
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
