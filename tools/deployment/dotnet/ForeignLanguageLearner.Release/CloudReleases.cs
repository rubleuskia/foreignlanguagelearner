using System.Globalization;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal sealed partial class CloudReleases(string root, Func<string, string[], Task<string>>? command = null)
{
    private const string Repository = "rubleuskia/foreignlanguagelearner";
    private const string Version = @"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)";
    private static readonly JsonSerializerOptions Strict = new() { AllowDuplicateProperties = false };
    private const string InvalidTag = "Выберите версию вида v0.0.1-backend.123.";

    public async Task<List<ReleaseTag>> List()
    {
        var result = new List<ReleaseTag>();
        var refs = await Git("for-each-ref", "--sort=-creatordate",
            "--format=%(refname:short)|%(objecttype)|%(*objectname)|%(creatordate:iso8601)",
            "refs/tags/backend-*", "refs/tags/v*-backend.*");
        foreach (var line in refs.Split('\n', StringSplitOptions.RemoveEmptyEntries))
        {
            var columns = line.Split('|', 4);
            if (columns.Length != 4 || columns[1] != "tag" || !Commit().IsMatch(columns[2])) continue;
            var tag = columns[0];
            var sha = columns[2];
            var identity = Parse(tag);
            if (identity is null) continue;
            try { await Identity(tag, sha, identity); }
            catch (Exception error) when (error is JsonException or InvalidOperationException or IOException) { continue; }
            var supported = await Git("ls-tree", "--name-only", sha, "infra/alignment/bin/operator.ts",
                "infra/dotnet/ForeignLanguageLearner.Infrastructure/OperatorStack.cs");
            result.Add(new ReleaseTag(tag, sha, columns[3].Trim(), identity.Version, identity.IsLegacy, supported.Length > 0));
            if (result.Count == 100) break;
        }
        return result;
    }

    public async Task<List<ReleaseTag>> Refresh()
    {
        var remote = await Git("remote", "get-url", "origin");
        if (remote != $"git@github.com:{Repository}.git" && remote != $"https://github.com/{Repository}.git" && remote != $"https://github.com/{Repository}")
            throw new InvalidOperationException($"origin должен указывать на {Repository}");
        await Git("fetch", "--no-tags", "origin", "+refs/heads/main:refs/remotes/origin/main",
            "refs/tags/backend-*:refs/tags/backend-*", "refs/tags/v*:refs/tags/v*");
        return await List();
    }

    public async Task<VerifiedRelease> Verify(string tag)
    {
        var identity = Parse(tag) ?? throw new InvalidOperationException(InvalidTag);
        await Refresh();
        if (await Git("cat-file", "-t", $"refs/tags/{tag}") != "tag")
            throw new InvalidOperationException("Нужен аннотированный CI-тег.");
        var sha = await Git("rev-parse", $"refs/tags/{tag}^{{commit}}");
        if (!Commit().IsMatch(sha)) throw new InvalidOperationException("Некорректная ревизия версии.");
        var url = await Identity(tag, sha, identity);
        await Git("merge-base", "--is-ancestor", sha, "origin/main");
        var result = JsonSerializer.Deserialize<WorkflowRuns>(
            await Run("gh", ["api", $"repos/{Repository}/actions/workflows/ci.yml/runs?head_sha={sha}&event=push&per_page=100"]));
        foreach (var run in result?.Runs ?? [])
            if (Approves(run, identity, sha, url))
                return new VerifiedRelease(tag, sha, run.HtmlUrl!);
        throw new InvalidOperationException("Для этого тега не найден успешный push-CI основной ветки. Дождитесь окончания CI.");
    }

    private async Task<string?> Identity(string tag, string sha, Tag identity)
    {
        if (identity.IsLegacy)
        {
            if (!sha.StartsWith(identity.ShaPrefix!, StringComparison.Ordinal)) throw new InvalidOperationException("Тег не соответствует своему коммиту.");
            return null;
        }
        var data = TagMetadata.Parse(await Git("for-each-ref", "--format=%(contents)", $"refs/tags/{tag}"));
        var url = data?.CiUrl;
        if (data is null || data.SchemaVersion != 1 || data.CiRunNumber != identity.Run || data.Commit != sha || data.Version != identity.Version ||
            url is null || !RunUrl().IsMatch(url))
            throw new InvalidOperationException("Метаданные версии не соответствуют тегу и коммиту.");
        if (await Git("show", $"{sha}:backend/VERSION") != identity.Version)
            throw new InvalidOperationException("Версия тега не совпадает с backend/VERSION проверенного коммита.");
        return url;
    }

    internal static bool Approves(WorkflowRun run, Tag identity, string sha, string? url) =>
        run.RunNumber == identity.Run && run.HeadSha == sha && run.HeadBranch == "main" &&
        run.Event == "push" && run.Conclusion == "success" && run.HtmlUrl is { } candidate &&
        (identity.IsLegacy ? RunUrl().IsMatch(candidate) : candidate == url);

    public static Tag? Parse(string? name)
    {
        if (name is null) return null;
        var current = Current().Match(name);
        if (current.Success && long.TryParse(current.Groups[2].Value, NumberStyles.None, CultureInfo.InvariantCulture, out var run))
            return new Tag(current.Groups[1].Value, null, run);
        var legacy = Legacy().Match(name);
        return legacy.Success && long.TryParse(legacy.Groups[1].Value, NumberStyles.None, CultureInfo.InvariantCulture, out run)
            ? new Tag(null, legacy.Groups[2].Value, run) : null;
    }

    private async Task<string> Git(params string[] args) => (await Run("git", args)).Trim();

    private Task<string> Run(string executable, string[] arguments) =>
        command?.Invoke(executable, arguments) ?? ExternalCommand.Run(root, executable, arguments);

    public sealed record Tag(string? Version, string? ShaPrefix, long Run)
    {
        public bool IsLegacy => ShaPrefix is not null;
    }

    /// <summary>Annotation of a CI release tag: exactly these five fields, with numbers as integers and the rest as strings.</summary>
    [JsonUnmappedMemberHandling(JsonUnmappedMemberHandling.Disallow)]
    private sealed record TagMetadata
    {
        [JsonPropertyName("schema_version"), JsonRequired] public long SchemaVersion { get; init; }
        [JsonPropertyName("version"), JsonRequired] public string? Version { get; init; }
        [JsonPropertyName("commit"), JsonRequired] public string? Commit { get; init; }
        [JsonPropertyName("ci_run_number"), JsonRequired] public long CiRunNumber { get; init; }
        [JsonPropertyName("ci_url"), JsonRequired] public string? CiUrl { get; init; }

        /// <summary>Malformed JSON still fails as <see cref="JsonException"/>; well-formed JSON of another shape yields null.</summary>
        public static TagMetadata? Parse(string text)
        {
            var bytes = Encoding.UTF8.GetBytes(text);
            var reader = new Utf8JsonReader(bytes);
            while (reader.Read()) { }
            try { return JsonSerializer.Deserialize<TagMetadata>(bytes, Strict); }
            catch (JsonException) { return null; }
        }
    }

    [GeneratedRegex(@"\Av(" + Version + @")-backend\.([1-9][0-9]*)\z", RegexOptions.CultureInvariant)]
    private static partial Regex Current();

    [GeneratedRegex(@"\Abackend-([1-9][0-9]*)-([a-f0-9]{12})\z", RegexOptions.CultureInvariant)]
    private static partial Regex Legacy();

    [GeneratedRegex(@"\A[a-f0-9]{40}\z", RegexOptions.CultureInvariant)]
    private static partial Regex Commit();

    [GeneratedRegex(@"\Ahttps://github\.com/" + Repository + @"/actions/runs/[1-9][0-9]*\z", RegexOptions.CultureInvariant)]
    private static partial Regex RunUrl();
}

