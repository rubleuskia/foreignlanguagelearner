using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal sealed class DiscoveryBootstrapException(string message) : IOException(message);

internal sealed class IosCi(string root, Func<string[], bool, int?, Task<IosCi.CommandResult>>? execute = null, string? requestedSimulator = null)
{
    internal const string Unit = "ForeignLanguageLearnerTests";
    internal const string Ui = "ForeignLanguageLearnerUITests";
    private const int UiShards = 8;
    private static readonly JsonSerializerOptions JsonOptions = new() { WriteIndented = true };
    private static string Architecture => RuntimeInformation.ProcessArchitecture == System.Runtime.InteropServices.Architecture.Arm64 ? "arm64" : "x86_64";
    private string Build => Path.Combine(root, "build");
    private string PlanFile => Path.Combine(Build, "test-shards.json");

    internal static JsonObject Plan(JsonObject enumeration, string revision, string version, bool includeUi)
    {
        if (enumeration["errors"] is JsonArray { Count: > 0 } || enumeration["values"] is not JsonArray { Count: > 0 } values)
            throw new InvalidDataException("Xcode could not enumerate the complete test suite");
        var identifiers = new List<string>();
        foreach (var configuration in values.Select(value => value!.AsObject()))
        {
            if (configuration["disabledTests"] is JsonArray { Count: > 0 })
                throw new InvalidDataException("Disabled tests must not disappear from required CI coverage");
            foreach (var test in configuration["enabledTests"]!.AsArray())
            {
                var identifier = test!["identifier"]!.GetValue<string>();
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
        var shards = new JsonObject { ["unit"] = Array(identifiers.Where(id => id.StartsWith(Unit + "/", StringComparison.Ordinal)).Order(StringComparer.Ordinal)) };
        if (includeUi)
            for (var index = 0; index < UiShards; index++)
                shards[$"ui-{index + 1}"] = Array(ui.Where((_, position) => position % UiShards == index));
        return new JsonObject { ["schema_version"] = 1, ["revision"] = revision, ["xcode_version"] = version, ["architecture"] = Architecture, ["shards"] = shards };
    }

    internal static string[] ValidateShard(JsonObject plan, string shard, string revision, string version)
    {
        if (plan["schema_version"]?.GetValue<int>() != 1 || plan["revision"]?.ToString() != revision ||
            plan["xcode_version"]?.ToString() != version || plan["architecture"]?.ToString() != Architecture)
            throw new InvalidDataException("Test products belong to a different commit, architecture or Xcode build");
        if (plan["shards"]?[shard] is not JsonArray { Count: > 0 } tests)
            throw new InvalidDataException("Unknown or empty test shard");
        var ids = tests.Select(test => test!.GetValue<string>()).ToArray();
        if (ids.Distinct(StringComparer.Ordinal).Count() != ids.Length) throw new InvalidDataException("Duplicate test shard identifiers");
        return ids;
    }

    internal static JsonObject TargetEnumeration(JsonObject value, string target)
    {
        if (value["errors"] is JsonArray { Count: > 0 } errors)
        {
            if (errors.All(error => error is JsonValue entry && entry.TryGetValue<string>(out var text) && text.Contains("Lost connection to testmanagerd", StringComparison.Ordinal)))
                throw new DiscoveryBootstrapException(errors.ToJsonString());
            throw new InvalidDataException("Xcode enumeration failed: " + errors.ToJsonString());
        }
        var enabled = new JsonArray();
        foreach (var configuration in value["values"]?.AsArray() ?? [])
        {
            if ((configuration!["disabledTests"]?.AsArray() ?? []).Any(test => test!["identifier"]!.ToString().StartsWith(target + "/", StringComparison.Ordinal)))
                throw new InvalidDataException("Selected target contains disabled tests");
            foreach (var test in configuration["enabledTests"]?.AsArray() ?? [])
            {
                if (!test!["identifier"]!.ToString().StartsWith(target + "/", StringComparison.Ordinal))
                    throw new InvalidDataException("Unexpected selected test bundle");
                enabled.Add(test.DeepClone());
            }
        }
        if (enabled.Count == 0) throw new InvalidDataException("Empty target enumeration");
        return new JsonObject { ["errors"] = new JsonArray(), ["values"] = new JsonArray(new JsonObject { ["enabledTests"] = enabled, ["disabledTests"] = new JsonArray() }) };
    }

    internal static string Xctestrun(string products)
    {
        var files = Directory.Exists(products) ? Directory.GetFiles(products, "*.xctestrun") : [];
        return files.Length == 1 ? files[0] : throw new InvalidDataException("Expected one .xctestrun; clean build products after changing Xcode");
    }

    internal static void ValidateCompiledTargets(JsonObject plist)
    {
        IEnumerable<JsonObject> targets = plist["TestConfigurations"] is JsonArray configurations
            ? configurations.SelectMany(config => (config!["TestTargets"]?.AsArray() ?? []).Select(target => target!.AsObject()))
            : plist.Select(pair => pair.Value).OfType<JsonObject>().Where(target => target.ContainsKey("TestBundlePath"));
        if (!targets.Select(target => target["BlueprintName"]?.ToString()).ToHashSet(StringComparer.Ordinal).SetEquals([Unit, Ui]))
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
        var plist = ApplePlist.Parse(await Command(["plutil", "-convert", "xml1", "-o", "-", file], true));
        ValidateCompiledTargets(plist);
        return file;
    }

    private async Task PlanTests(string derived, bool includeUi)
    {
        File.Delete(PlanFile);
        File.Delete(Path.Combine(Build, "test-enumeration.json"));
        var run = await CompiledRun(derived);
        var values = new JsonArray();
        foreach (var target in includeUi ? new[] { Ui, Unit } : [Unit])
        {
            var enumeration = await Discover(run, target);
            foreach (var value in enumeration["values"]!.AsArray()) values.Add(value!.DeepClone());
        }
        var combined = new JsonObject { ["errors"] = new JsonArray(), ["values"] = values };
        Write(Path.Combine(Build, "test-enumeration.json"), combined);
        await Freeze(combined, includeUi);
    }

    private async Task<JsonObject> Discover(string run, string target)
    {
        for (var attempt = 1; attempt <= 2; attempt++)
        {
            await using var simulator = await Prepare("discover-" + target);
            try { return await Enumerate(run, target, simulator.Id, attempt); }
            catch (DiscoveryBootstrapException error) when (attempt == 1) { Console.WriteLine(error.Message); }
        }
        throw new InvalidOperationException("Unreachable discovery loop");
    }

    private async Task<JsonObject> Enumerate(string run, string target, string simulator, int attempt)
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
        var enumeration = TargetEnumeration(Read(file), target);
        RequireSuccess(result);
        return enumeration;
    }

    private async Task Freeze(JsonObject enumeration, bool includeUi)
    {
        var plan = Plan(enumeration, await Command(["git", "rev-parse", "HEAD"], true), await Command(["xcodebuild", "-version"], true), includeUi);
        Write(PlanFile, plan);
        if (Environment.GetEnvironmentVariable("GITHUB_OUTPUT") is { Length: > 0 } output)
        {
            var matrix = new JsonObject { ["include"] = new JsonArray(plan["shards"]!.AsObject().Select(pair => (JsonNode)new JsonObject { ["shard"] = pair.Key }).ToArray()) };
            File.AppendAllText(output, "matrix=" + matrix.ToJsonString() + "\n");
        }
    }

    private async Task Package(string derived)
    {
        var plan = Read(PlanFile);
        var revision = await Command(["git", "rev-parse", "HEAD"], true);
        var version = await Command(["xcodebuild", "-version"], true);
        foreach (var pair in plan["shards"]!.AsObject()) ValidateShard(plan, pair.Key, revision, version);
        await Command(["tar", "-czf", Path.Combine(Build, "ios-test-products.tar.gz"), "-C", Path.Combine(derived, "Build"), "Products", "-C", Build, "test-shards.json"]);
    }

    private async Task RunShard(string bundle, string shard, string? simulator = null, string? planPath = null)
    {
        var plan = Read(planPath ?? Path.Combine(bundle, "test-shards.json"));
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
            if (JsonNode.Parse(summary)!["totalTestCount"]!.GetValue<int>() != tests.Length) throw new InvalidDataException("Incomplete test shard");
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
            JsonObject enumeration;
            try { enumeration = await Enumerate(run, Unit, simulator.Id, attempt); }
            catch (DiscoveryBootstrapException error) when (attempt == 1) { Console.WriteLine(error.Message); continue; }
            await Freeze(enumeration, false);
            await RunShard(Path.Combine(derived, "Build"), "unit", simulator.Id, PlanFile);
            return;
        }
    }

