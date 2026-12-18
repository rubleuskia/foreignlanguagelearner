using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal sealed partial class CloudReleases(string root, Func<string, string[], Task<string>>? command = null)
{
    private const string Repository = "rubleuskia/foreignlanguagelearner";
    private const string Version = @"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)";
    private static readonly string[] Fields = ["schema_version", "version", "commit", "ci_run_number", "ci_url"];
    private const string InvalidTag = "Выберите версию вида v0.0.1-backend.123.";

    public async Task<JsonArray> List()
    {
        var result = new JsonArray();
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
            result.Add(new JsonObject
            {
                ["tag"] = tag, ["sha"] = sha, ["created_at"] = columns[3].Trim(), ["version"] = identity.Version,
                ["legacy"] = identity.IsLegacy, ["operator_supported"] = supported.Length > 0,
            });
            if (result.Count == 100) break;
        }
        return result;
    }

    public async Task<JsonArray> Refresh()
    {
        var remote = await Git("remote", "get-url", "origin");
        if (remote != $"git@github.com:{Repository}.git" && remote != $"https://github.com/{Repository}.git" && remote != $"https://github.com/{Repository}")
            throw new InvalidOperationException($"origin должен указывать на {Repository}");
        await Git("fetch", "--no-tags", "origin", "+refs/heads/main:refs/remotes/origin/main",
            "refs/tags/backend-*:refs/tags/backend-*", "refs/tags/v*:refs/tags/v*");
        return await List();
    }

    public async Task<JsonObject> Verify(string tag)
    {
        var identity = Parse(tag) ?? throw new InvalidOperationException(InvalidTag);
        await Refresh();
        if (await Git("cat-file", "-t", $"refs/tags/{tag}") != "tag")
            throw new InvalidOperationException("Нужен аннотированный CI-тег.");
        var sha = await Git("rev-parse", $"refs/tags/{tag}^{{commit}}");
        if (!Commit().IsMatch(sha)) throw new InvalidOperationException("Некорректная ревизия версии.");
        var url = await Identity(tag, sha, identity);
        await Git("merge-base", "--is-ancestor", sha, "origin/main");
        using var result = JsonDocument.Parse(await Run("gh", ["api", $"repos/{Repository}/actions/workflows/ci.yml/runs?head_sha={sha}&event=push&per_page=100"]));
        if (result.RootElement.TryGetProperty("workflow_runs", out var runs) && runs.ValueKind == JsonValueKind.Array)
            foreach (var run in runs.EnumerateArray())
                if (Approves(run, identity, sha, url))
                    return new JsonObject { ["tag"] = tag, ["sha"] = sha, ["ci_url"] = Text(run, "html_url") };
        throw new InvalidOperationException("Для этого тега не найден успешный push-CI основной ветки. Дождитесь окончания CI.");
    }

    private async Task<string?> Identity(string tag, string sha, Tag identity)
    {
        if (identity.IsLegacy)
        {
            if (!sha.StartsWith(identity.ShaPrefix!, StringComparison.Ordinal)) throw new InvalidOperationException("Тег не соответствует своему коммиту.");
            return null;
        }
        using var metadata = JsonDocument.Parse(await Git("for-each-ref", "--format=%(contents)", $"refs/tags/{tag}"));
        var data = metadata.RootElement;
        var url = Text(data, "ci_url");
        if (data.ValueKind != JsonValueKind.Object || data.EnumerateObject().Count() != Fields.Length ||
            Fields.Any(field => !data.TryGetProperty(field, out _)) || Number(data, "schema_version") != 1 ||
            Number(data, "ci_run_number") != identity.Run || Text(data, "commit") != sha || Text(data, "version") != identity.Version ||
            url is null || !RunUrl().IsMatch(url))
            throw new InvalidOperationException("Метаданные версии не соответствуют тегу и коммиту.");
        if (await Git("show", $"{sha}:backend/VERSION") != identity.Version)
            throw new InvalidOperationException("Версия тега не совпадает с backend/VERSION проверенного коммита.");
        return url;
    }

    internal static bool Approves(JsonElement run, Tag identity, string sha, string? url) =>
        Number(run, "run_number") == identity.Run && Text(run, "head_sha") == sha && Text(run, "head_branch") == "main" &&
        Text(run, "event") == "push" && Text(run, "conclusion") == "success" && Text(run, "html_url") is { } candidate &&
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

    private static string? Text(JsonElement node, string key) =>
        node.ValueKind == JsonValueKind.Object && node.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.String ? value.GetString() : null;

    private static long? Number(JsonElement node, string key) => node.ValueKind == JsonValueKind.Object && node.TryGetProperty(key, out var value) &&
        value.ValueKind == JsonValueKind.Number && value.TryGetInt64(out var number) ? number : null;

    private async Task<string> Git(params string[] args) => (await Run("git", args)).Trim();

    private Task<string> Run(string executable, string[] arguments) =>
        command?.Invoke(executable, arguments) ?? ExternalCommand.Run(root, executable, arguments);

    public sealed record Tag(string? Version, string? ShaPrefix, long Run)
    {
        public bool IsLegacy => ShaPrefix is not null;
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
