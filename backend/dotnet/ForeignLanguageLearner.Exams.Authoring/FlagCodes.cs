using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>A Russian description of a data flag, used for system notes and the dashboard.</summary>
public sealed record FlagDescription(string Code, Severity Severity, string Title, string Description, string? Section);

/// <summary>The dictionary of review codes, <c>flag-codes.json</c>; served as is by <c>GET /v1/admin/flags</c>.</summary>
public sealed record FlagDictionary
{
    [JsonPropertyName("schema_version")] public required int SchemaVersion { get; init; }
    [JsonPropertyName("severities")] public required IReadOnlyList<Severity> Severities { get; init; }
    [JsonPropertyName("flags")] public required IReadOnlyDictionary<string, FlagEntry> Flags { get; init; }
    [JsonPropertyName("patterns")] public required IReadOnlyList<FlagPattern> Patterns { get; init; }
    [JsonPropertyName("review_states")] public required IReadOnlyDictionary<string, string> ReviewStates { get; init; }
    [JsonPropertyName("section_statuses")] public required IReadOnlyDictionary<string, FlagEntry> SectionStatuses { get; init; }
    [JsonPropertyName("max_score_source_statuses")] public required IReadOnlyDictionary<string, string> MaxScoreSourceStatuses { get; init; }
    [JsonPropertyName("interpretation_statuses")] public required IReadOnlyDictionary<string, FlagEntry> InterpretationStatuses { get; init; }
    [JsonPropertyName("audio_statuses")] public required IReadOnlyDictionary<string, FlagEntry> AudioStatuses { get; init; }
}

/// <summary>A known code; <c>section</c> names the section the code belongs to, if any.</summary>
public sealed record FlagEntry
{
    [JsonPropertyName("section"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Section { get; init; }
    [JsonPropertyName("severity")] public required Severity Severity { get; init; }
    [JsonPropertyName("title")] public required string Title { get; init; }
    [JsonPropertyName("description")] public required string Description { get; init; }
}

/// <summary>A keyword rule for codes that are not listed.</summary>
public sealed record FlagPattern
{
    [JsonPropertyName("match")] public required string Match { get; init; }
    [JsonPropertyName("severity")] public required Severity Severity { get; init; }
    [JsonPropertyName("title")] public required string Title { get; init; }
    [JsonPropertyName("section"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Section { get; init; }
}

/// <summary>Dictionary of review codes found in exam packages (flag-codes.json, embedded).</summary>
public static class FlagCodes
{
    private static readonly Lazy<FlagDictionary> Data = new(() =>
    {
        using var stream = typeof(FlagCodes).Assembly.GetManifestResourceStream("flag-codes.json")
            ?? throw new InvalidOperationException("Missing embedded flag-codes.json");
        return JsonSerializer.Deserialize<FlagDictionary>(stream) ?? throw new InvalidDataException("flag-codes.json is empty");
    });

    /// <summary>The whole dictionary as served by GET /v1/admin/flags.</summary>
    public static FlagDictionary Document => Data.Value;

    /// <summary>Describes a review.quality_flags or review.pending code. Unknown codes fall back to keyword patterns.</summary>
    public static FlagDescription Flag(string code)
    {
        if (Data.Value.Flags.TryGetValue(code, out var known))
            return new(code, known.Severity, known.Title, known.Description, known.Section);
        var lower = code.ToLowerInvariant();
        foreach (var pattern in Data.Value.Patterns)
            if (lower.Contains(pattern.Match, StringComparison.Ordinal))
                return new(code, pattern.Severity, pattern.Title, Humanize(code), pattern.Section);
        return new(code, Severity.Warning, "Флаг ревью", Humanize(code), null);
    }

    public static FlagDescription SectionStatus(string status) => Lookup(Data.Value.SectionStatuses, status, "Статус раздела");
    public static FlagDescription Interpretation(string status) => Lookup(Data.Value.InterpretationStatuses, status, "Трактовка ключа");
    public static FlagDescription AudioStatus(string status) => Lookup(Data.Value.AudioStatuses, status, "Статус аудио");

    public static string ReviewStateTitle(string? state) =>
        state is null ? "Статус не указан" : Data.Value.ReviewStates.GetValueOrDefault(state) ?? Humanize(state);

    public static string MaxScoreSourceTitle(string status) => Data.Value.MaxScoreSourceStatuses.GetValueOrDefault(status) ?? Humanize(status);

    public static int Rank(Severity severity) => severity switch { Severity.Blocker => 0, Severity.Warning => 1, _ => 2 };

    private static FlagDescription Lookup(IReadOnlyDictionary<string, FlagEntry> group, string code, string title) =>
        group.TryGetValue(code, out var row)
            ? new(code, row.Severity, row.Title, row.Description, null)
            : new(code, Severity.Warning, title, Humanize(code), null);

    private static string Humanize(string code) => code.Replace('_', ' ').Replace('-', ' ').Trim();
}
