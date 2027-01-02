using System.Text.Json;
using System.Text.Json.Nodes;
using Xunit;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl.Tests;

public sealed class ControlTests
{
    [Fact]
    public void MetadataOnlyConfigurationCannotContainSecretsOrAnotherRegion()
    {
        var fixture = Configuration();
        var checkedConfig = ControlConfig.Validate(fixture);
        Assert.Equal(new[] { ControlConfig.Operator }, checkedConfig.ExpectedStacks());
        Assert.Equal("50", checkedConfig.DeploymentContext()["dailyModelLimit"]);
        Assert.Equal("1-abc.apps.googleusercontent.com", checkedConfig.DeploymentContext()["googleClientId"]);
        fixture["context"]!["openaiSecretArn"] = "sk-private";
        Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture));
        fixture = Configuration();
        fixture["context"]!["googleClientSecretArn"] = "GOCSPX-private";
        Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture));
        fixture = Configuration();
        fixture["context"]!.AsObject().Remove("googleClientId");
        Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture).DeploymentContext());
        fixture = Configuration();
        fixture["context"]!["operatorUsername"] = "operator";
        Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture));
        fixture = Configuration();
        fixture["region"] = "us-east-1";
        Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture));
        fixture = Configuration();
        fixture["context"]!["openaiSecretArn"] = "arn:aws:secretsmanager:eu-north-1:222222222222:secret:foreign-ABCDEF";
        Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture));
        fixture = Configuration();
        fixture["deployment_mode"] = "subscription";
        Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture));
        fixture = Configuration();
        fixture["policy_file"] = "/tmp/policy.json";
        Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture));
        // The daily question quota is an optional context value within the stack's 1..1000 range.
        fixture = Configuration();
        fixture["context"]!["questionDailyLimit"] = "45";
        Assert.Equal("45", ControlConfig.Validate(fixture).DeploymentContext()["questionDailyLimit"]);
        Assert.False(ControlConfig.Validate(Configuration()).DeploymentContext().ContainsKey("questionDailyLimit"));
        foreach (var invalid in new[] { "0", "1001", "ten", "-5" })
        {
            fixture["context"]!["questionDailyLimit"] = invalid;
            Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture).DeploymentContext());
        }
        // The limits of the plans are optional context values within the ranges of the stack.
        fixture = Configuration();
        foreach (var (name, value) in new[]
        {
            ("trialRequests", "100"), ("trialDailyLimit", "3000"), ("trialDailyAttempts", "150"), ("premiumRequests", "5000"),
            ("premiumDailyLimit", "100000"), ("premiumDailyAttempts", "600"), ("premiumAlignmentHours", "20"), ("alignmentDailyLimit", "10"),
            ("premiumStorageGigabytes", "10"), ("downloadDailyGigabytes", "5"), ("freeLibraryBooks", "katarynka,robinson-crusoe"),
        })
        {
            fixture["context"]![name] = value;
            Assert.Equal(value, ControlConfig.Validate(fixture).DeploymentContext()[name]);
            Assert.False(ControlConfig.Validate(Configuration()).DeploymentContext().ContainsKey(name));
        }
        foreach (var (name, invalid) in new[]
        {
            ("trialRequests", "10001"), ("premiumRequests", "0"), ("premiumDailyLimit", "100001"), ("premiumStorageGigabytes", "1001"),
            ("premiumStorageGigabytes", "ten"), ("premiumAlignmentHours", "020"), ("downloadDailyGigabytes", "-1"),
            ("freeLibraryBooks", "katarynka, robinson-crusoe"), ("freeLibraryBooks", "Katarynka"), ("freeLibraryBooks", ""),
        })
        {
            fixture = Configuration();
            fixture["context"]![name] = invalid;
            Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture).DeploymentContext());
        }
        // The oldest served versions of the apps; without them every version is served.
        foreach (var name in new[] { "minimumIosVersion", "minimumAndroidVersion" })
        {
            fixture = Configuration();
            fixture["context"]![name] = "1.2.0";
            Assert.Equal("1.2.0", ControlConfig.Validate(fixture).DeploymentContext()[name]);
            Assert.False(ControlConfig.Validate(Configuration()).DeploymentContext().ContainsKey(name));
            foreach (var invalid in new[] { "1.2", "1.2.0.1", "v1.2.0", "1.2.0 ", "" })
            {
                fixture["context"]![name] = invalid;
                Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture).DeploymentContext());
            }
        }
        // The book worker limit: 1 before the App Store release, 5 after it.
        fixture = Configuration();
        fixture["context"]!["bookWorkerLimit"] = "5";
        Assert.Equal("5", ControlConfig.Validate(fixture).DeploymentContext()["bookWorkerLimit"]);
        Assert.False(ControlConfig.Validate(Configuration()).DeploymentContext().ContainsKey("bookWorkerLimit"));
        foreach (var invalid in new[] { "0", "11", "05", "five", "-1" })
        {
            fixture["context"]!["bookWorkerLimit"] = invalid;
            Assert.Throws<ControlError>(() => ControlConfig.Validate(fixture).DeploymentContext());
        }
    }

    [Fact]
    public void AppleSignInSettingsAreCheckedBeforeDeployment()
    {
        var secret = ("appleSignInSecretArn", $"arn:aws:secretsmanager:eu-north-1:{Configuration()["account_id"]}:secret:apple-sign-in-AbCdEf");
        var services = ("appleSignInServicesId", "com.example.reader.login");
        var team = ("appleSignInTeamId", "ABCDE12345");
        var key = ("appleSignInKeyId", "KEY1234567");
        Assert.False(Context().ContainsKey("appleSignInSecretArn"));
        Assert.Equal("KEY1234567", Context(secret, services, team, key)["appleSignInKeyId"]);
        Assert.Throws<ControlError>(() => Context(secret, team, key));
        Assert.Throws<ControlError>(() => Context(secret, services, team));
        Assert.Throws<ControlError>(() => Context(("appleSignInSecretArn", "-----BEGIN PRIVATE KEY-----"), services, team, key));
    }

    [Fact]
    public void ApplePurchaseSettingsAreCheckedBeforeDeployment()
    {
        var secret = ("appleApiSecretArn", $"arn:aws:secretsmanager:eu-north-1:{Configuration()["account_id"]}:secret:apple-iap-AbCdEf");
        Assert.False(Context().ContainsKey("appleApiSecretArn"));
        Assert.Equal("Production,Sandbox", Context(secret, ("appleEnvironments", "Production,Sandbox"), ("appleAppId", "1234567890"))["appleEnvironments"]);
        Assert.Throws<ControlError>(() => Context(("appleApiSecretArn", "-----BEGIN PRIVATE KEY-----")));
        Assert.Throws<ControlError>(() => Context(secret, ("appleEnvironments", "Xcode")));
        Assert.Throws<ControlError>(() => Context(secret, ("appleEnvironments", "Production")));
        Assert.Throws<ControlError>(() => Context(secret, ("appleAppId", "com.example")));
    }

    [Fact]
    public void GooglePlaySettingsAreCheckedBeforeDeployment()
    {
        var secret = ("googlePlaySecretArn", $"arn:aws:secretsmanager:eu-north-1:{Configuration()["account_id"]}:secret:google-play-AbCdEf");
        var push = ("googlePlayPushAccount", "play-push@reader-123.iam.gserviceaccount.com");
        Assert.False(Context().ContainsKey("googlePlaySecretArn"));
        Assert.Equal(push.Item2, Context(secret, push)["googlePlayPushAccount"]);
        Assert.Throws<ControlError>(() => Context(secret));
        Assert.Throws<ControlError>(() => Context(secret, ("googlePlayPushAccount", "someone@example.com")));
        Assert.Throws<ControlError>(() => Context(("googlePlaySecretArn", """{"private_key":"x"}"""), push));
    }

    private static Dictionary<string, string> Context(params (string Name, string Value)[] values)
    {
        var fixture = Configuration();
        foreach (var (name, value) in values) fixture["context"]![name] = value;
        return ControlConfig.Validate(fixture).DeploymentContext();
    }

    [Fact]
    public void OpenApiDocumentsSentenceQuestionsLikeTheOtherTranslationRoutes()
    {
        var stack = new StackSnapshot
        {
            Name = ControlConfig.Operator, Status = "CREATE_COMPLETE", Tags = new Dictionary<string, string?>(),
            Outputs = new Dictionary<string, string?> { ["ApiUrl"] = "https://abc123.execute-api.eu-north-1.amazonaws.com/" },
        };
        var discovery = new Discovery([stack], [], [], "2026-01-01T00:00:00Z");
        var routes = new[] { "POST /v1/sentence-questions", "POST /v1/word-explanations", "POST /v1/listening-choices" }
            .Select(route => new ApiRoute(route, "JWT")).ToArray();
        var api = ControlOpenApi.Specification(discovery, routes);
        var operation = api["paths"]!["/v1/sentence-questions"]!["post"]!;
        Assert.Equal("Переводы", operation["tags"]![0]!.ToString());
        Assert.Contains(operation["parameters"]!.AsArray(), parameter => parameter!["name"]!.ToString() == "Idempotency-Key");
        var body = operation["requestBody"]!["content"]!["application/json"]!;
        Assert.Equal(["schema_version", "sentence", "selected_text", "question_kind", "question", "source_language", "target_language"],
            body["schema"]!["required"]!.AsArray().Select(name => name!.ToString()).ToArray());
        Assert.True(body["schema"]!["properties"]!["selected_text"]!["nullable"]!.GetValue<bool>());
        Assert.Equal(5, body["schema"]!["properties"]!["question_kind"]!["enum"]!.AsArray().Count);
        var example = body["example"]!.AsObject();
        Assert.Equal("why_this_form", example["question_kind"]!.ToString());
        // The nullable fields are present in the example as JSON null, as the API requires them in a body.
        Assert.True(example.ContainsKey("question") && example["question"] is null);
        Assert.Contains(api["paths"]!["/v1/word-explanations"]!["post"]!["parameters"]!.AsArray(), parameter => parameter!["name"]!.ToString() == "Idempotency-Key");
    }

    [Fact]
    public async Task OperationLogStreamsCommandOutputWhileRunningAndRecordsStages()
    {
        if (OperatingSystem.IsWindows()) return;
        var directory = Directory.CreateTempSubdirectory("control-stream-test-");
        try
        {
            var journal = new OperationJournal(directory.FullName);
            var id = Guid.NewGuid().ToString("N");
            journal.Create(new OperationQueued(id, "prepare", "running", Stamp(), null, null, null, ""));
            var run = new OperationRun(journal, id, OperationCommands.OutputLimit);
            run.Phase("verify");
            run.Phase("synth");
            var command = new OperationCommands(run).Execute(directory.FullName, ["/bin/sh", "-c", "echo al\"\"pha; echo be\"\"ta >&2; sleep 3; echo gam\"\"ma"]);
            var streamed = false;
            for (var attempt = 0; attempt < 40 && !command.IsCompleted; attempt++)
            {
                await Task.Delay(100);
                var log = OperationHeader.Of(journal.Get(id)).Log!;
                if (log.Contains("alpha") && log.Contains("beta") && !log.Contains("gamma")) streamed = true;
            }
            await command;
            Assert.True(streamed, "Output must reach the log before the command exits");
            var final = OperationHeader.Of(journal.Get(id)).Log!;
            Assert.Single(System.Text.RegularExpressions.Regex.Matches(final, "alpha"));
            Assert.Contains("gamma", final);
            var phases = journal.Get(id).Deserialize<OperationPhases>()!.Phases!;
            Assert.Equal(new[] { "verify", "synth" }, phases.Select(mark => mark.Id));
            Assert.Null(journal.Get(id)["child_pid"]?.GetValue<int?>());
        }
        finally { directory.Delete(recursive: true); }
    }

    [Fact]
    public void ExpiredChangedAndTamperedPlansFailClosed()
    {
        var directory = Directory.CreateTempSubdirectory("control-plan-test-");
        try
        {
            var area = directory.CreateSubdirectory("0123456789abcdef0123456789abcdef");
            var artifact = Path.Combine(area.FullName, "template.json");
            File.WriteAllText(artifact, "{}");
            var config = ControlConfig.Validate(Configuration());
            var plan = new JsonObject
            {
                ["id"] = area.Name, ["action"] = "prepare", ["state"] = "ready", ["tag"] = "v0.0.1-backend.123", ["prepared_at"] = 100.0,
                ["config_hash"] = Digest(config.Raw), ["artifact_hash"] = ControlDeployment.TreeDigest(area.FullName),
            };
            var input = new JsonObject { ["confirm"] = $"{config.Account}/v0.0.1-backend.123" }.Deserialize<OperationRequest>()!;
            ControlDeployment.ValidatePlan(directory.FullName, PreparedPlan.Of(plan), config, input, 101);
            Assert.Throws<ControlError>(() => ControlDeployment.ValidatePlan(directory.FullName, PreparedPlan.Of(plan), config, input, 5000));
            plan["state"] = "consumed";
            Assert.Throws<ControlError>(() => ControlDeployment.ValidatePlan(directory.FullName, PreparedPlan.Of(plan), config, input, 101));
            plan["state"] = "ready";
            File.WriteAllText(artifact, "{\"changed\":true}");
            Assert.Throws<ControlError>(() => ControlDeployment.ValidatePlan(directory.FullName, PreparedPlan.Of(plan), config, input, 101));
        }
        finally { directory.Delete(recursive: true); }
    }

    [Fact]
    public void AssemblyRequiresJwtForUserRoutesAndPinsRegionAndStack()
    {
        var area = Directory.CreateTempSubdirectory("control-assembly-test-");
        try
        {
            var config = ControlConfig.Validate(Configuration());
            Write(Path.Combine(area.FullName, "manifest.json"), new JsonObject
            {
                ["artifacts"] = new JsonObject { ["operator"] = new JsonObject { ["type"] = "aws:cloudformation:stack",
                    ["environment"] = $"aws://{config.Account}/eu-north-1", ["properties"] = new JsonObject { ["stackName"] = ControlConfig.Operator, ["templateFile"] = "test.json" } } },
            });
            var template = JsonNode.Parse("""{"Resources":{"Route":{"Type":"AWS::ApiGatewayV2::Route","Properties":{"RouteKey":"GET /v1/me","AuthorizationType":"JWT"}}}}""")!;
            var path = Path.Combine(area.FullName, "test.json");
            Write(path, template);
            Assert.Single(ControlDeployment.Assembly(config, area.FullName));
            template["Resources"]!["Route"]!["Properties"]!["AuthorizationType"] = "NONE";
            Write(path, template);
            Assert.Throws<ControlError>(() => ControlDeployment.Assembly(config, area.FullName));
            foreach (var route in new[] { "GET /v1/library/free-books", "GET /v1/library/free-books/{id}/download",
                         "GET /v1/catalog/public-books", "GET /v1/catalog/public-books/{id}",
                         "POST /v1/purchases/apple/notifications", "POST /v1/purchases/google/notifications" })
            {
                template["Resources"]!["Route"]!["Properties"]!["RouteKey"] = route;
                Write(path, template);
                Assert.Single(ControlDeployment.Assembly(config, area.FullName));
            }
            foreach (var route in new[] { "GET /v1/library/free-books/{id}", "GET /v1/catalog/books", "POST /v1/purchases/apple" })
            {
                template["Resources"]!["Route"]!["Properties"]!["RouteKey"] = route;
                Write(path, template);
                Assert.Throws<ControlError>(() => ControlDeployment.Assembly(config, area.FullName));
            }
        }
        finally { area.Delete(recursive: true); }
    }

    [Fact]
    public void AwsSignInUsesTheProfileKindAndReadsTheCliOutput()
    {
        Assert.Equal(["login", "--profile", "fll-prod", "--region", "eu-north-1"], ControlAwsLogin.Command("fll-prod", identityCenter: false));
        Assert.Equal(["sso", "login", "--profile", "fll-prod"], ControlAwsLogin.Command("fll-prod", identityCenter: true));
        Assert.Equal("https://device.sso.eu-north-1.amazonaws.com/?user_code=ABCD-EFGH",
            ControlAwsLogin.SignInUrl("Then enter the code at: https://device.sso.eu-north-1.amazonaws.com/?user_code=ABCD-EFGH"));
        Assert.Null(ControlAwsLogin.SignInUrl("Visit https://evil.example/aws to continue"));
        Assert.Equal("Error: login was cancelled", ControlAwsLogin.LastLine("Opening browser\n\nError: login was cancelled\n"));
        Assert.Equal(301, ControlAwsLogin.LastLine(new string('x', 500)).Length);
    }

    [Fact]
    public void DiffIncludesPolicyChangesAndRetainedResources()
    {
        var old = JsonNode.Parse("""{"Resources":{"A":{"Type":"AWS::S3::Bucket","DeletionPolicy":"Retain"},"Policy":{"Type":"AWS::IAM::Policy","Properties":{"PolicyDocument":"one"}}}}""")!.AsObject();
        var updated = JsonNode.Parse("""{"Resources":{"Policy":{"Type":"AWS::IAM::Policy","Properties":{"PolicyDocument":"two"}}}}""")!.AsObject();
        var diff = ControlDeployment.Changes(old, updated, "Stack");
        Assert.Equal(2, diff.Count);
        Assert.True(diff[0].Retained);
        Assert.True(diff[1].Review);
        Assert.Equal("PolicyDocument", diff[1].ChangedFields[0]);
    }

    [Fact]
    public void ResourceChangesKeepTheirStoredPlanFormat()
    {
        // resource-changes.json and the plan record's resource_changes: "retained" is written for resource rows only.
        var old = JsonNode.Parse("""{"Resources":{"A":{"Type":"AWS::S3::Bucket","DeletionPolicy":"Retain"},"Policy":{"Type":"AWS::IAM::Policy","Properties":{"PolicyDocument":"one"}}},"Outputs":{"Url":{"Value":"x"}}}""")!.AsObject();
        var updated = JsonNode.Parse("""{"Resources":{"Policy":{"Type":"AWS::IAM::Policy","Properties":{"PolicyDocument":"two"}}}}""")!.AsObject();
        Assert.Equal("""[{"stack":"Stack","logical_id":"A","type":"AWS::S3::Bucket","action":"remove","changed_fields":[],"retained":true,"review":true},""" +
            """{"stack":"Stack","logical_id":"Policy","type":"AWS::IAM::Policy","action":"modify","changed_fields":["PolicyDocument"],"retained":false,"review":true},""" +
            """{"stack":"Stack","logical_id":"Outputs.Url","type":"CloudFormation::Outputs","action":"remove","changed_fields":["Outputs"],"review":true}]""",
            JsonSerializer.Serialize(ControlDeployment.Changes(old, updated, "Stack")));
    }

    [Theory]
    [InlineData("https://evil.test/something")]
    [InlineData("https://s3.eu-north-1.amazonaws.com@evil.test/a")]
    [InlineData("http://bucket.s3.eu-north-1.amazonaws.com/a")]
    [InlineData("https://bucket.s3.eu-central-1.amazonaws.com/a")]
    [InlineData("https://bucket.s3.eu-north-1.amazonaws.com:444/a")]
    public void EcrArtifactDownloadCannotLeaveItsExpectedHttpsRegion(string url) =>
        Assert.Throws<ControlError>(() => ControlAws.ArtifactUrl(url, "eu-north-1"));

    [Fact]
    public void NormalizationPreservesUnknownDurationsAndRedactsSecrets()
    {
        var job = ControlMonitoring.Normalize(new Dictionary<string, DynamoValue> { ["job_id"] = new() { S = "empty" }, ["created_at"] = DynamoValue.Number(1) }, "table", 10);
        Assert.Null(job.RuntimeSeconds);
        var value = ControlMonitoring.Redact("""Bearer tokenvalue {"refreshToken":"private","password":"hidden"} eyJabc.def.ghi AKIAXXXXXXXXXXXXXXXXX sk-1234567890123456""");
        Assert.DoesNotContain("tokenvalue", value);
        Assert.DoesNotContain("private", value);
        Assert.DoesNotContain("hidden", value);
        Assert.DoesNotContain("eyJabc", value);
    }

    [Fact]
    public void ManualRoutesMatchOnlyLiveMethods()
    {
        Assert.True(ControlOpenApi.Matches("GET /v1/requests/{id}", "GET", "/v1/requests/test"));
        Assert.False(ControlOpenApi.Matches("GET /v1/requests/{id}", "POST", "/v1/requests/test"));
        Assert.False(ControlOpenApi.Matches("GET /v1/requests/{id}", "GET", "/v1/requests/a/b"));
    }

    internal static JsonObject Configuration() => JsonNode.Parse("""
        {"account_id":"111111111111","region":"eu-north-1","profile":"fixture","deployment_mode":"operator",
         "context":{"operatorAlignment":"false","openaiSecretArn":"arn:aws:secretsmanager:eu-north-1:111111111111:secret:openai-ABCDEF",
           "googleClientId":"1-abc.apps.googleusercontent.com","googleClientSecretArn":"arn:aws:secretsmanager:eu-north-1:111111111111:secret:google-ABCDEF"}}
        """)!.AsObject();

    [Fact]
    public void SavedSessionsAreRecognisedAndAccessTokensPassThrough()
    {
        var refresh = new string('r', 40);
        Assert.Equal(("6lsol40jf4", "https://fll-operator-1.auth.eu-north-1.amazoncognito.com", refresh),
            ControlHealth.Session($$"""{"client_id":"6lsol40jf4","login_url":"https://fll-operator-1.auth.eu-north-1.amazoncognito.com","refresh_token":"{{refresh}}"}"""));
        Assert.Null(ControlHealth.Session("eyJraWQiOiJ.access.token"));
    }

    [Theory]
    [InlineData("""{"client_id":"abc"}""")]
    [InlineData("""{"client_id":"abc","refresh_token":"rrrrrrrrrrrrrrrrrrrrrrrrrrrrrr"}""")]
    [InlineData("""{"client_id":"a/b","login_url":"https://fll-operator-1.auth.eu-north-1.amazoncognito.com","refresh_token":"rrrrrrrrrrrrrrrrrrrrrrrrrrrrrr"}""")]
    [InlineData("""{"client_id":"abc","login_url":"https://fll-operator-1.auth.eu-north-1.amazoncognito.com","refresh_token":"short"}""")]
    [InlineData("""{"client_id":"abc","login_url":"http://fll.auth.eu-north-1.amazoncognito.com","refresh_token":"rrrrrrrrrrrrrrrrrrrrrrrrrrrrrr"}""")]
    [InlineData("""{"client_id":"abc","login_url":"https://fll-operator-1.auth.eu-north-1.amazoncognito.com/oauth2/token","refresh_token":"rrrrrrrrrrrrrrrrrrrrrrrrrrrrrr"}""")]
    [InlineData("""{"client_id":"abc","login_url":"https://fll-operator-1.auth.eu-north-1.amazoncognito.com","refresh_token":"rrrrrrrrrrrrrrrrrrrrrrrrrrrrrr","extra":1}""")]
    [InlineData("{not json")]
    public void MalformedSessionsAreRejected(string text) =>
        Assert.Throws<ControlError>(() => ControlHealth.Session(text));

    [Fact]
    public void SyncReportsAreReadFromStoredItemsAndTriagedLocally()
    {
        const string id = "0b6f6a1e-3f4c-4f7e-9b2a-6c1d2e3f4a5b";
        var item = new Dictionary<string, DynamoValue>
        {
            ["id"] = new() { S = id }, ["received_at"] = DynamoValue.Number(1000), ["report_json"] = new() { S = """{"kind":"late","book":{"title":"Lalka"}}""" },
        };
        var row = Assert.IsType<SyncReportRow>(ControlSyncReports.Normalize(item));
        Assert.Equal("late", row.Report.GetProperty("kind").GetString());
        Assert.Null(ControlSyncReports.Normalize(new Dictionary<string, DynamoValue>(item) { ["report_json"] = new() { S = "{broken" } }));
        var directory = Directory.CreateTempSubdirectory("sync-triage").FullName;
        try
        {
            var triage = new SyncReportTriage(directory);
            Assert.Empty(triage.Load());
            triage.Save(new JsonObject { ["id"] = id, ["status"] = "fixed", ["note"] = "  Текст главы исправлен  " });
            var mark = triage.Load()[id];
            Assert.Equal(("fixed", "Текст главы исправлен"), (mark.Status, mark.Note));
            var view = new SyncReportsView { Days = 30, Reports = [row], Warnings = [], Complete = true, CheckedAt = "now" }.WithTriage(triage.Load());
            Assert.Equal("fixed", view.Reports[0].Triage?.Status);
            Assert.Throws<ControlError>(() => triage.Save(new JsonObject { ["id"] = id, ["status"] = "done" }));
            Assert.Throws<ControlError>(() => triage.Save(new JsonObject { ["id"] = "../config", ["status"] = "new" }));
            Assert.Throws<ControlError>(() => triage.Save(new JsonObject { ["id"] = id, ["status"] = "new", ["note"] = new string('a', 2001) }));
        }
        finally { Directory.Delete(directory, true); }
    }

    [Fact]
    public void FeedbackIsReadFromStoredItemsAndAnsweredInOneTransaction()
    {
        const string id = "0b6f6a1e-3f4c-4f7e-9b2a-6c1d2e3f4a5b";
        var item = new Dictionary<string, DynamoValue>
        {
            ["owner"] = new() { S = "anna" }, ["id"] = new() { S = id }, ["text"] = new() { S = "Текст" }, ["status"] = new() { S = "pending" },
            ["created_at"] = DynamoValue.Number(1000), ["client"] = new() { M = new() { ["os"] = new() { S = "iOS 26.1" } } },
        };
        var row = Assert.IsType<FeedbackRow>(ControlFeedback.Normalize(item));
        Assert.Equal((true, "Текст", 1000L, "iOS 26.1", null), (row.Pending, row.Text, row.CreatedAt, row.Os, row.Answer));
        Assert.Null(ControlFeedback.Normalize(new Dictionary<string, DynamoValue> { ["owner"] = new() { S = "anna" }, ["id"] = new() { S = "pending" } }));

        var transaction = JsonSerializer.SerializeToNode(ControlFeedback.AnswerTransaction("table", "anna", id, "Ответ", 1500))!.AsArray();
        Assert.Equal("#s = :pending", transaction[0]!["Update"]!["ConditionExpression"]!.ToString());
        Assert.Equal("1500", transaction[0]!["Update"]!["ExpressionAttributeValues"]![":now"]!["N"]!.ToString());
        Assert.Equal("pending", transaction[1]!["Update"]!["Key"]!["id"]!["S"]!.ToString());
        Assert.Equal(id, transaction[1]!["Update"]!["ExpressionAttributeValues"]![":ids"]!["SS"]![0]!.ToString());

        FeedbackAnswer Answer(string text, string message = id) => new() { Owner = "anna", Id = message, Answer = text };
        Assert.Equal("Ответ", Answer("  Ответ\n").Checked());
        Assert.Throws<ControlError>(() => Answer(" ").Checked());
        Assert.Throws<ControlError>(() => Answer(new string('a', 4001)).Checked());
        Assert.Throws<ControlError>(() => Answer("Ответ", "pending").Checked());
    }
}
