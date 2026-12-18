using ForeignLanguageLearner.Release;
using System.Text.Json.Nodes;
using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class IosCiTests : IDisposable
{
    private readonly string root = Directory.CreateTempSubdirectory("ios-ci-").FullName;

    [Fact]
    public void FrozenPlanCoversEveryMethodExactlyOnceAndBalancesUiShards()
    {
        var enumeration = Enumeration(5, 59);
        var plan = IosCi.Plan(enumeration, "commit", "Xcode", true);
        var shards = plan["shards"]!.AsObject();
        Assert.Equal(9, shards.Count);
        Assert.Equal(5, shards["unit"]!.AsArray().Count);
        Assert.Equal(new[] { 7, 7, 7, 7, 7, 8, 8, 8 }, shards.Where(pair => pair.Key.StartsWith("ui-")).Select(pair => pair.Value!.AsArray().Count).Order());
        var assigned = shards.SelectMany(pair => pair.Value!.AsArray()).Select(value => value!.ToString()).ToArray();
        Assert.Equal(64, assigned.Distinct().Count());
        var enabled = enumeration["values"]![0]!["enabledTests"]!.AsArray();
        var reverse = new JsonArray(enabled.Reverse().Select(value => value!.DeepClone()).ToArray());
        enumeration["values"]![0]!["enabledTests"] = reverse;
        Assert.True(JsonNode.DeepEquals(plan, IosCi.Plan(enumeration, "commit", "Xcode", true)));
        Assert.Single(IosCi.Plan(Enumeration(5, 0), "commit", "Xcode", false)["shards"]!.AsObject());
    }

    [Theory]
    [InlineData("error")]
    [InlineData("disabled")]
    [InlineData("missing")]
    [InlineData("duplicate")]
    [InlineData("target")]
    [InlineData("identifier")]
    public void IncompleteDiscoveryFailsClosed(string change)
    {
        var enumeration = change == "missing" ? Enumeration(5, 0) : Enumeration(5, 59);
        var config = enumeration["values"]![0]!.AsObject();
        if (change == "error") enumeration["errors"] = new JsonArray("error");
        if (change == "disabled") config["disabledTests"] = new JsonArray(new JsonObject { ["identifier"] = "disabled" });
        if (change == "duplicate") config["enabledTests"]!.AsArray().Add(config["enabledTests"]![0]!.DeepClone());
        if (change == "target") config["enabledTests"]!.AsArray().Add(new JsonObject { ["identifier"] = "NewTests/Test/testCase" });
        if (change == "identifier") config["enabledTests"]![0]!["identifier"] = "--skip-testing:all";
        Assert.Throws<InvalidDataException>(() => IosCi.Plan(enumeration, "commit", "Xcode", true));
    }

    [Fact]
    public void ProductIdentityAndTargetFilteringAreRequired()
    {
        var plan = IosCi.Plan(Enumeration(5, 59), "commit", "Xcode", true);
        Assert.Equal(8, IosCi.ValidateShard(plan, "ui-1", "commit", "Xcode").Length);
        Assert.Throws<InvalidDataException>(() => IosCi.ValidateShard(plan, "ui-1", "different", "Xcode"));
        Assert.Throws<InvalidDataException>(() => IosCi.ValidateShard(plan, "missing", "commit", "Xcode"));
        Assert.Throws<InvalidDataException>(() => IosCi.ValidateShard(plan, "unit", "commit", "other Xcode"));
        Assert.Throws<InvalidDataException>(() => IosCi.Xctestrun(root));
        File.WriteAllText(Path.Combine(root, "first.xctestrun"), "");
        Assert.EndsWith("first.xctestrun", IosCi.Xctestrun(root));
        File.WriteAllText(Path.Combine(root, "second.xctestrun"), "");
        Assert.Throws<InvalidDataException>(() => IosCi.Xctestrun(root));
        var plist = ApplePlist.Parse("""
            <?xml version="1.0"?><plist><dict><key>TestConfigurations</key><array><dict><key>TestTargets</key><array>
            <dict><key>BlueprintName</key><string>ForeignLanguageLearnerTests</string></dict>
            <dict><key>BlueprintName</key><string>ForeignLanguageLearnerUITests</string></dict>
            </array></dict></array></dict></plist>
            """);
        IosCi.ValidateCompiledTargets(plist);
        plist["TestConfigurations"]![0]!["TestTargets"]!.AsArray().Add(new JsonObject { ["BlueprintName"] = "NewTests" });
        Assert.Throws<InvalidDataException>(() => IosCi.ValidateCompiledTargets(plist));
    }

    [Fact]
    public void DiscoveryOnlyRetriesBootstrapErrorsAndRejectsSelectedDisabledTests()
    {
        var enumeration = Enumeration(5, 0);
        var configuration = enumeration["values"]![0]!.AsObject();
        configuration["disabledTests"] = new JsonArray(new JsonObject { ["identifier"] = IosCi.Ui + "/UITests/testOther" });
        Assert.NotEmpty(IosCi.TargetEnumeration(enumeration, IosCi.Unit)["values"]!.AsArray());
        configuration["disabledTests"]!.AsArray().Add(new JsonObject { ["identifier"] = IosCi.Unit + "/UnitTests/testHidden" });
        Assert.Throws<InvalidDataException>(() => IosCi.TargetEnumeration(enumeration, IosCi.Unit));
        enumeration["errors"] = new JsonArray("Lost connection to testmanagerd");
        Assert.Throws<DiscoveryBootstrapException>(() => IosCi.TargetEnumeration(enumeration, IosCi.Unit));
        enumeration["errors"]!.AsArray().Add("A different error");
        Assert.Throws<InvalidDataException>(() => IosCi.TargetEnumeration(enumeration, IosCi.Unit));
    }

    [Fact]
    public async Task OwnedSimulatorBootsBeforeCompilationAndIsCleanedUp()
    {
        var calls = new List<string>();
        var ci = new IosCi(root, (argv, _, timeout) =>
        {
            var command = string.Join(' ', argv);
            calls.Add(command);
            if (command.Contains("bootstatus")) Assert.Equal(600, timeout);
            return Task.FromResult(new IosCi.CommandResult(0, command.Contains("list devices") ? Devices : command.Contains("simctl create") ? "fresh" : ""));
        }, "");
        await using (var simulator = await ci.Prepare("unit", () => { calls.Add("compile"); return Task.CompletedTask; }))
        {
            Assert.Equal("fresh", simulator.Id);
            calls.Add("tests");
        }
        Assert.True(calls.IndexOf("xcrun simctl boot fresh") < calls.IndexOf("compile"));
        Assert.True(calls.IndexOf("compile") < calls.IndexOf("xcrun simctl bootstatus fresh -b"));
        Assert.Equal("xcrun simctl delete fresh", calls[^1]);
    }

    [Fact]
    public async Task RequestedSimulatorIsNeverDeletedAndReadinessFailureCleansAnOwnedSimulator()
    {
        var calls = new List<string>();
        Task<IosCi.CommandResult> Run(string[] argv, bool capture, int? timeout)
        {
            var command = string.Join(' ', argv);
            calls.Add(command);
            return Task.FromResult(new IosCi.CommandResult(command.Contains("bootstatus") ? 1 : 0,
                command.Contains("list devices") ? Devices : command.Contains("simctl create") ? "fresh" : ""));
        }
        await Assert.ThrowsAsync<IOException>(() => new IosCi(root, Run, "template").Prepare("unit"));
        Assert.DoesNotContain(calls, call => call.Contains("simctl create") || call.Contains("simctl delete"));
        calls.Clear();
        await Assert.ThrowsAsync<IOException>(() => new IosCi(root, Run, "").Prepare("unit"));
        Assert.Contains("xcrun simctl delete fresh", calls);
    }

    [Theory]
    [InlineData("true", "true", "success", "success", true)]
    [InlineData("true", "false", "success", "skipped", true)]
    [InlineData("false", "false", "skipped", "skipped", true)]
    [InlineData("true", "true", "success", "failure", false)]
    [InlineData("false", "true", "skipped", "success", false)]
    public void AggregateGateRequiresEverySelectedJob(string ios, string ui, string build, string shards, bool pass)
    {
        var result = new JsonObject
        {
            ["changes"] = new JsonObject { ["result"] = "success", ["outputs"] = new JsonObject { ["run_ios_tests"] = ios, ["run_ui"] = ui } },
            ["ios-release"] = new JsonObject { ["result"] = "success" },
            ["alignment-backend"] = new JsonObject { ["result"] = "success" },
            ["ios-build"] = new JsonObject { ["result"] = build },
            ["ios-tests"] = new JsonObject { ["result"] = shards },
        };
        if (pass) IosCi.RequireResults(result);
        else Assert.Throws<InvalidDataException>(() => IosCi.RequireResults(result));
        result["alignment-backend"]!["result"] = "failure";
        Assert.Throws<InvalidDataException>(() => IosCi.RequireResults(result));
    }

    [Fact]
    public void SigningProfileMustMatchTeamAndApplicationAndBeAppStoreDistribution()
    {
        var profile = new JsonObject
        {
            ["Entitlements"] = new JsonObject { ["application-identifier"] = "TEAM.app" },
            ["Name"] = "Distribution", ["UUID"] = Guid.NewGuid().ToString(),
        };
        Assert.Equal("Distribution", IosSigning.ValidateProfile(profile, "TEAM", "app").Name);
        Assert.Throws<InvalidDataException>(() => IosSigning.ValidateProfile(profile, "OTHER", "app"));
        profile["ProvisionedDevices"] = new JsonArray("test-device");
        Assert.Throws<InvalidDataException>(() => IosSigning.ValidateProfile(profile, "TEAM", "app"));
        profile.Remove("ProvisionedDevices");
        profile["Name"] = "name\nOTHER_ENV=value";
        Assert.Throws<InvalidDataException>(() => IosSigning.ValidateProfile(profile, "TEAM", "app"));
    }

    private const string Devices = """{"devices":{"com.apple.CoreSimulator.SimRuntime.iOS-26-6":[{"name":"iPhone","udid":"template","deviceTypeIdentifier":"iphone-type","state":"Shutdown"}]}}""";

    private static JsonObject Enumeration(int units, int ui)
    {
        var ids = Enumerable.Range(0, units).Select(index => $"{IosCi.Unit}/UnitTests/testCase{index}()")
            .Concat(Enumerable.Range(0, ui).Select(index => $"{IosCi.Ui}/ReaderTests/testCase{index}()"));
        return new JsonObject
        {
            ["errors"] = new JsonArray(), ["values"] = new JsonArray(new JsonObject { ["disabledTests"] = new JsonArray(),
                ["enabledTests"] = new JsonArray(ids.Select(id => (JsonNode)new JsonObject { ["identifier"] = id }).ToArray()) }),
        };
    }

    public void Dispose() => Directory.Delete(root, true);
}
