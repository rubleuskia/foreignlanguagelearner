using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal static partial class CiCoverage
{
    private static readonly string[] IosPrefixes =
    [
        "App/", "Tests/UI/", ".swiftpm/",
        "ForeignLanguageLearner.xcodeproj/", "ForeignLanguageLearner.xcworkspace/",
    ];
    /// <summary><c>ci.yml</c> names the runner image and the Xcode the app is built and tested with.</summary>
    private static readonly HashSet<string> IosFiles =
        ["project.yml", "Package.swift", "Package.resolved", "scripts/bootstrap.sh", ".github/workflows/ci.yml"];
    /// <summary>The Android app, the fixtures both apps verify against, and the string converter that generates its resources.</summary>
    private static readonly string[] AndroidPrefixes = ["android/", "Tests/Fixtures/", "tools/android-strings/"];
    /// <summary>Swift unit tests and shared fixtures run the simulator unit suite without being UI inputs.</summary>
    private static readonly string[] IosUnitPrefixes = ["Tests/Unit/", "Tests/Fixtures/"];
    private const string IosRunner = "tools/deployment/dotnet/ForeignLanguageLearner.Release/IosCi.cs";

    internal static bool AffectsIos(string path) =>
        IosFiles.Contains(path) || IosPrefixes.Any(prefix => path.StartsWith(prefix, StringComparison.Ordinal));

    internal static bool AffectsAndroid(string path) =>
        AndroidPrefixes.Any(prefix => path.StartsWith(prefix, StringComparison.Ordinal));

    internal static async Task<CiSelection> Select(
        string name, GitHubEvent payload, Func<string, string, Task<string[]>> diff)
    {
        if (name is not ("pull_request" or "push")) return new(RunUi: false, RunIosTests: true, RunAndroid: true);
        string baseSha;
        string headSha;
        var targetsMain = false;
        if (name == "pull_request")
        {
            var request = Required(payload.PullRequest, "pull_request");
            var target = Required(request.Base, "base");
            targetsMain = target.Ref == "main";
            baseSha = target.Sha!;
            headSha = Required(request.Head, "head").Sha!;
        }
        else
        {
            baseSha = Required(payload.Before, "before");
            headSha = Required(payload.After, "after");
            if (baseSha == new string('0', 40)) return new(RunUi: false, RunIosTests: true, RunAndroid: true);
        }
        RequireFullRefs(baseSha, headSha);
        var paths = await diff(baseSha, headSha);
        var hasIosInput = paths.Any(AffectsIos);
        var runIosTests = hasIosInput || paths.Any(path =>
            path == IosRunner || IosUnitPrefixes.Any(prefix => path.StartsWith(prefix, StringComparison.Ordinal)));
        return new(RunUi: targetsMain && hasIosInput, RunIosTests: runIosTests, RunAndroid: paths.Any(AffectsAndroid));
    }

    internal static async Task<string[]> ChangedPaths(Git git, string baseSha, string headSha)
    {
        RequireFullRefs(baseSha, headSha);
        // Merge-base comparisons exclude unrelated target-branch changes; --no-renames includes both paths.
        var output = await git.Run("diff", "--name-only", "-z", "--no-renames", $"{baseSha}...{headSha}", "--");
        return output.Split('\0', StringSplitOptions.RemoveEmptyEntries);
    }

    public static async Task Run(string root, string eventName, string eventFile, string? outputFile)
    {
        var payload = JsonSerializer.Deserialize<GitHubEvent>(await File.ReadAllTextAsync(eventFile)) ?? throw new JsonException("Empty GitHub event");
        var git = new Git(root);
        var selection = await Select(eventName, payload, (baseSha, headSha) => ChangedPaths(git, baseSha, headSha));
        var ui = selection.RunUi ? "true" : "false";
        var iosTests = selection.RunIosTests ? "true" : "false";
        var android = selection.RunAndroid ? "true" : "false";
        Console.WriteLine($"UI coverage selected: {ui}");
        Console.WriteLine($"iOS simulator tests selected: {iosTests}");
        Console.WriteLine($"Android build selected: {android}");
        if (!string.IsNullOrEmpty(outputFile))
            await File.AppendAllTextAsync(outputFile, $"run_ui={ui}\nrun_ios_tests={iosTests}\nrun_android={android}\n");
    }

    private static T Required<T>(T? value, string name) where T : class =>
        value ?? throw new KeyNotFoundException($"GitHub event has no {name}");

    private static void RequireFullRefs(string? baseSha, string? headSha)
    {
        if (baseSha is null || headSha is null || !FullRef().IsMatch(baseSha) || !FullRef().IsMatch(headSha))
            throw new ArgumentException("Expected full base/head commit SHAs from the GitHub event");
    }

    [GeneratedRegex("\\A[0-9a-fA-F]{40}\\z")]
    private static partial Regex FullRef();
}

/// <summary>Which optional CI jobs a change selects; backend contracts always run. The iOS device Release follows <c>RunIosTests</c>.</summary>
internal sealed record CiSelection(bool RunUi, bool RunIosTests, bool RunAndroid);

/// <summary>The parts of a GitHub Actions event payload (<c>GITHUB_EVENT_PATH</c>) that select CI coverage.</summary>
internal sealed record GitHubEvent
{
    [JsonPropertyName("pull_request")] public GitHubPullRequest? PullRequest { get; init; }
    [JsonPropertyName("before")] public string? Before { get; init; }
    [JsonPropertyName("after")] public string? After { get; init; }
}

internal sealed record GitHubPullRequest(
    [property: JsonPropertyName("base")] GitHubCommitRef? Base,
    [property: JsonPropertyName("head")] GitHubCommitRef? Head);

internal sealed record GitHubCommitRef(
    [property: JsonPropertyName("ref")] string? Ref,
    [property: JsonPropertyName("sha")] string? Sha);
