using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

/// <summary>
/// "Out of sync here" reports from the book player (operator table <c>SyncReports</c>, written by <c>POST /v1/sync-reports</c>).
/// The panel only reads them from AWS; the triage status and note of each report stay in the private <c>sync-reports.json</c>.
/// </summary>
internal static class ControlSyncReports
{
    public static readonly string[] Statuses = ["new", "investigating", "fixed", "wontfix"];

    public static async Task<SyncReportsView> Read(ControlAws aws, Discovery discovery, int days, DateTimeOffset now)
    {
        if (days is not (7 or 30 or 90 or 180)) throw new ControlError("Период: 7, 30, 90 или 180 дней.");
        var start = now.AddDays(-days).ToUnixTimeSeconds();
        var warnings = discovery.Warnings.ToList();
        var tables = ControlMonitoring.Resources(discovery, "AWS::DynamoDB::Table")
            .Where(row => row.LogicalId.StartsWith("SyncReports", StringComparison.Ordinal)).ToArray();
        var rows = new List<SyncReportRow>();
        var complete = tables.Length > 0;
        foreach (var table in tables)
        {
            try
            {
                Dictionary<string, DynamoValue>? cursor = null;
                for (var page = 0; page < 50; page++)
                {
                    var args = new List<string> { "dynamodb", "scan", "--table-name", table.Id, "--filter-expression", "#r >= :start",
                        "--projection-expression", "id, received_at, report_json", "--expression-attribute-names", """{"#r":"received_at"}""",
                        "--expression-attribute-values", JsonSerializer.Serialize(new Dictionary<string, DynamoValue> { [":start"] = DynamoValue.Number(start) }),
                        "--limit", "200", "--no-paginate" };
                    if (cursor is { Count: > 0 }) args.AddRange(["--exclusive-start-key", JsonSerializer.Serialize(cursor)]);
                    var response = await aws.Cli.Json<DynamoScan>(args.ToArray());
                    rows.AddRange((response.Items ?? []).Select(Normalize).OfType<SyncReportRow>());
                    cursor = response.LastEvaluatedKey;
                    if (cursor is not { Count: > 0 } || rows.Count >= 5000) break;
                }
                complete &= cursor is not { Count: > 0 };
            }
            catch (Exception error)
            {
                complete = false;
                warnings.Add(new SourceWarning(table.Id, ControlAws.Safe(error)));
            }
        }
        if (tables.Length == 0)
            warnings.Add(new SourceWarning("SyncReports", "Таблица отчётов не найдена: задеплойте версию бэкенда с маршрутом /v1/sync-reports."));
        return new SyncReportsView
        {
            Days = days, Reports = rows.OrderByDescending(row => row.ReceivedAt).ToArray(), Warnings = warnings,
            Complete = complete && warnings.Count == 0, CheckedAt = Stamp(),
        };
    }

    /// <summary>A stored report, or <c>null</c> for an item without a readable body (it is skipped, not shown half-empty).</summary>
    internal static SyncReportRow? Normalize(IReadOnlyDictionary<string, DynamoValue> item)
    {
        if (item.GetValueOrDefault("id")?.S is not { } id || item.GetValueOrDefault("report_json")?.S is not { } json ||
            !long.TryParse(item.GetValueOrDefault("received_at")?.N, out var received)) return null;
        try
        {
            using var document = JsonDocument.Parse(json);
            return new SyncReportRow { Id = id, ReceivedAt = received, Report = document.RootElement.Clone() };
        }
        catch (JsonException) { return null; }
    }
}

/// <summary>Local triage of sync reports in <c>sync-reports.json</c>: <c>{ "&lt;report id&gt;": { status, note, updated_at } }</c>.</summary>
internal sealed class SyncReportTriage(string directory)
{
    private readonly string path = Path.Combine(directory, "sync-reports.json");
    private readonly Lock gate = new();

    public IReadOnlyDictionary<string, SyncReportMark> Load()
    {
        lock (gate)
        {
            if (!File.Exists(path)) return new Dictionary<string, SyncReportMark>();
            return JsonSerializer.Deserialize<Dictionary<string, SyncReportMark>>(File.ReadAllText(path)) ?? [];
        }
    }

    public SyncReportMark Save(JsonObject body)
    {
        var id = Value(body, "id");
        var status = Value(body, "status");
        var note = Maybe(body, "note")?.Trim() ?? "";
        if (!Guid.TryParseExact(id, "D", out _)) throw new ControlError("Некорректный идентификатор отчёта.");
        if (!ControlSyncReports.Statuses.Contains(status, StringComparer.Ordinal)) throw new ControlError("Неизвестный статус разбора.");
        if (note.Length > 2000) throw new ControlError("Заметка длиннее 2000 символов.");
        lock (gate)
        {
            var marks = File.Exists(path) ? JsonSerializer.Deserialize<Dictionary<string, SyncReportMark>>(File.ReadAllText(path)) ?? [] : [];
            var mark = new SyncReportMark(status, note.Length == 0 ? null : note, Stamp());
            marks[id] = mark;
            Write(path, JsonSerializer.SerializeToNode(marks)!);
            return mark;
        }
    }
}

internal sealed record SyncReportMark(
    [property: JsonPropertyName("status")] string Status,
    [property: JsonPropertyName("note")] string? Note,
    [property: JsonPropertyName("updated_at")] string UpdatedAt);

/// <summary>One report: the summary the server stored and the body the app sent (see <c>SyncReports.cs</c> of the operator API).</summary>
internal sealed record SyncReportRow
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("received_at")] public required long ReceivedAt { get; init; }
    [JsonPropertyName("report")] public required JsonElement Report { get; init; }
    [JsonPropertyName("triage")] public SyncReportMark? Triage { get; init; }
}

/// <summary><c>/api/sync-reports</c>: reports of the period, newest first, with their local triage.</summary>
internal sealed record SyncReportsView : IPanelSection
{
    [JsonPropertyName("days")] public required int Days { get; init; }
    [JsonPropertyName("reports")] public required IReadOnlyList<SyncReportRow> Reports { get; init; }
    [JsonPropertyName("warnings")] public required IReadOnlyList<SourceWarning> Warnings { get; init; }
    [JsonPropertyName("complete")] public required bool Complete { get; init; }
    [JsonPropertyName("checked_at")] public required string CheckedAt { get; init; }
    [JsonPropertyName("scope")] public string Scope { get; init; } = "Отчёты из приложения за период; хранятся в DynamoDB 180 дней. Статус разбора хранится только в этой панели.";
    [JsonPropertyName("available")] public bool Available => true;

    public SyncReportsView WithTriage(IReadOnlyDictionary<string, SyncReportMark> marks) =>
        this with { Reports = Reports.Select(row => row with { Triage = marks.GetValueOrDefault(row.Id) }).ToArray() };
}
