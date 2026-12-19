using System.Text.Json;
using System.Text.Json.Nodes;
using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class CloudReleasesTests
{
    private const string Sha = "0123456789abcdef0123456789abcdef01234567";
    private const string Url = "https://github.com/rubleuskia/foreignlanguagelearner/actions/runs/456";
    private const string Tag = "v12.3.4-backend.123";

    [Theory]
    [InlineData("--all")]
    [InlineData("v0.0.1-backend.01")]
    [InlineData("v01.0.1-backend.1")]
    [InlineData("v0.0.1-backend.1+build")]
    [InlineData("v0.0.1-backend.1٣")]
    [InlineData("v0.0.1-backend.1\n")]
    [InlineData(null)]
    public void AmbiguousAndUnsafeTagsAreRejected(string? name) => Assert.Null(CloudReleases.Parse(name));

    [Fact]
    public async Task VerifiedListPreservesHistoricalTagsAndFiltersIncorrectAnnotations()
    {
        var old = $"backend-122-{Sha[..12]}";
        var releases = new CloudReleases(".", (command, args) => Task.FromResult(args switch
        {
            ["for-each-ref", "--sort=-creatordate", ..] => $"{Tag}|tag|{Sha}|today\n{old}|tag|{Sha}|yesterday\nv12.3.4-backend.127|tag|{Sha}|today\nv12.3.4-backend.124|commit|{Sha}|today",
            ["for-each-ref", "--format=%(contents)", "refs/tags/" + Tag] => Metadata().ToJsonString(),
            ["for-each-ref", "--format=%(contents)", ..] => new JsonObject { ["schema_version"] = true }.ToJsonString(),
            ["show", ..] => "12.3.4",
            ["ls-tree", ..] => "infra/dotnet/ForeignLanguageLearner.Infrastructure/OperatorStack.cs",
            _ => throw new InvalidOperationException(command),
        }));
        var list = await releases.List();
        Assert.Equal(new[] { Tag, old }, list.Select(row => row.Tag));
        Assert.All(list, row => Assert.True(row.OperatorSupported));
        // `cloud-releases list` prints this JSON; Cloud Control and operators read it.
        Assert.Equal(
            $$"""[{"tag":"{{Tag}}","sha":"{{Sha}}","created_at":"today","version":"12.3.4","legacy":false,"operator_supported":true},""" +
            $$"""{"tag":"{{old}}","sha":"{{Sha}}","created_at":"yesterday","version":null,"legacy":true,"operator_supported":true}]""",
            JsonSerializer.Serialize(list));
    }

    [Fact]
    public async Task VerifyRequiresOriginAncestryAndMatchingSuccessfulPush()
    {
        var history = new List<string[]>();
        var ci = new JsonObject
        {
            ["run_number"] = 123, ["head_sha"] = Sha, ["head_branch"] = "main", ["event"] = "push", ["conclusion"] = "success", ["html_url"] = Url,
        };
        var releases = new CloudReleases(".", (command, args) =>
        {
            history.Add([command, .. args]);
            return Task.FromResult((command, args) switch
            {
                ("git", ["remote", "get-url", "origin"]) => "https://github.com/rubleuskia/foreignlanguagelearner.git",
                ("git", ["fetch", ..]) => "",
                ("git", ["for-each-ref", "--sort=-creatordate", ..]) => "",
                ("git", ["cat-file", ..]) => "tag",
                ("git", ["rev-parse", ..]) => Sha,
                ("git", ["for-each-ref", "--format=%(contents)", ..]) => Metadata().ToJsonString(),
                ("git", ["show", ..]) => "12.3.4",
                ("git", ["merge-base", "--is-ancestor", Sha, "origin/main"]) => "",
                ("gh", ["api", ..]) => new JsonObject { ["workflow_runs"] = new JsonArray(ci.DeepClone()) }.ToJsonString(),
                _ => throw new InvalidOperationException("Unexpected command"),
            });
        });
        var verified = await releases.Verify(Tag);
        Assert.Equal(Sha, verified.Sha);
        Assert.Equal($$"""{"tag":"{{Tag}}","sha":"{{Sha}}","ci_url":"{{Url}}"}""", JsonSerializer.Serialize(verified));
        Assert.Contains(history, args => args is ["git", "fetch", "--no-tags", "origin", ..]);
        Assert.Contains(history, args => args is ["git", "merge-base", "--is-ancestor", Sha, "origin/main"]);
        ci["html_url"] = Url + "7";
        await Assert.ThrowsAsync<InvalidOperationException>(async () => await releases.Verify(Tag));
        ci["html_url"] = Url;
        ci["conclusion"] = "failure";
        await Assert.ThrowsAsync<InvalidOperationException>(async () => await releases.Verify(Tag));
    }

    private static JsonObject Metadata() => JsonSerializer.SerializeToNode(new
    {
        schema_version = 1, version = "12.3.4", commit = Sha, ci_run_number = 123, ci_url = Url,
    })!.AsObject();
}
