using System.Diagnostics;
using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Xunit;

namespace ForeignLanguageLearner.CloudControl.Tests;

public sealed class ControlHostTests
{
    [Fact]
    public async Task LoopbackPanelRequiresTokenAndOriginAndReadsOnlyMockedResources()
    {
        var area = Directory.CreateTempSubdirectory("control-host-");
        try
        {
            var commands = area.CreateSubdirectory("bin");
            var aws = Path.Combine(commands.FullName, "aws");
            await File.WriteAllTextAsync(aws, """
                #!/bin/sh
                case "$*" in
                  *"sts get-caller-identity"*) printf '%s\n' '{"Account":"111111111111"}';;
                  *"cloudformation describe-stacks --stack-name ForeignLanguageLearnerOperator-prod"*) printf '%s\n' '{"Stacks":[{"StackId":"fixture","StackStatus":"CREATE_COMPLETE","CreationTime":"2026-11-15T00:00:00Z","Outputs":[{"OutputKey":"ApiUrl","OutputValue":"https://fixture.execute-api.eu-north-1.amazonaws.com"},{"OutputKey":"BookLibraryBucket","OutputValue":"fixture-bucket"}]}]}';;
                  *"cloudformation describe-stacks"*) printf '%s\n' 'An error occurred (ValidationError): Stack does not exist' >&2; exit 255;;
                  *"cloudformation get-template"*) printf '%s\n' '{"TemplateBody":{"Resources":{}}}';;
                  *"cloudformation list-stack-resources"*) printf '%s\n' '{"StackResourceSummaries":[{"ResourceType":"AWS::S3::Bucket","PhysicalResourceId":"fixture-bucket","LogicalResourceId":"Bucket"},{"ResourceType":"AWS::ApiGatewayV2::Api","PhysicalResourceId":"fixture-api","LogicalResourceId":"Api"}]}';;
                  *"s3api list-objects-v2"*) printf '%s\n' '{"Contents":[{"Key":"books/fixture.zip","Size":42,"LastModified":"2026-11-15T00:00:00Z"}]}';;
                  "configure export-credentials --profile fixture --format process") printf '%s\n' '{"Version":1,"AccessKeyId":"AKIAFIXTURE","SecretAccessKey":"fixture"}';;
                  "configure get "*) exit 1;;
                  "login --profile fixture --region eu-north-1") printf '%s\n' 'Open https://eu-north-1.signin.aws.amazon.com/v1/authorize?state=fixture to sign in';;
                  *"apigatewayv2 get-routes"*) printf '%s\n' '{"Items":[{"RouteKey":"GET /v1/me","AuthorizationType":"JWT"}]}';;
                  *) exit 20;;
                esac
                """);
            if (!OperatingSystem.IsWindows()) File.SetUnixFileMode(aws, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
            var project = typeof(ControlConfig).Assembly.Location;
            var root = FindRoot();
            var start = new ProcessStartInfo(Environment.GetEnvironmentVariable("DOTNET_HOST_PATH") ?? "dotnet")
            {
                WorkingDirectory = root, RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false,
            };
            foreach (var argument in new[]
            {
                "exec", "--runtimeconfig", Path.Combine(AppContext.BaseDirectory, "ForeignLanguageLearner.CloudControl.Tests.runtimeconfig.json"),
                "--depsfile", Path.Combine(AppContext.BaseDirectory, "ForeignLanguageLearner.CloudControl.Tests.deps.json"),
                project, "--directory", area.CreateSubdirectory("state").FullName, "--port", "0",
            }) start.ArgumentList.Add(argument);
            start.Environment["PATH"] = commands.FullName + Path.PathSeparator + Environment.GetEnvironmentVariable("PATH");
            using var host = Process.Start(start) ?? throw new InvalidOperationException("Could not start control panel");
            var error = host.StandardError.ReadToEndAsync();
            try
            {
                using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
                string? address = null;
                while (await host.StandardOutput.ReadLineAsync(deadline.Token) is { } line)
                    if (line.StartsWith("Панель управления: ", StringComparison.Ordinal))
                    {
                        address = line["Панель управления: ".Length..];
                        break;
                    }
                Assert.True(address is not null, host.HasExited ? await error : "Control panel did not emit a loopback address");
                using var client = new HttpClient { BaseAddress = new Uri(address!), Timeout = TimeSpan.FromSeconds(20) };
                var html = await client.GetStringAsync("/");
                var token = Regex.Match(html, """name="control-token" content="([^"]+)""" + "\"").Groups[1].Value;
                Assert.NotEmpty(token);
                using var noCsrf = new HttpRequestMessage(HttpMethod.Post, "/api/config") { Content = JsonContent.Create(ControlTests.Configuration()) };
                noCsrf.Headers.Add("Origin", address);
                Assert.Equal(HttpStatusCode.Forbidden, (await client.SendAsync(noCsrf)).StatusCode);
                using var wrongHost = new HttpRequestMessage(HttpMethod.Get, "/");
                wrongHost.Headers.Host = "evil.test";
                Assert.Equal(HttpStatusCode.Forbidden, (await client.SendAsync(wrongHost)).StatusCode);
                using var save = new HttpRequestMessage(HttpMethod.Post, "/api/config") { Content = JsonContent.Create(ControlTests.Configuration()) };
                save.Headers.Add("Origin", address);
                save.Headers.Add("X-Control-Token", token);
                Assert.Equal(HttpStatusCode.OK, (await client.SendAsync(save)).StatusCode);
                var status = JsonNode.Parse(await client.GetStringAsync("/api/status"));
                Assert.Equal("CREATE_COMPLETE", status!["stacks"]![0]!["status"]!.ToString());
                Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync("/api/storage")).StatusCode);
                client.DefaultRequestHeaders.Add("X-Control-Token", token);
                var storage = JsonNode.Parse(await client.GetStringAsync("/api/storage"));
                Assert.Equal(42, storage!["files"]![0]!["bytes"]!.GetValue<int>());
                var api = JsonNode.Parse(await client.GetStringAsync("/api/openapi"));
                Assert.NotNull(api!["paths"]!["/v1/me"]);
                using var login = new HttpRequestMessage(HttpMethod.Post, "/api/aws-login") { Content = JsonContent.Create(new JsonObject()) };
                login.Headers.Add("Origin", address);
                Assert.Equal(HttpStatusCode.Accepted, (await client.SendAsync(login)).StatusCode);
                JsonNode? signIn = null;
                for (var attempt = 0; attempt < 100 && signIn?["state"]?.ToString() is null or "running"; attempt++)
                {
                    await Task.Delay(100);
                    signIn = JsonNode.Parse(await client.GetStringAsync("/api/aws-login"));
                }
                Assert.Equal("passed", signIn!["state"]!.ToString());
                Assert.Equal("https://eu-north-1.signin.aws.amazon.com/v1/authorize?state=fixture", signIn["url"]!.ToString());
            }
            finally
            {
                if (!host.HasExited) host.Kill(entireProcessTree: true);
                await host.WaitForExitAsync();
            }
        }
        finally { area.Delete(recursive: true); }
    }

    private static string FindRoot()
    {
        for (DirectoryInfo? directory = new(AppContext.BaseDirectory); directory is not null; directory = directory.Parent)
            if (File.Exists(Path.Combine(directory.FullName, "ForeignLanguageLearner.sln"))) return directory.FullName;
        throw new InvalidOperationException("Repository root not found");
    }
}
