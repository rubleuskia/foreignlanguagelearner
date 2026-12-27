using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal sealed class DiscoveryBootstrapException(string message) : IOException(message);

internal sealed partial class IosCi(string root, Func<string[], bool, int?, Task<IosCi.CommandResult>>? execute = null, string? requestedSimulator = null)
{
    internal const string Unit = "ForeignLanguageLearnerTests";
    internal const string Ui = "ForeignLanguageLearnerUITests";
    private const int UiShards = 12;
    private static readonly JsonSerializerOptions JsonOptions = new() { WriteIndented = true };
    private static string Architecture => RuntimeInformation.ProcessArchitecture == System.Runtime.InteropServices.Architecture.Arm64 ? "arm64" : "x86_64";
    private string Build => Path.Combine(root, "build");
    private string PlanFile => Path.Combine(Build, "test-shards.json");

    internal static TestPlan Plan(TestEnumeration enumeration, string revision, string version, bool includeUi)
    {
        if (enumeration.Errors is { Count: > 0 } || enumeration.Values is not { Count: > 0 } values)
            throw new InvalidDataException("Xcode could not enumerate the complete test suite");
        var identifiers = new List<string>();
        foreach (var configuration in values)
        {
            if (configuration.DisabledTests is { Count: > 0 })
                throw new InvalidDataException("Disabled tests must not disappear from required CI coverage");
            foreach (var test in configuration.EnabledTests!)
            {
                var identifier = test.Identifier!;
                if (identifier.EndsWith("()", StringComparison.Ordinal)) identifier = identifier[..^2];
                if (!Regex.IsMatch(identifier, @"\A[A-Za-z_][A-Za-z_0-9]*/[A-Za-z_][A-Za-z_0-9]*/test[A-Za-z_0-9]*\z"))
                    throw new InvalidDataException("Unsupported XCTest identifier");
                identifiers.Add(identifier);
            }
        }
        if (identifiers.Distinct(StringComparer.Ordinal).Count() != identifiers.Count ||
            !identifiers.Select(id => id.Split('/')[0]).ToHashSet().SetEquals(includeUi ? [Unit, Ui] : [Unit]))
            throw new InvalidDataException("Duplicate, empty or unexpected test targets");
        var ui = identifiers.Where(id => id.StartsWith(Ui + "/", StringComparison.Ordinal)).Order(StringComparer.Ordinal).ToArray();
        if (includeUi && ui.Length < UiShards) throw new InvalidDataException("Not enough UI tests for nonempty shards");
        var shards = new Dictionary<string, IReadOnlyList<string>>
        {
            ["unit"] = identifiers.Where(id => id.StartsWith(Unit + "/", StringComparison.Ordinal)).Order(StringComparer.Ordinal).ToArray(),
        };
        if (includeUi)
            for (var index = 0; index < UiShards; index++)
                shards[$"ui-{index + 1}"] = ui.Where((_, position) => position % UiShards == index).ToArray();
        return new TestPlan(1, revision, version, Architecture, shards);
    }

    internal static string[] ValidateShard(TestPlan plan, string shard, string revision, string version)
    {
        if (plan.SchemaVersion != 1 || plan.Revision != revision || plan.XcodeVersion != version || plan.Architecture != Architecture)
            throw new InvalidDataException("Test products belong to a different commit, architecture or Xcode build");
        if (plan.Shards?.GetValueOrDefault(shard) is not { Count: > 0 } tests)
            throw new InvalidDataException("Unknown or empty test shard");
        var ids = tests.ToArray();
        if (ids.Distinct(StringComparer.Ordinal).Count() != ids.Length) throw new InvalidDataException("Duplicate test shard identifiers");
        return ids;
    }

    internal static TestEnumeration TargetEnumeration(TestEnumeration value, string target)
    {
        if (value.Errors is { Count: > 0 } errors)
        {
            if (errors.All(error => error.Contains("Lost connection to testmanagerd", StringComparison.Ordinal)))
                throw new DiscoveryBootstrapException(JsonSerializer.Serialize(errors));
            throw new InvalidDataException("Xcode enumeration failed: " + JsonSerializer.Serialize(errors));
        }
        var enabled = new List<EnumeratedTest>();
        foreach (var configuration in value.Values ?? [])
        {
            if ((configuration.DisabledTests ?? []).Any(test => test.Identifier!.StartsWith(target + "/", StringComparison.Ordinal)))
                throw new InvalidDataException("Selected target contains disabled tests");
            foreach (var test in configuration.EnabledTests ?? [])
            {
                if (!test.Identifier!.StartsWith(target + "/", StringComparison.Ordinal))
                    throw new InvalidDataException("Unexpected selected test bundle");
                enabled.Add(test);
            }
        }
        if (enabled.Count == 0) throw new InvalidDataException("Empty target enumeration");
        return new TestEnumeration([], [new TestConfiguration(enabled, [])]);
    }

