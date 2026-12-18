using System.Text.Json;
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
        string name, JsonElement payload, Func<string, string, Task<string[]>> diff)
    {
        if (name is not ("pull_request" or "push")) return (false, true);
        string baseSha;
        string headSha;
        var targetsMain = false;
        if (name == "pull_request")
        {
            var request = payload.GetProperty("pull_request");
            var target = request.GetProperty("base");
            targetsMain = target.GetProperty("ref").GetString() == "main";
            baseSha = target.GetProperty("sha").GetString()!;
            headSha = request.GetProperty("head").GetProperty("sha").GetString()!;
        }
        else
        {
            baseSha = payload.GetProperty("before").GetString()!;
            headSha = payload.GetProperty("after").GetString()!;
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
        using var payload = JsonDocument.Parse(await File.ReadAllTextAsync(eventFile));
        var git = new Git(root);
        var (runUi, runIosTests) = await Select(eventName, payload.RootElement, (baseSha, headSha) => ChangedPaths(git, baseSha, headSha));
        var ui = runUi ? "true" : "false";
        var iosTests = runIosTests ? "true" : "false";
        Console.WriteLine($"UI coverage selected: {ui}");
        Console.WriteLine($"iOS simulator tests selected: {iosTests}");
        if (!string.IsNullOrEmpty(outputFile))
            await File.AppendAllTextAsync(outputFile, $"run_ui={ui}\nrun_ios_tests={iosTests}\n");
    }

    private static void RequireFullRefs(string? baseSha, string? headSha)
    {
        if (baseSha is null || headSha is null || !FullRef().IsMatch(baseSha) || !FullRef().IsMatch(headSha))
            throw new ArgumentException("Expected full base/head commit SHAs from the GitHub event");
    }

    [GeneratedRegex("\\A[0-9a-fA-F]{40}\\z")]
    private static partial Regex FullRef();
}
