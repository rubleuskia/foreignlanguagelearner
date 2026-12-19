using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon.CDK;
using Amazon.CDK.Assertions;
using Amazon.CDK.AWS.Lambda;
using Xunit;

namespace ForeignLanguageLearner.Infrastructure.Tests;

public sealed class ExamWebStackTests : IDisposable
{
    private readonly DirectoryInfo scratch = Directory.CreateTempSubdirectory("fll-exam-cdk-test-");

    [Fact]
    public void ExamWebsiteSynthesizesWithPrivateStorageAndAuthenticatedRoutes()
    {
        var stack = NewStack("eu-north-1");
        var template = Template.FromStack(stack);
        var json = JsonSerializer.SerializeToNode(template.ToJSON())!.AsObject();
        var resources = json["Resources"]!.AsObject();
        var routes = OfType(resources, "AWS::ApiGatewayV2::Route").ToArray();
        Assert.Equal(ExamWebStack.Routes.Length + ExamWebStack.AdminRoutes.Length, routes.Length);
        Assert.All(routes, route =>
        {
            Assert.Equal("JWT", route["AuthorizationType"]!.GetValue<string>());
            Assert.NotNull(route["AuthorizerId"]);
        });

        var pool = Assert.Single(OfType(resources, "AWS::Cognito::UserPool"));
        Assert.True(pool["AdminCreateUserConfig"]!["AllowAdminCreateUserOnly"]!.GetValue<bool>());
        Assert.Equal("email", pool["AutoVerifiedAttributes"]![0]!.GetValue<string>());
        Assert.Equal("ACTIVE", pool["DeletionProtection"]!.GetValue<string>());

        var client = Assert.Single(OfType(resources, "AWS::Cognito::UserPoolClient"));
        Assert.False(client["GenerateSecret"]!.GetValue<bool>());
        Assert.Equal(new[] { "code" }, client["AllowedOAuthFlows"]!.Deserialize<string[]>());
        Assert.Contains("openid", client["AllowedOAuthScopes"]!.Deserialize<string[]>()!);
        Assert.Contains("email", client["AllowedOAuthScopes"]!.Deserialize<string[]>()!);

        var handler = Assert.Single(OfType(resources, "AWS::Lambda::Function"), function => function["Runtime"]?.ToString() == "provided.al2023");
        Assert.Equal(5, handler["ReservedConcurrentExecutions"]!.GetValue<int>());
        var variables = handler["Environment"]!["Variables"]!.AsObject();
        foreach (var name in new[] { "EXAMS_TABLE", "EXAMS_BUCKET", "EXAMS_JWT_ISSUER", "EXAMS_JWT_CLIENT_ID", "EXAMS_ADMIN_GROUP" })
            Assert.True(variables.ContainsKey(name), $"Missing handler variable {name}");
        Assert.Equal("exam-admins", variables["EXAMS_ADMIN_GROUP"]!.GetValue<string>());

        var configuration = Assert.Single(OfType(resources, "AWS::CloudFront::Distribution"))["DistributionConfig"]!;
        Assert.Equal("index.html", configuration["DefaultRootObject"]!.GetValue<string>());
        Assert.NotNull(configuration["Origins"]![0]!["OriginAccessControlId"]);
        Assert.All(OfType(resources, "AWS::S3::Bucket"), bucket =>
            Assert.True(bucket["PublicAccessBlockConfiguration"]!["BlockPublicPolicy"]!.GetValue<bool>()));
    }

    [Fact]
    public void AdminRoutesShareTheJwtAuthorizerAndLambda()
    {
        var resources = Resources(NewStack("eu-north-1"));
        var routes = OfType(resources, "AWS::ApiGatewayV2::Route").ToArray();
        Assert.Equal(20, ExamWebStack.AdminRoutes.Length);
        foreach (var (method, path) in ExamWebStack.AdminRoutes)
        {
            var route = Assert.Single(routes, route => route["RouteKey"]!.GetValue<string>() == $"{method} {path}");
            Assert.Equal("JWT", route["AuthorizationType"]!.GetValue<string>());
            Assert.NotNull(route["AuthorizerId"]);
        }
        Assert.Single(OfType(resources, "AWS::ApiGatewayV2::Authorizer"));
        Assert.Single(OfType(resources, "AWS::ApiGatewayV2::Integration"));
        Assert.Single(routes.Select(route => route["Target"]!.ToJsonString()).Distinct());

        var cors = Assert.Single(OfType(resources, "AWS::ApiGatewayV2::Api"))["CorsConfiguration"]!;
        var methods = cors["AllowMethods"]!.Deserialize<string[]>()!;
        foreach (var method in new[] { "GET", "POST", "PUT", "PATCH", "DELETE" }) Assert.Contains(method, methods);
        Assert.Single(cors["AllowOrigins"]!.AsArray());
    }

