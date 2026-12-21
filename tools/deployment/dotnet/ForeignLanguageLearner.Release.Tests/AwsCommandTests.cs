using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class AwsCommandTests
{
    [Fact]
    public async Task ParallelCommandsResolveTheProfileOnceAndRunWithItsCredentials()
    {
        if (OperatingSystem.IsWindows()) return;
        var area = Directory.CreateTempSubdirectory("fll-aws-command-");
        try
        {
            var log = Path.Combine(area.FullName, "calls.log");
            var cli = Path.Combine(area.FullName, "aws");
            var expires = DateTimeOffset.UtcNow.AddMinutes(15).ToString("yyyy-MM-ddTHH:mm:ssZ");
            await File.WriteAllTextAsync(cli, $$"""
                #!/bin/sh
                if [ "$1" = "configure" ]; then
                  echo "export $AWS_PROFILE" >> '{{log}}'
                  sleep 0.3
                  echo '{"Version":1,"AccessKeyId":"AKIATEST","SecretAccessKey":"secret","SessionToken":"token","Expiration":"{{expires}}"}'
                  exit 0
                fi
                echo "run ${AWS_PROFILE:-none} $AWS_ACCESS_KEY_ID $*" >> '{{log}}'
                echo '{"Account":"123456789012"}'
                """);
            File.SetUnixFileMode(cli, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
            var profile = "test-" + Guid.NewGuid().ToString("N");
            var aws = new AwsCommand(area.FullName, profile, fast: true, executable: cli);

            await Task.WhenAll(Enumerable.Range(0, 8).Select(_ => aws.Project("123456789012")));
            await new AwsCommand(area.FullName, profile, executable: cli).Project("123456789012");

            var lines = await File.ReadAllLinesAsync(log);
            Assert.Equal([$"export {profile}"], lines.Where(line => line.StartsWith("export ", StringComparison.Ordinal)));
            var runs = lines.Where(line => line.StartsWith("run ", StringComparison.Ordinal)).ToArray();
            Assert.Equal(9, runs.Length);
            Assert.All(runs, line =>
            {
                Assert.StartsWith("run none AKIATEST --region eu-north-1 ", line);
                Assert.DoesNotContain("--profile", line);
            });
        }
        finally { area.Delete(recursive: true); }
    }

    [Fact]
    public void CredentialsWithoutExpiryAreReusedForAFixedTime()
    {
        var now = DateTimeOffset.Parse("2026-12-21T19:00:00Z");
        var bounded = AwsCommand.Parse("""{"Version":1,"AccessKeyId":"A","SecretAccessKey":"S","SessionToken":"T","Expiration":"2026-12-21T19:15:00+00:00"}""", now);
        var unbounded = AwsCommand.Parse("""{"Version":1,"AccessKeyId":"A","SecretAccessKey":"S"}""", now);

        Assert.Equal(now.AddMinutes(15), bounded.Expires);
        Assert.Equal("T", bounded.SessionToken);
        Assert.Equal(now.AddMinutes(10), unbounded.Expires);
        Assert.Null(unbounded.SessionToken);
        Assert.Throws<System.Text.Json.JsonException>(() => AwsCommand.Parse("""{"Version":1}""", now));
    }
}
