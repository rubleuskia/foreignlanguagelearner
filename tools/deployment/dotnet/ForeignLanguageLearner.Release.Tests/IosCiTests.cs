using ForeignLanguageLearner.Release;
using System.Text.Json;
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
        var plan = IosCi.Plan(Typed(enumeration), "commit", "Xcode", true);
        var shards = plan.Shards!;
        Assert.Equal(13, shards.Count);
        Assert.Equal(5, shards["unit"].Count);
        Assert.Equal(new[] { 4, 5, 5, 5, 5, 5, 5, 5, 5, 5, 5, 5 }, shards.Where(pair => pair.Key.StartsWith("ui-")).Select(pair => pair.Value.Count).Order());
        var assigned = shards.SelectMany(pair => pair.Value).ToArray();
        Assert.Equal(64, assigned.Distinct().Count());
        var enabled = enumeration["values"]![0]!["enabledTests"]!.AsArray();
        var reverse = new JsonArray(enabled.Reverse().Select(value => value!.DeepClone()).ToArray());
        enumeration["values"]![0]!["enabledTests"] = reverse;
        Assert.Equal(JsonSerializer.Serialize(plan), JsonSerializer.Serialize(IosCi.Plan(Typed(enumeration), "commit", "Xcode", true)));
        Assert.Single(IosCi.Plan(Typed(Enumeration(5, 0)), "commit", "Xcode", false).Shards!);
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
        Assert.Throws<InvalidDataException>(() => IosCi.Plan(Typed(enumeration), "commit", "Xcode", true));
    }

    [Fact]
    public void ProductIdentityAndTargetFilteringAreRequired()
    {
        var plan = IosCi.Plan(Typed(Enumeration(5, 59)), "commit", "Xcode", true);
        Assert.Equal(5, IosCi.ValidateShard(plan, "ui-1", "commit", "Xcode").Length);
        Assert.Throws<InvalidDataException>(() => IosCi.ValidateShard(plan, "ui-1", "different", "Xcode"));
        Assert.Throws<InvalidDataException>(() => IosCi.ValidateShard(plan, "missing", "commit", "Xcode"));
        Assert.Throws<InvalidDataException>(() => IosCi.ValidateShard(plan, "unit", "commit", "other Xcode"));
        Assert.Throws<InvalidDataException>(() => IosCi.Xctestrun(root));
        File.WriteAllText(Path.Combine(root, "first.xctestrun"), "");
        Assert.EndsWith("first.xctestrun", IosCi.Xctestrun(root));
        File.WriteAllText(Path.Combine(root, "second.xctestrun"), "");
        Assert.Throws<InvalidDataException>(() => IosCi.Xctestrun(root));
        const string Targets = """
            <dict><key>BlueprintName</key><string>ForeignLanguageLearnerTests</string></dict>
            <dict><key>BlueprintName</key><string>ForeignLanguageLearnerUITests</string></dict>
            """;
        static XctestRun Run(string targets) => ApplePlist.Parse<XctestRun>(
            $"<?xml version=\"1.0\"?><plist><dict><key>TestConfigurations</key><array><dict><key>TestTargets</key><array>{targets}</array></dict></array></dict></plist>");
        IosCi.ValidateCompiledTargets(Run(Targets));
        Assert.Throws<InvalidDataException>(() => IosCi.ValidateCompiledTargets(Run(Targets + "<dict><key>BlueprintName</key><string>NewTests</string></dict>")));
        var legacy = ApplePlist.Parse<XctestRun>("""
            <?xml version="1.0"?><plist><dict>
            <key>ForeignLanguageLearnerTests</key><dict><key>BlueprintName</key><string>ForeignLanguageLearnerTests</string><key>TestBundlePath</key><string>a</string></dict>
            <key>ForeignLanguageLearnerUITests</key><dict><key>BlueprintName</key><string>ForeignLanguageLearnerUITests</string><key>TestBundlePath</key><string>b</string></dict>
            <key>__xctestrun_metadata__</key><dict><key>FormatVersion</key><integer>1</integer></dict>
            </dict></plist>
            """);
        IosCi.ValidateCompiledTargets(legacy);
    }

    [Fact]
    public void DiscoveryOnlyRetriesBootstrapErrorsAndRejectsSelectedDisabledTests()
    {
        var enumeration = Enumeration(5, 0);
        var configuration = enumeration["values"]![0]!.AsObject();
        configuration["disabledTests"] = new JsonArray(new JsonObject { ["identifier"] = IosCi.Ui + "/UITests/testOther" });
        Assert.NotEmpty(IosCi.TargetEnumeration(Typed(enumeration), IosCi.Unit).Values!);
        configuration["disabledTests"]!.AsArray().Add(new JsonObject { ["identifier"] = IosCi.Unit + "/UnitTests/testHidden" });
        Assert.Throws<InvalidDataException>(() => IosCi.TargetEnumeration(Typed(enumeration), IosCi.Unit));
        enumeration["errors"] = new JsonArray("Lost connection to testmanagerd");
        Assert.Throws<DiscoveryBootstrapException>(() => IosCi.TargetEnumeration(Typed(enumeration), IosCi.Unit));
        enumeration["errors"]!.AsArray().Add("A different error");
        Assert.Throws<InvalidDataException>(() => IosCi.TargetEnumeration(Typed(enumeration), IosCi.Unit));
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
    public void TheNewestGeneralRuntimeIsChosenNotTheOneMadeForASingleDevice()
    {
        const string prefix = "com.apple.CoreSimulator.SimRuntime.";
        static SimulatorDevice Device(string name, string udid) => new() { Name = name, Udid = udid };
        // The simulators of GitHub's xcode-27 image: iOS 27.1 and one of the two iOS 27.2 runtimes hold only the foldable iPhone Duo.
        var devices = new Dictionary<string, IReadOnlyList<SimulatorDevice>>
        {
            [prefix + "iOS-27-2-iPhone19-4"] = [Device("iPhone Duo", "duo")],
            [prefix + "iOS-27-2"] = [Device("iPad (A16)", "pad"), Device("iPhone 18 Pro Max", "max"), Device("iPhone 17", "17")],
            [prefix + "iOS-27-10-beta"] = [Device("iPhone 17", "beta")],
            [prefix + "iOS-27-1"] = [Device("iPhone Duo", "duo-27-1")],
            [prefix + "iOS-26-12"] = [Device("iPhone 17", "old")],
            [prefix + "tvOS-27-2"] = [Device("iPhone", "tv")],
        };
        Assert.Equal((prefix + "iOS-27-2", "max"), Chosen(null));
        Assert.Equal((prefix + "iOS-27-2-iPhone19-4", "duo"), Chosen("duo"));
        devices.Remove(prefix + "iOS-27-2");
        devices.Remove(prefix + "iOS-27-1");
        // Versions are compared as numbers: 26.12 is newer than 26.5.
        devices[prefix + "iOS-26-5"] = [Device("iPhone 17", "older")];
        Assert.Equal((prefix + "iOS-26-12", "old"), Chosen(""));
        Assert.Throws<InvalidDataException>(() => Chosen("missing"));
        devices.Remove(prefix + "iOS-26-12");
        devices.Remove(prefix + "iOS-26-5");
        Assert.Throws<InvalidDataException>(() => Chosen(null));

        (string, string) Chosen(string? requested)
        {
            var (runtime, device) = IosCi.SelectSimulator(devices, requested);
            return (runtime, device.Udid);
        }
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
    [InlineData("true", "true", "success", "success", "false", "skipped", true)]
    [InlineData("true", "false", "success", "skipped", "false", "skipped", true)]
    [InlineData("false", "false", "skipped", "skipped", "false", "skipped", true)]
    [InlineData("false", "false", "skipped", "skipped", "true", "success", true)]
    [InlineData("true", "true", "success", "failure", "false", "skipped", false)]
    [InlineData("false", "true", "skipped", "success", "false", "skipped", false)]
    [InlineData("false", "false", "skipped", "skipped", "true", "failure", false)]
    [InlineData("false", "false", "skipped", "skipped", "true", "skipped", false)]
    [InlineData("false", "false", "skipped", "skipped", "false", "success", false)]
    public void AggregateGateRequiresEverySelectedJob(string ios, string ui, string build, string shards, string android, string androidBuild, bool pass)
    {
        var result = new JsonObject
        {
            ["changes"] = new JsonObject
            {
                ["result"] = "success",
                ["outputs"] = new JsonObject { ["run_ios_tests"] = ios, ["run_ui"] = ui, ["run_android"] = android },
            },
            ["ios-release"] = new JsonObject { ["result"] = ios == "true" ? "success" : "skipped" },
            ["alignment-backend"] = new JsonObject { ["result"] = "success" },
            ["ios-build"] = new JsonObject { ["result"] = build },
            ["ios-tests"] = new JsonObject { ["result"] = shards },
            ["android"] = new JsonObject { ["result"] = androidBuild },
        };
        if (pass) IosCi.RequireResults(result.ToJsonString());
        else Assert.Throws<InvalidDataException>(() => IosCi.RequireResults(result.ToJsonString()));
        result["alignment-backend"]!["result"] = "failure";
        Assert.Throws<InvalidDataException>(() => IosCi.RequireResults(result.ToJsonString()));
    }

    [Theory]
    [InlineData("true", "success", true)]
    [InlineData("true", "cancelled", false)]
    [InlineData("true", "failure", false)]
    [InlineData("true", "skipped", false)]
    [InlineData("false", "skipped", true)]
    [InlineData("false", "cancelled", false)]
    [InlineData("false", "success", false)]
    public void AggregateGateRequiresDeviceReleaseOnlyForIosChanges(string ios, string release, bool pass)
    {
        var result = new JsonObject
        {
            ["changes"] = new JsonObject
            {
                ["result"] = "success",
                ["outputs"] = new JsonObject { ["run_ios_tests"] = ios, ["run_ui"] = "false", ["run_android"] = "false" },
            },
            ["ios-release"] = new JsonObject { ["result"] = release },
            ["alignment-backend"] = new JsonObject { ["result"] = "success" },
            ["ios-build"] = new JsonObject { ["result"] = ios == "true" ? "success" : "skipped" },
            ["ios-tests"] = new JsonObject { ["result"] = "skipped" },
            ["android"] = new JsonObject { ["result"] = "skipped" },
        };
        if (pass) IosCi.RequireResults(result.ToJsonString());
        else Assert.Throws<InvalidDataException>(() => IosCi.RequireResults(result.ToJsonString()));
    }

    [Fact]
    public void AggregateGateRejectsMissingAndroidSelection()
    {
        var result = new JsonObject
        {
            ["changes"] = new JsonObject { ["result"] = "success", ["outputs"] = new JsonObject { ["run_ios_tests"] = "false", ["run_ui"] = "false" } },
            ["ios-release"] = new JsonObject { ["result"] = "skipped" },
            ["alignment-backend"] = new JsonObject { ["result"] = "success" },
            ["ios-build"] = new JsonObject { ["result"] = "skipped" },
            ["ios-tests"] = new JsonObject { ["result"] = "skipped" },
            ["android"] = new JsonObject { ["result"] = "skipped" },
        };
        Assert.Throws<InvalidDataException>(() => IosCi.RequireResults(result.ToJsonString()));
    }

    [Fact]
    public void SigningProfileMustMatchTeamAndApplicationAndBeAppStoreDistribution()
    {
        var profile = new JsonObject
        {
            ["Entitlements"] = new JsonObject { ["application-identifier"] = "TEAM.app" },
            ["Name"] = "Distribution", ["UUID"] = Guid.NewGuid().ToString(),
        };
        Assert.Equal("Distribution", IosSigning.ValidateProfile(profile.Deserialize<ProvisioningProfile>()!, "TEAM", "app").Name);
        Assert.Throws<InvalidDataException>(() => IosSigning.ValidateProfile(profile.Deserialize<ProvisioningProfile>()!, "OTHER", "app"));
        profile["ProvisionedDevices"] = new JsonArray("test-device");
        Assert.Throws<InvalidDataException>(() => IosSigning.ValidateProfile(profile.Deserialize<ProvisioningProfile>()!, "TEAM", "app"));
        profile.Remove("ProvisionedDevices");
        profile["Name"] = "name\nOTHER_ENV=value";
        Assert.Throws<InvalidDataException>(() => IosSigning.ValidateProfile(profile.Deserialize<ProvisioningProfile>()!, "TEAM", "app"));
    }

    private const string Devices = """{"devices":{"com.apple.CoreSimulator.SimRuntime.iOS-26-6":[{"name":"iPhone","udid":"template","deviceTypeIdentifier":"iphone-type","state":"Shutdown"}]}}""";

    private static TestEnumeration Typed(JsonObject enumeration) => enumeration.Deserialize<TestEnumeration>()!;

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
