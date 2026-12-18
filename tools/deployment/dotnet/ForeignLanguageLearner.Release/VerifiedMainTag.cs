using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal static partial class VerifiedMainTag
{
    public static async Task Run(string root, string releaseEvent, string branch, string sha, string runNumber, string ciUrl)
    {
        if (releaseEvent != "push" || branch != "main") throw new ArgumentException("Only verified main push runs may be tagged");
        if (!Commit().IsMatch(sha) || !RunNumber().IsMatch(runNumber) ||
            !long.TryParse(runNumber, NumberStyles.None, CultureInfo.InvariantCulture, out var run))
            throw new ArgumentException("Invalid release identity");
        if (!VerifiedRunUrl().IsMatch(ciUrl)) throw new ArgumentException("Invalid CI run URL");

        var git = new Git(root);
        if ((await git.Run("rev-parse", "HEAD")).TrimEnd('\n', '\r') != sha)
            throw new InvalidOperationException("Checkout differs from the tested commit");
        var version = (await git.Run("show", $"{sha}:backend/VERSION")).TrimEnd('\n');
        if (!VersionPattern().IsMatch(version)) throw new InvalidOperationException("Invalid backend/VERSION");

        var tag = $"v{version}-backend.{runNumber}";
        var reference = $"refs/tags/{tag}";
        var metadata = JsonSerializer.Serialize(new { ci_run_number = run, ci_url = ciUrl, commit = sha, schema_version = 1, version });
        if ((await git.Run("ls-remote", "--tags", "origin", reference)).Length > 0)
        {
            await git.Run("fetch", "--no-tags", "origin", $"{reference}:{reference}");
            var type = (await git.Run("cat-file", "-t", reference)).TrimEnd('\n', '\r');
            var target = (await git.Run("rev-parse", $"{reference}^{{commit}}")).TrimEnd('\n', '\r');
            if (type != "tag" || target != sha) throw new InvalidOperationException("Existing tag differs; refusing to move it");
            if ((await git.Run("for-each-ref", "--format=%(contents)", reference)).TrimEnd('\n') != metadata)
                throw new InvalidOperationException("Existing tag metadata differs; refusing to replace it");
            Console.WriteLine($"Already tagged: {tag}");
            return;
        }

        await git.Run("-c", "user.name=github-actions[bot]", "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com",
            "tag", "-a", tag, sha, "-m", metadata);
        await git.Run("push", "origin", reference);
        Console.WriteLine($"Created: {tag}");
    }

    [GeneratedRegex("\\A[a-f0-9]{40}\\z")]
    private static partial Regex Commit();
    [GeneratedRegex("\\A[1-9][0-9]*\\z")]
    private static partial Regex RunNumber();
    [GeneratedRegex("\\Ahttps://github\\.com/rubleuskia/foreignlanguagelearner/actions/runs/[1-9][0-9]*\\z")]
    private static partial Regex VerifiedRunUrl();
    [GeneratedRegex("\\A(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\z")]
    private static partial Regex VersionPattern();
}
