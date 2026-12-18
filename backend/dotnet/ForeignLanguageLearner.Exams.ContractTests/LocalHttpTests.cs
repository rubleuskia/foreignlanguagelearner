using ForeignLanguageLearner.Exams.Admin;
using ForeignLanguageLearner.Exams.Packages;
using System.Diagnostics;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Xunit;

public sealed class LocalHttpTests
{
    [Fact]
    public async Task ActualPilotHostAuthenticatesImportsAndStreamsOnlyPublicAssets()
    {
        var root = Directory.CreateTempSubdirectory("exam-http-").FullName;
        try
        {
            var package = ImportPackage.Load(Path.Combine(AppContext.BaseDirectory, "Fixtures", "package"));
            var start = new ProcessStartInfo(Environment.GetEnvironmentVariable("DOTNET_HOST_PATH") ?? "dotnet")
            {
                RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false,
            };
            foreach (var argument in new[]
            {
                "exec", "--runtimeconfig", Path.Combine(AppContext.BaseDirectory, "ForeignLanguageLearner.Exams.ContractTests.runtimeconfig.json"),
                "--depsfile", Path.Combine(AppContext.BaseDirectory, "ForeignLanguageLearner.Exams.ContractTests.deps.json"),
                typeof(LocalExamStore).Assembly.Location, "local", "--storage-root", root, "serve", "--port", "0",
            }) start.ArgumentList.Add(argument);
            using var host = Process.Start(start) ?? throw new InvalidOperationException("Could not start local exam host");
            var error = host.StandardError.ReadToEndAsync();
            try
            {
                using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));
                var line = await host.StandardOutput.ReadLineAsync(timeout.Token);
                Assert.True(line?.StartsWith("Exam API: ", StringComparison.Ordinal) == true, host.HasExited ? await error : line);
                var address = line!["Exam API: ".Length..].Split(';')[0];
                using var client = new HttpClient { BaseAddress = new Uri(address) };
                Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync("/v1/exams", timeout.Token)).StatusCode);
                client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", File.ReadAllText(Path.Combine(root, ".local-api-token")).Trim());
                if (!OperatingSystem.IsWindows())
                    Assert.Equal(UnixFileMode.UserRead | UnixFileMode.UserWrite, File.GetUnixFileMode(Path.Combine(root, ".local-api-token")));
                client.DefaultRequestHeaders.Add("Origin", "https://example.test");
                Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync("/v1/exams", timeout.Token)).StatusCode);
                client.DefaultRequestHeaders.Remove("Origin");
                var preview = await client.PostAsJsonAsync("/v1/exam-imports/dry-run", new { package_dir = package.Root }, timeout.Token);
                preview.EnsureSuccessStatusCode();
                var prepared = JsonNode.Parse(await preview.Content.ReadAsStringAsync(timeout.Token));
                var commit = await client.PostAsJsonAsync($"/v1/exam-imports/{prepared!["import_id"]}/commit",
                    new { transaction_id = Guid.NewGuid(), expected_manifest_digest = package.ManifestDigest }, timeout.Token);
                commit.EnsureSuccessStatusCode();
                var exam = JsonNode.Parse(await client.GetStringAsync($"/v1/exams/{package.ExamId}", timeout.Token));
                Assert.Equal(2, exam!["exam"]!["sources"]!.AsArray().Count);
                var prefix = $"/v1/exams/{package.ExamId}/revisions/{package.Revision}/sources/";
                Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync(prefix + "keys/content", timeout.Token)).StatusCode);
                using var range = new HttpRequestMessage(HttpMethod.Get, prefix + "audio/content");
                range.Headers.Range = new RangeHeaderValue(0, 7);
                using var partial = await client.SendAsync(range, timeout.Token);
                Assert.Equal(HttpStatusCode.PartialContent, partial.StatusCode);
                Assert.Equal("Isolated", await partial.Content.ReadAsStringAsync(timeout.Token));
                Assert.NotNull(partial.Content.Headers.ContentRange);
                var create = await client.PostAsJsonAsync("/v1/exam-attempts", new
                {
                    attempt_id = Guid.NewGuid(), exam_id = package.ExamId, revision = package.Revision, device_id = "device-a",
                    mode = "training", section_ids = new[] { "reading" },
                }, timeout.Token);
                create.EnsureSuccessStatusCode();
                Assert.Contains("active_device_id", await create.Content.ReadAsStringAsync(timeout.Token));
            }
            finally
            {
                if (!host.HasExited) host.Kill(entireProcessTree: true);
                await host.WaitForExitAsync();
            }
        }
        finally { Directory.Delete(root, true); }
    }
}
