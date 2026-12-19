using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal static partial class CiCoverage
{
    private static readonly string[] IosPrefixes =
    [
        "App/", "Shared/", "YouTubeShare/", "Tests/UI/", ".swiftpm/",
        "ForeignLanguageLearner.xcodeproj/", "ForeignLanguageLearner.xcworkspace/",
    ];
    private static readonly HashSet<string> IosFiles = ["project.yml", "Package.swift", "Package.resolved", "scripts/bootstrap.sh"];

    internal static bool AffectsIos(string path) =>
        IosFiles.Contains(path) || IosPrefixes.Any(prefix => path.StartsWith(prefix, StringComparison.Ordinal));

    internal static async Task<(bool RunUi, bool RunIosTests)> Select(
        string name, GitHubEvent payload, Func<string, string, Task<string[]>> diff)
    {
        if (name is not ("pull_request" or "push")) return (false, true);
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
            if (baseSha == new string('0', 40)) return (false, true);
        }
        RequireFullRefs(baseSha, headSha);
        var paths = await diff(baseSha, headSha);
        var hasIosInput = paths.Any(AffectsIos);
        return (targetsMain && hasIosInput, hasIosInput || paths.Any(path =>
            path.StartsWith("Tests/Unit/", StringComparison.Ordinal) || path == "tools/deployment/dotnet/ForeignLanguageLearner.Release/IosCi.cs"));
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
        var (runUi, runIosTests) = await Select(eventName, payload, (baseSha, headSha) => ChangedPaths(git, baseSha, headSha));
        var ui = runUi ? "true" : "false";
        var iosTests = runIosTests ? "true" : "false";
        Console.WriteLine($"UI coverage selected: {ui}");
        Console.WriteLine($"iOS simulator tests selected: {iosTests}");
        if (!string.IsNullOrEmpty(outputFile))
            await File.AppendAllTextAsync(outputFile, $"run_ui={ui}\nrun_ios_tests={iosTests}\n");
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