    internal static string Xctestrun(string products)
    {
        var files = Directory.Exists(products) ? Directory.GetFiles(products, "*.xctestrun") : [];
        return files.Length == 1 ? files[0] : throw new InvalidDataException("Expected one .xctestrun; clean build products after changing Xcode");
    }

    internal static void ValidateCompiledTargets(XctestRun plist)
    {
        if (!plist.Targets().Select(target => target.BlueprintName).ToHashSet(StringComparer.Ordinal).SetEquals([Unit, Ui]))
            throw new InvalidDataException("Update CI for the compiled test targets");
    }

    internal async Task Run(string action, string? derived = null, string? bundle = null, string? shard = null, bool unitOnly = false)
    {
        Directory.CreateDirectory(Build);
        derived = Path.GetFullPath(derived ?? Path.Combine(Build, "DerivedData"));
        bundle = Path.GetFullPath(bundle ?? Path.Combine(Build, "ci-testing"));
        switch (action)
        {
            case "unit": await VerifyUnits(derived); break;
            case "compile": await Compile(derived); break;
            case "plan": await PlanTests(derived, !unitOnly); break;
            case "pack": await Package(derived); break;
            case "build": await Compile(derived); await PlanTests(derived, !unitOnly); await Package(derived); break;
            case "run": await RunShard(bundle, shard ?? throw new ArgumentException("Supply --shard")); break;
            case "bootstrap": await Bootstrap(); break;
            case "local-tests": await LocalTests(derived); break;
            default: throw new ArgumentException("Unknown iOS CI action");
        }
    }

    internal async Task Bootstrap()
    {
        await Command(["xcodebuild", "-version"]);
        await Command(["xcodegen", "generate"]);
    }

    private async Task Compile(string derived)
    {
        File.Delete(PlanFile);
        await Bootstrap();
        var products = Path.Combine(derived, "Build", "Products");
        if (Directory.Exists(products)) foreach (var file in Directory.GetFiles(products, "*.xctestrun")) File.Delete(file);
        await Command(["xcodebuild", "build-for-testing", "-project", "ForeignLanguageLearner.xcodeproj", "-scheme", "ForeignLanguageLearner",
            "-destination", "generic/platform=iOS Simulator", "-derivedDataPath", derived, "ARCHS=" + Architecture, "ONLY_ACTIVE_ARCH=YES", "CODE_SIGNING_ALLOWED=NO"]);
    }

    private async Task<string> CompiledRun(string derived)
    {
        var file = Xctestrun(Path.Combine(derived, "Build", "Products"));
        var plist = ApplePlist.Parse<XctestRun>(await Command(["plutil", "-convert", "xml1", "-o", "-", file], true));
        ValidateCompiledTargets(plist);
        return file;
    }

    private async Task PlanTests(string derived, bool includeUi)
    {
        File.Delete(PlanFile);
        File.Delete(Path.Combine(Build, "test-enumeration.json"));
        var run = await CompiledRun(derived);
        var values = new List<TestConfiguration>();
        foreach (var target in includeUi ? new[] { Ui, Unit } : [Unit])
            values.AddRange((await Discover(run, target)).Values ?? []);
        var combined = new TestEnumeration([], values);
        Write(Path.Combine(Build, "test-enumeration.json"), combined);
        await Freeze(combined, includeUi);
    }

    private async Task<TestEnumeration> Discover(string run, string target)
    {
        for (var attempt = 1; attempt <= 2; attempt++)
        {
            await using var simulator = await Prepare("discover-" + target);
            try { return await Enumerate(run, target, simulator.Id, attempt); }
            catch (DiscoveryBootstrapException error) when (attempt == 1) { Console.WriteLine(error.Message); }
        }
        throw new InvalidOperationException("Unreachable discovery loop");
    }