/// <summary>A row of <c>cloud-releases list</c>; <c>version</c> is null for legacy tags.</summary>
internal sealed record ReleaseTag(
    [property: JsonPropertyName("tag")] string Tag,
    [property: JsonPropertyName("sha")] string Sha,
    [property: JsonPropertyName("created_at")] string CreatedAt,
    [property: JsonPropertyName("version")] string? Version,
    [property: JsonPropertyName("legacy")] bool Legacy,
    [property: JsonPropertyName("operator_supported")] bool OperatorSupported);

/// <summary>Result of <c>cloud-releases verify</c>.</summary>
internal sealed record VerifiedRelease(
    [property: JsonPropertyName("tag")] string Tag,
    [property: JsonPropertyName("sha")] string Sha,
    [property: JsonPropertyName("ci_url")] string CiUrl);

/// <summary>The part of GitHub's workflow-runs listing that release verification checks.</summary>
internal sealed record WorkflowRuns([property: JsonPropertyName("workflow_runs")] IReadOnlyList<WorkflowRun>? Runs);

internal sealed record WorkflowRun
{
    [JsonPropertyName("run_number")] public long? RunNumber { get; init; }
    [JsonPropertyName("head_sha")] public string? HeadSha { get; init; }
    [JsonPropertyName("head_branch")] public string? HeadBranch { get; init; }
    [JsonPropertyName("event")] public string? Event { get; init; }
    [JsonPropertyName("conclusion")] public string? Conclusion { get; init; }
    [JsonPropertyName("html_url")] public string? HtmlUrl { get; init; }
}