    [Fact]
    public void AdminGroupExistsWithoutUsersAndAdminRedirectIsAllowed()
    {
        var resources = Resources(NewStack("eu-north-1"));
        var group = Assert.Single(OfType(resources, "AWS::Cognito::UserPoolGroup"));
        Assert.Equal("exam-admins", group["GroupName"]!.GetValue<string>());
        Assert.Empty(OfType(resources, "AWS::Cognito::UserPoolUser"));
        Assert.Empty(OfType(resources, "AWS::Cognito::UserPoolUserToGroupAttachment"));

        var client = Assert.Single(OfType(resources, "AWS::Cognito::UserPoolClient"));
        foreach (var property in new[] { "CallbackURLs", "LogoutURLs" })
        {
            var urls = client[property]!.AsArray().Select(url => url!.ToJsonString()).ToArray();
            Assert.Equal(2, urls.Length);
            Assert.Contains(urls, url => url.Contains("/admin/", StringComparison.Ordinal));
        }
    }

    [Fact]
    public void AdminUiIsServedPrivatelyUnderAdminPath()
    {
        var resources = Resources(NewStack("eu-north-1"));
        var configuration = Assert.Single(OfType(resources, "AWS::CloudFront::Distribution"))["DistributionConfig"]!;
        Assert.Null(configuration["DefaultCacheBehavior"]!["LambdaFunctionAssociations"]);
        var admin = Assert.Single(configuration["CacheBehaviors"]!.AsArray())!;
        Assert.Equal("/admin/*", admin["PathPattern"]!.GetValue<string>());
        Assert.Null(admin["LambdaFunctionAssociations"]);
        Assert.Equal("4135ea2d-6df8-44a3-9df3-4b5a84be39ad", admin["CachePolicyId"]!.GetValue<string>()); // CachingDisabled
        Assert.Equal(configuration["Origins"]![0]!["Id"]!.ToJsonString(), admin["TargetOriginId"]!.ToJsonString());
        var association = Assert.Single(admin["FunctionAssociations"]!.AsArray())!;
        Assert.Equal("viewer-request", association["EventType"]!.GetValue<string>());

        var function = Assert.Single(OfType(resources, "AWS::CloudFront::Function"));
        Assert.Equal("cloudfront-js-2.0", function["FunctionConfig"]!["Runtime"]!.GetValue<string>());
        Assert.Contains("/admin/index.html", function["FunctionCode"]!.GetValue<string>());

        var policyRef = configuration["DefaultCacheBehavior"]!["ResponseHeadersPolicyId"]!.ToJsonString();
        Assert.Equal(policyRef, admin["ResponseHeadersPolicyId"]!.ToJsonString());
        var headers = Assert.Single(OfType(resources, "AWS::CloudFront::ResponseHeadersPolicy"))["ResponseHeadersPolicyConfig"]!;
        var robots = Assert.Single(headers["CustomHeadersConfig"]!["Items"]!.AsArray())!;
        Assert.Equal("X-Robots-Tag", robots["Header"]!.GetValue<string>());
        Assert.Equal("noindex, nofollow", robots["Value"]!.GetValue<string>());
        var security = headers["SecurityHeadersConfig"]!;
        foreach (var header in new[] { "ContentTypeOptions", "FrameOptions", "ReferrerPolicy", "StrictTransportSecurity", "XSSProtection" })
            Assert.NotNull(security[header]);

        var deployments = resources
            .Where(resource => resource.Value?["Type"]?.ToString() == "Custom::CDKBucketDeployment")
            .Select(resource => resource.Value!["Properties"]!.AsObject()).ToArray();
        Assert.Equal(3, deployments.Length);
        var prefixes = deployments.Select(deployment => deployment["DestinationBucketKeyPrefix"]?.GetValue<string>() ?? "").ToArray();
        Assert.Contains("", prefixes);
        Assert.Contains("admin/", prefixes);
        Assert.Contains("shared/", prefixes);
        var adminDeployment = deployments.Single(deployment => deployment["DestinationBucketKeyPrefix"]?.GetValue<string>() == "admin/");
        Assert.Contains("/admin/", adminDeployment.ToJsonString());
        Assert.Equal(2, adminDeployment["SourceObjectKeys"]!.AsArray().Count);
    }