    private async Task<TestEnumeration> Enumerate(string run, string target, string simulator, int attempt)
    {
        var prefix = $"{target}-{attempt}-{Guid.NewGuid():N}"[..(target.Length + 12)];
        var file = Path.Combine(Build, $"test-enumeration-{prefix}.json");
        CommandResult result;
        try
        {
            result = await Execute(["xcodebuild", "test-without-building", "-xctestrun", run,
                "-destination", "platform=iOS Simulator,id=" + simulator, "-parallel-testing-enabled", "NO",
                "-only-testing:" + target, "-resultBundlePath", Path.Combine(Build, $"Enumeration-{prefix}.xcresult"),
                "-enumerate-tests", "-test-enumeration-style", "flat", "-test-enumeration-format", "json",
                "-test-enumeration-output-path", file], false, 240);
        }
        catch (TimeoutException error) { throw new DiscoveryBootstrapException(error.Message); }
        if (!File.Exists(file))
        {
            RequireSuccess(result);
            throw new InvalidDataException("Xcode did not write the discovery manifest");
        }
        var enumeration = TargetEnumeration(Read<TestEnumeration>(file), target);
        RequireSuccess(result);
        return enumeration;
    }

    private async Task Freeze(TestEnumeration enumeration, bool includeUi)
    {
        var plan = Plan(enumeration, await Command(["git", "rev-parse", "HEAD"], true), await Command(["xcodebuild", "-version"], true), includeUi);
        Write(PlanFile, plan);
        if (Environment.GetEnvironmentVariable("GITHUB_OUTPUT") is { Length: > 0 } output)
        {
            var matrix = new ShardMatrix(plan.Shards!.Keys.Select(shard => new ShardMatrixEntry(shard)).ToArray());
            File.AppendAllText(output, "matrix=" + JsonSerializer.Serialize(matrix) + "\n");
        }
    }

    private async Task Package(string derived)
    {
        var plan = Read<TestPlan>(PlanFile);
        var revision = await Command(["git", "rev-parse", "HEAD"], true);
        var version = await Command(["xcodebuild", "-version"], true);
        foreach (var shard in plan.Shards!.Keys) ValidateShard(plan, shard, revision, version);
        await Command(["tar", "-czf", Path.Combine(Build, "ios-test-products.tar.gz"), "-C", Path.Combine(derived, "Build"), "Products", "-C", Build, "test-shards.json"]);
    }

    private async Task RunShard(string bundle, string shard, string? simulator = null, string? planPath = null)
    {
        var plan = Read<TestPlan>(planPath ?? Path.Combine(bundle, "test-shards.json"));
        var tests = ValidateShard(plan, shard, await Command(["git", "rev-parse", "HEAD"], true), await Command(["xcodebuild", "-version"], true));
        var run = Xctestrun(Path.Combine(bundle, "Products"));
        var results = Path.Combine(Build, $"Tests-{shard}.xcresult");
        await using var owned = simulator is null ? await Prepare(shard) : null;
        var sid = simulator ?? owned!.Id;
        var result = await Execute(["xcodebuild", "test-without-building", "-xctestrun", run, "-resultBundlePath", results,
            "-parallel-testing-enabled", "NO", "-enableCodeCoverage", "YES", "-test-timeouts-enabled", "YES",
            "-default-test-execution-time-allowance", "180", "-maximum-test-execution-time-allowance", "240",
            .. tests.Select(test => "-only-testing:" + test), "CODE_SIGNING_ALLOWED=NO", "-destination", "platform=iOS Simulator,id=" + sid], false, null);
        if (Directory.Exists(results))
        {
            var summary = await Command(["xcrun", "xcresulttool", "get", "test-results", "summary", "--path", results, "--compact"], true);
            File.WriteAllText(Path.Combine(Build, $"summary-{shard}.json"), summary + "\n");
            if (JsonSerializer.Deserialize<XcresultSummary>(summary)!.TotalTestCount != tests.Length) throw new InvalidDataException("Incomplete test shard");
        }
        else if (result.ExitCode == 0) throw new InvalidDataException("No test results were produced");
        RequireSuccess(result);
    }