    internal async Task<Simulator> Prepare(string label, Func<Task>? duringBoot = null, bool reuseAvailable = false)
    {
        var devices = JsonNode.Parse(await Command(["xcrun", "simctl", "list", "devices", "available", "-j"], true))!["devices"]!.AsObject();
        var requested = requestedSimulator ?? Environment.GetEnvironmentVariable("SIMULATOR_ID");
        var selected = devices.OrderByDescending(pair => pair.Key, StringComparer.Ordinal).Where(pair => pair.Key.Contains("iOS", StringComparison.Ordinal))
            .SelectMany(pair => pair.Value!.AsArray().Select(device => (Runtime: pair.Key, Device: device!.AsObject())))
            .FirstOrDefault(candidate => requested is { Length: > 0 } ? candidate.Device["udid"]!.ToString() == requested
                : candidate.Device["name"]!.ToString().StartsWith("iPhone", StringComparison.Ordinal));
        if (selected.Device is null) throw new InvalidDataException("No matching available iPhone simulator");
        var owned = string.IsNullOrEmpty(requested) && !reuseAvailable;
        var sid = selected.Device["udid"]!.ToString();
        if (owned)
        {
            var type = selected.Device["deviceTypeIdentifier"]?.ToString();
            if (type is null)
            {
                var types = JsonNode.Parse(await Command(["xcrun", "simctl", "list", "devicetypes", "-j"], true))!["devicetypes"]!.AsArray();
                type = types.First(item => item!["name"]!.ToString() == selected.Device["name"]!.ToString())!["identifier"]!.ToString();
            }
            sid = await Command(["xcrun", "simctl", "create", $"FLL CI {label}-{Guid.NewGuid():N}", type, selected.Runtime], true, 60);
        }
        var simulator = new Simulator(this, sid, owned);
        try
        {
            if (owned || selected.Device["state"]!.ToString() == "Shutdown") await Command(["xcrun", "simctl", "boot", sid], false, 60);
            if (duringBoot is not null) await duringBoot();
            await Command(["xcrun", "simctl", "bootstatus", sid, "-b"], false, 600);
            return simulator;
        }
        catch { await simulator.DisposeAsync(); throw; }
    }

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