    [Fact]
    public void AdminStorageIsRecoverableAndLambdaCanPublishRevisions()
    {
        var resources = Resources(NewStack("eu-north-1"));
        var table = Assert.Single(OfType(resources, "AWS::DynamoDB::Table"));
        Assert.True(table["PointInTimeRecoverySpecification"]!["PointInTimeRecoveryEnabled"]!.GetValue<bool>());
        var packages = Assert.Single(OfType(resources, "AWS::S3::Bucket"), bucket => bucket["VersioningConfiguration"] is not null);
        Assert.Equal("Enabled", packages["VersioningConfiguration"]!["Status"]!.GetValue<string>());

        var handler = Assert.Single(OfType(resources, "AWS::Lambda::Function"), function => function["Runtime"]?.ToString() == "provided.al2023");
        Assert.Equal(1024, handler["MemorySize"]!.GetValue<int>());
        Assert.Null(handler["EphemeralStorage"]);
        Assert.InRange(handler["Timeout"]!.GetValue<int>(), 1, 29);

        var statements = OfType(resources, "AWS::IAM::Policy")
            .SelectMany(policy => policy["PolicyDocument"]!["Statement"]!.AsArray()).Select(statement => statement!.AsObject()).ToArray();
        var writes = Assert.Single(statements, statement =>
            Actions(statement).SequenceEqual(new[] { "s3:GetObject", "s3:GetObjectVersion", "s3:PutObject" }));
        var resourcesText = writes["Resource"]!.ToJsonString();
        Assert.Contains("/exams/*", resourcesText);
        Assert.DoesNotContain("/admin/*", resourcesText);
        Assert.Contains(statements, statement => Actions(statement).SequenceEqual(new[] { "s3:ListBucket" }));
    }

    [Fact]
    public void EverythingStaysInStockholmWithoutLambdaAtEdge()
    {
        var stack = NewStack("eu-north-1");
        Assert.Equal("eu-north-1", stack.Region);
        var text = JsonSerializer.Serialize(Template.FromStack(stack).ToJSON());
        Assert.DoesNotContain("us-east-1", text);
        Assert.DoesNotContain("LambdaFunctionAssociations", text);
        Assert.DoesNotContain("edgelambda", text);
        Assert.DoesNotContain("AWS::Lambda::Version", text);
    }

    [Fact]
    public void OtherRegionsAreRejected() => Assert.Contains("eu-north-1", Assert.Throws<ArgumentException>(() => NewStack("us-east-1")).Message);

    private ExamWebStack NewStack(string region)
    {
        var asset = Directory.CreateDirectory(Path.Combine(scratch.FullName, "asset"));
        File.WriteAllText(Path.Combine(asset.FullName, "index.html"), "synthetic deployment asset");
        var web = Directory.CreateDirectory(Path.Combine(scratch.FullName, "web"));
        foreach (var site in new[] { "exams", "admin", "shared" })
            File.WriteAllText(Path.Combine(Directory.CreateDirectory(Path.Combine(web.FullName, site)).FullName, "site.mjs"), site);
        var app = new App(new AppProps { Outdir = Path.Combine(scratch.FullName, "assembly") });
        return new ExamWebStack(app, "ForeignLanguageLearnerExamWebTest", new StackProps
        {
            Env = new Amazon.CDK.Environment { Account = "123456789012", Region = region },
        }, Code.FromAsset(asset.FullName), "fll-exam-test-example", web.FullName);
    }

    private static JsonObject Resources(ExamWebStack stack) =>
        JsonSerializer.SerializeToNode(Template.FromStack(stack).ToJSON())!.AsObject()["Resources"]!.AsObject();

    private static string[] Actions(JsonObject statement) => statement["Action"] switch
    {
        JsonArray actions => actions.Select(action => action!.GetValue<string>()).ToArray(),
        JsonNode action => [action.GetValue<string>()],
        _ => [],
    };

    private static IEnumerable<JsonObject> OfType(JsonObject resources, string type) => resources
        .Where(resource => resource.Value?["Type"]?.ToString() == type)
        .Select(resource => resource.Value!["Properties"]!.AsObject());

    public void Dispose() => scratch.Delete(recursive: true);
}