    private async Task VerifyUnits(string derived)
    {
        File.Delete(PlanFile);
        for (var attempt = 1; attempt <= 2; attempt++)
        {
            await using var simulator = await Prepare("unit", attempt == 1 ? () => Compile(derived) : null);
            var run = await CompiledRun(derived);
            TestEnumeration enumeration;
            try { enumeration = await Enumerate(run, Unit, simulator.Id, attempt); }
            catch (DiscoveryBootstrapException error) when (attempt == 1) { Console.WriteLine(error.Message); continue; }
            await Freeze(enumeration, false);
            await RunShard(Path.Combine(derived, "Build"), "unit", simulator.Id, PlanFile);
            return;
        }
    }

    internal async Task<Simulator> Prepare(string label, Func<Task>? duringBoot = null, bool reuseAvailable = false)
    {
        var devices = JsonSerializer.Deserialize<SimulatorDevices>(await Command(["xcrun", "simctl", "list", "devices", "available", "-j"], true))!.Devices;
        var requested = requestedSimulator ?? Environment.GetEnvironmentVariable("SIMULATOR_ID");
        var selected = SelectSimulator(devices, requested);
        var owned = string.IsNullOrEmpty(requested) && !reuseAvailable;
        var sid = selected.Device.Udid;
        if (owned)
        {
            var type = selected.Device.DeviceTypeIdentifier;
            if (type is null)
            {
                var types = JsonSerializer.Deserialize<SimulatorDeviceTypes>(await Command(["xcrun", "simctl", "list", "devicetypes", "-j"], true))!.DeviceTypes;
                type = types.First(item => item.Name == selected.Device.Name).Identifier;
            }
            sid = await Command(["xcrun", "simctl", "create", $"FLL CI {label}-{Guid.NewGuid():N}", type, selected.Runtime], true, 60);
        }
        var simulator = new Simulator(this, sid, owned);
        try
        {
            if (owned || selected.Device.State == "Shutdown") await Command(["xcrun", "simctl", "boot", sid], false, 60);
            if (duringBoot is not null) await duringBoot();
            await Command(["xcrun", "simctl", "bootstatus", sid, "-b"], false, 600);
            return simulator;
        }
        catch { await simulator.DisposeAsync(); throw; }
    }

    /// <summary>
    /// The requested simulator, or an iPhone of the newest general iOS runtime. A runtime made for one device
    /// (<c>iOS-27-2-iPhone19-4</c>, the foldable iPhone Duo) is not chosen: as text it sorts above the general one.
    /// </summary>
    internal static (string Runtime, SimulatorDevice Device) SelectSimulator(
        IReadOnlyDictionary<string, IReadOnlyList<SimulatorDevice>> devices, string? requested)
    {
        if (requested is { Length: > 0 })
        {
            var match = devices.SelectMany(pair => pair.Value.Select(device => (Runtime: pair.Key, Device: device)))
                .FirstOrDefault(candidate => candidate.Device.Udid == requested);
            return match.Device is null ? throw new InvalidDataException("The requested simulator is not available") : match;
        }
        var selected = devices.Select(pair => (Runtime: pair.Key, Version: GeneralIosRuntime().Match(pair.Key), Devices: pair.Value))
            .Where(runtime => runtime.Version.Success)
            .OrderByDescending(runtime => int.Parse(runtime.Version.Groups[1].Value, System.Globalization.CultureInfo.InvariantCulture))
            .ThenByDescending(runtime => int.Parse(runtime.Version.Groups[2].Value, System.Globalization.CultureInfo.InvariantCulture))
            .SelectMany(runtime => runtime.Devices.Select(device => (runtime.Runtime, Device: device)))
            .FirstOrDefault(candidate => candidate.Device.Name.StartsWith("iPhone", StringComparison.Ordinal));
        return selected.Device is null ? throw new InvalidDataException("No matching available iPhone simulator") : selected;
    }

    [GeneratedRegex(@"\.SimRuntime\.iOS-(\d+)-(\d+)$")]
    private static partial Regex GeneralIosRuntime();

    private async Task LocalTests(string derived)
    {
        await Bootstrap();
        await using var simulator = await Prepare("local-tests", reuseAvailable: true);
        await Command(["xcodebuild", "test", "-project", "ForeignLanguageLearner.xcodeproj", "-scheme", "ForeignLanguageLearner",
            "-destination", "platform=iOS Simulator,id=" + simulator.Id, "-derivedDataPath", derived, "-resultBundlePath",
            Path.Combine(Build, $"Tests-{DateTime.Now:yyyyMMdd-HHmmss}.xcresult"), "-enableCodeCoverage", "YES", "CODE_SIGNING_ALLOWED=NO"]);
    }