    private static JsonArray Array(IEnumerable<string> strings) => new(strings.Select(text => (JsonNode?)JsonValue.Create(text)).ToArray());
    private static JsonObject Read(string file) => JsonNode.Parse(File.ReadAllText(file))!.AsObject();
    private static void Write(string file, JsonNode value) => File.WriteAllText(file, value.ToJsonString(JsonOptions) + "\n");

    internal static void RequireResults(JsonObject results)
    {
        foreach (var pair in results) Console.WriteLine($"{pair.Key} {pair.Value?["result"]}");
        if (results["changes"]?["result"]?.ToString() != "success" || results["alignment-backend"]?["result"]?.ToString() != "success" || results["ios-release"]?["result"]?.ToString() != "success")
            throw new InvalidDataException("Required change detection, backend tests or device release did not pass");
        var build = results["changes"]?["outputs"]?["run_ios_tests"]?.ToString();
        var ui = results["changes"]?["outputs"]?["run_ui"]?.ToString();
        if (build is not ("true" or "false") || ui is not ("true" or "false") || ui == "true" && build != "true")
            throw new InvalidDataException("Invalid iOS test selection");
        if (results["ios-build"]?["result"]?.ToString() != (build == "true" ? "success" : "skipped") ||
            results["ios-tests"]?["result"]?.ToString() != (ui == "true" ? "success" : "skipped"))
            throw new InvalidDataException("Required iOS test build or shards did not pass");
    }
}
