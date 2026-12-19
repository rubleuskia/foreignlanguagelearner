using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>A Russian description of a data flag, used for system notes and the dashboard.</summary>
public sealed record FlagDescription(string Code, string Severity, string Title, string Description, string? Section);

/// <summary>Dictionary of review codes found in exam packages (flag-codes.json, embedded).</summary>
public static class FlagCodes
{
    public const string Blocker = "blocker";
    public const string Warning = "warning";
    public const string Info = "info";

    private static readonly Lazy<JsonObject> Data = new(() =>
    {
        using var stream = typeof(FlagCodes).Assembly.GetManifestResourceStream("flag-codes.json")
            ?? throw new InvalidOperationException("Missing embedded flag-codes.json");
        return JsonNode.Parse(stream)!.AsObject();
    });

    /// <summary>The whole dictionary as served by GET /v1/admin/flags.</summary>
    public static JsonObject Document => Data.Value.DeepClone().AsObject();

    /// <summary>Describes a review.quality_flags or review.pending code. Unknown codes fall back to keyword patterns.</summary>
    public static FlagDescription Flag(string code)
    {
        if (Data.Value["flags"]?[code] is JsonObject known)
            return new(code, Text(known, "severity"), Text(known, "title"), Text(known, "description"), known["section"]?.ToString());
        var lower = code.ToLowerInvariant();
        foreach (var pattern in Data.Value["patterns"]!.AsArray().Select(node => node!.AsObject()))
            if (lower.Contains(Text(pattern, "match"), StringComparison.Ordinal))
                return new(code, Text(pattern, "severity"), Text(pattern, "title"), Humanize(code), pattern["section"]?.ToString());
        return new(code, Warning, "Флаг ревью", Humanize(code), null);
    }

    public static FlagDescription SectionStatus(string status) => Lookup("section_statuses", status, Warning, "Статус раздела");
    public static FlagDescription Interpretation(string status) => Lookup("interpretation_statuses", status, Warning, "Трактовка ключа");
    public static FlagDescription AudioStatus(string status) => Lookup("audio_statuses", status, Warning, "Статус аудио");

    public static string ReviewStateTitle(string? state) =>
        state is null ? "Статус не указан" : Data.Value["review_states"]?[state]?.ToString() ?? Humanize(state);

    public static string MaxScoreSourceTitle(string status) =>
        Data.Value["max_score_source_statuses"]?[status]?.ToString() ?? Humanize(status);

    public static int Rank(string severity) => severity switch { Blocker => 0, Warning => 1, _ => 2 };

    private static FlagDescription Lookup(string group, string code, string severity, string title) =>
        Data.Value[group]?[code] is JsonObject row
            ? new(code, Text(row, "severity"), Text(row, "title"), Text(row, "description"), null)
            : new(code, severity, title, Humanize(code), null);

    private static string Text(JsonObject row, string field) => row[field]?.ToString() ?? throw new InvalidDataException($"flag-codes.json: missing {field}");
    private static string Humanize(string code) => code.Replace('_', ' ').Replace('-', ' ').Trim();
}