    internal sealed class Simulator(IosCi ci, string id, bool owned) : IAsyncDisposable
    {
        public string Id => id;
        public async ValueTask DisposeAsync()
        {
            if (!owned) return;
            foreach (var operation in new[] { "shutdown", "delete" })
                try { await ci.Execute(["xcrun", "simctl", operation, id], true, 30); }
                catch (Exception error) when (error is IOException or TimeoutException or System.ComponentModel.Win32Exception) { Console.Error.WriteLine("Could not finish temporary simulator cleanup: " + operation); }
        }
    }

    internal sealed record CommandResult(int ExitCode, string Output);
    private async Task<string> Command(string[] arguments, bool capture = false, int? timeout = null)
    {
        var result = await Execute(arguments, capture, timeout);
        RequireSuccess(result);
        return result.Output.Trim();
    }
    private static void RequireSuccess(CommandResult result)
    { if (result.ExitCode != 0) throw new IOException($"Command failed with exit code {result.ExitCode}"); }

    private async Task<CommandResult> Execute(string[] arguments, bool capture, int? timeout)
    {
        if (execute is not null) return await execute(arguments, capture, timeout);
        Console.WriteLine("+ " + string.Join(' ', arguments));
        var start = new ProcessStartInfo(arguments[0]) { WorkingDirectory = root, RedirectStandardOutput = capture, UseShellExecute = false };
        foreach (var argument in arguments.Skip(1)) start.ArgumentList.Add(argument);
        using var process = Process.Start(start) ?? throw new IOException("Unable to start iOS command");
        var output = capture ? process.StandardOutput.ReadToEndAsync() : Task.FromResult("");
        using var deadline = new CancellationTokenSource();
        if (timeout is { } seconds) deadline.CancelAfter(TimeSpan.FromSeconds(seconds));
        try { await process.WaitForExitAsync(deadline.Token); }
        catch (OperationCanceledException)
        {
            if (!process.HasExited) process.Kill(entireProcessTree: true);
            await process.WaitForExitAsync();
            throw new TimeoutException(arguments[0] + " exceeded its time limit");
        }
        return new CommandResult(process.ExitCode, await output);
    }

    private static T Read<T>(string file) => JsonSerializer.Deserialize<T>(File.ReadAllText(file)) ?? throw new InvalidDataException($"Empty {Path.GetFileName(file)}");
    private static void Write<T>(string file, T value) => File.WriteAllText(file, JsonSerializer.Serialize(value, JsonOptions) + "\n");

    /// <summary>Checks the GitHub Actions <c>needs</c> context (<c>CI_JOB_RESULTS</c>) of the aggregate CI gate.</summary>
    internal static void RequireResults(string json)
    {
        var results = JsonSerializer.Deserialize<Dictionary<string, CiJobResult?>>(json) ?? throw new InvalidDataException("Missing CI job results");
        foreach (var pair in results) Console.WriteLine($"{pair.Key} {pair.Value?.Result}");
        string? Result(string job) => results.GetValueOrDefault(job)?.Result;
        string? Output(string name) => results.GetValueOrDefault("changes")?.Outputs?.GetValueOrDefault(name);
        if (Result("changes") != "success" || Result("alignment-backend") != "success")
            throw new InvalidDataException("Required change detection or backend tests did not pass");
        var build = Output("run_ios_tests");
        var ui = Output("run_ui");
        if (build is not ("true" or "false") || ui is not ("true" or "false") || ui == "true" && build != "true")
            throw new InvalidDataException("Invalid iOS test selection");
        if (Result("ios-release") != (build == "true" ? "success" : "skipped"))
            throw new InvalidDataException("Required iOS device release did not pass");
        if (Result("ios-build") != (build == "true" ? "success" : "skipped") ||
            Result("ios-tests") != (ui == "true" ? "success" : "skipped"))
            throw new InvalidDataException("Required iOS test build or shards did not pass");
        var android = Output("run_android");
        if (android is not ("true" or "false")) throw new InvalidDataException("Invalid Android build selection");
        if (Result("android") != (android == "true" ? "success" : "skipped"))
            throw new InvalidDataException("Required Android build did not pass");
    }
}

