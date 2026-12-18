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
        Assert.Equal(9, routes.Length);
        Assert.All(routes, route =>
        {
            Assert.Equal("JWT", route["AuthorizationType"]!.GetValue<string>());
            Assert.NotNull(route["AuthorizerId"]);
        });

        var pool = Assert.Single(OfType(resources, "AWS::Cognito::UserPool"));
        Assert.False(pool["AdminCreateUserConfig"]!["AllowAdminCreateUserOnly"]!.GetValue<bool>());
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
        foreach (var name in new[] { "EXAMS_TABLE", "EXAMS_BUCKET", "EXAMS_JWT_ISSUER", "EXAMS_JWT_CLIENT_ID" })
            Assert.True(variables.ContainsKey(name), $"Missing handler variable {name}");

        var configuration = Assert.Single(OfType(resources, "AWS::CloudFront::Distribution"))["DistributionConfig"]!;
        Assert.Equal("index.html", configuration["DefaultRootObject"]!.GetValue<string>());
        Assert.NotNull(configuration["Origins"]![0]!["OriginAccessControlId"]);
        Assert.All(OfType(resources, "AWS::S3::Bucket"), bucket =>
            Assert.True(bucket["PublicAccessBlockConfiguration"]!["BlockPublicPolicy"]!.GetValue<bool>()));
    }

    [Fact]
    public void OtherRegionsAreRejected() => Assert.Contains("eu-north-1", Assert.Throws<ArgumentException>(() => NewStack("us-east-1")).Message);

    private ExamWebStack NewStack(string region)
    {
        var asset = Directory.CreateDirectory(Path.Combine(scratch.FullName, "asset"));
        File.WriteAllText(Path.Combine(asset.FullName, "index.html"), "synthetic deployment asset");
        var app = new App(new AppProps { Outdir = Path.Combine(scratch.FullName, "assembly") });
        return new ExamWebStack(app, "ForeignLanguageLearnerExamWebTest", new StackProps
        {
            Env = new Amazon.CDK.Environment { Account = "123456789012", Region = region },
        }, Code.FromAsset(asset.FullName), "fll-exam-test-example", asset.FullName);
    }

    private static IEnumerable<JsonObject> OfType(JsonObject resources, string type) => resources
        .Where(resource => resource.Value?["Type"]?.ToString() == type)
        .Select(resource => resource.Value!["Properties"]!.AsObject());

    public void Dispose() => scratch.Delete(recursive: true);
}