/// <summary><c>xcodebuild -enumerate-tests -test-enumeration-format json</c> output, also written as <c>test-enumeration.json</c>.</summary>
internal sealed record TestEnumeration(
    [property: JsonPropertyName("errors")] IReadOnlyList<string>? Errors,
    [property: JsonPropertyName("values")] IReadOnlyList<TestConfiguration>? Values);

internal sealed record TestConfiguration(
    [property: JsonPropertyName("enabledTests")] IReadOnlyList<EnumeratedTest>? EnabledTests,
    [property: JsonPropertyName("disabledTests")] IReadOnlyList<EnumeratedTest>? DisabledTests);

internal sealed record EnumeratedTest
{
    [JsonPropertyName("identifier")] public string? Identifier { get; init; }

    /// <summary>Other per-test fields Xcode may add; they are copied unchanged into <c>test-enumeration.json</c>.</summary>
    [JsonExtensionData] public Dictionary<string, JsonElement>? Other { get; init; }
}

/// <summary>Frozen test plan, <c>test-shards.json</c>; it is packed with the test products and checked before every shard run.</summary>
internal sealed record TestPlan(
    [property: JsonPropertyName("schema_version")] int SchemaVersion,
    [property: JsonPropertyName("revision")] string? Revision,
    [property: JsonPropertyName("xcode_version")] string? XcodeVersion,
    [property: JsonPropertyName("architecture")] string? Architecture,
    [property: JsonPropertyName("shards")] IReadOnlyDictionary<string, IReadOnlyList<string>>? Shards);

/// <summary>GitHub Actions matrix printed to <c>GITHUB_OUTPUT</c>.</summary>
internal sealed record ShardMatrix([property: JsonPropertyName("include")] IReadOnlyList<ShardMatrixEntry> Include);

internal sealed record ShardMatrixEntry([property: JsonPropertyName("shard")] string Shard);

internal sealed record XcresultSummary([property: JsonPropertyName("totalTestCount")] int TotalTestCount);

internal sealed record SimulatorDevices([property: JsonPropertyName("devices")] IReadOnlyDictionary<string, IReadOnlyList<SimulatorDevice>> Devices);

internal sealed record SimulatorDevice
{
    [JsonPropertyName("name")] public required string Name { get; init; }
    [JsonPropertyName("udid")] public required string Udid { get; init; }
    [JsonPropertyName("deviceTypeIdentifier")] public string? DeviceTypeIdentifier { get; init; }
    [JsonPropertyName("state")] public string? State { get; init; }
}

internal sealed record SimulatorDeviceTypes([property: JsonPropertyName("devicetypes")] IReadOnlyList<SimulatorDeviceType> DeviceTypes);

internal sealed record SimulatorDeviceType(
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("identifier")] string Identifier);

/// <summary>A job of the GitHub Actions <c>needs</c> context.</summary>
internal sealed record CiJobResult(
    [property: JsonPropertyName("result")] string? Result,
    [property: JsonPropertyName("outputs")] IReadOnlyDictionary<string, string>? Outputs);

/// <summary>A compiled <c>.xctestrun</c>: format 2 lists targets under <c>TestConfigurations</c>; format 1 keys each target by name at
/// the top level next to <c>__xctestrun_metadata__</c>, so those entries are an open map and only dictionaries with a
/// <c>TestBundlePath</c> are targets.</summary>
internal sealed record XctestRun
{
    [JsonPropertyName("TestConfigurations")] public IReadOnlyList<XctestConfiguration>? TestConfigurations { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? TopLevel { get; init; }

    public IEnumerable<XctestTarget> Targets() => TestConfigurations is { } configurations
        ? configurations.SelectMany(configuration => configuration.TestTargets ?? [])
        : (TopLevel ?? []).Values.Where(value => value.ValueKind == JsonValueKind.Object).Select(value => value.Deserialize<XctestTarget>()!)
            .Where(target => target.TestBundlePath is not null);
}

internal sealed record XctestConfiguration([property: JsonPropertyName("TestTargets")] IReadOnlyList<XctestTarget>? TestTargets);

internal sealed record XctestTarget
{
    [JsonPropertyName("BlueprintName")] public string? BlueprintName { get; init; }
    [JsonPropertyName("TestBundlePath")] public string? TestBundlePath { get; init; }
}
