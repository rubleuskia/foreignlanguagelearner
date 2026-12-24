using System.Text.Json;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Release;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

/// <summary>
/// Feedback from the app settings (operator table <c>Feedback</c>, written by <c>POST /v1/feedback</c>; attribute names are shared with
/// <c>Feedback.cs</c> of the operator API). The panel lists the messages and writes the answer, which the author then sees in the app.
/// </summary>
internal static class ControlFeedback
{
    public const int MaximumAnswer = 4000;

    public static async Task<FeedbackPanel> Read(ControlAws aws, Discovery discovery)
    {
        var warnings = discovery.Warnings.ToList();
        var rows = new List<FeedbackRow>();
        var complete = false;
        if (Table(discovery) is not { } table)
            warnings.Add(new SourceWarning("Feedback", "Таблица отзывов не найдена: задеплойте версию бэкенда с маршрутом /v1/feedback."));
        else
            try
            {
                Dictionary<string, DynamoValue>? cursor = null;
                for (var page = 0; page < 50; page++)
                {
                    // Only messages have a status; the filter skips the per-person items that hold the pending places.
                    var args = new List<string> { "dynamodb", "scan", "--table-name", table, "--consistent-read",
                        "--filter-expression", "attribute_exists(#s)", "--expression-attribute-names", """{"#s":"status"}""", "--no-paginate" };
                    if (cursor is { Count: > 0 }) args.AddRange(["--exclusive-start-key", JsonSerializer.Serialize(cursor)]);
                    var response = await aws.Cli.Json<DynamoScan>(args.ToArray());
                    rows.AddRange((response.Items ?? []).Select(Normalize).OfType<FeedbackRow>());
                    cursor = response.LastEvaluatedKey;
                    if (cursor is not { Count: > 0 }) break;
                }
                complete = cursor is not { Count: > 0 };
            }
            catch (Exception error) { warnings.Add(new SourceWarning(table, ControlAws.Safe(error))); }
        return new FeedbackPanel
        {
            // The longest waiting message first, then the answered ones from the latest answer.
            Items = rows.Where(row => row.Pending).OrderBy(row => row.CreatedAt)
                .Concat(rows.Where(row => !row.Pending).OrderByDescending(row => row.AnsweredAt)).ToArray(),
            Warnings = warnings, Complete = complete && warnings.Count == 0, CheckedAt = Stamp(),
        };
    }

    public static async Task<FeedbackAnswered> Answer(ControlAws aws, Discovery discovery, FeedbackAnswer answer, DateTimeOffset now)
    {
        var text = answer.Checked();
        var table = Table(discovery) ?? throw new ControlError("Таблица отзывов не найдена.");
        await aws.Identity();
        var answered = now.ToUnixTimeSeconds();
        try { await aws.Cli.Run("dynamodb", "transact-write-items", "--transact-items", JsonSerializer.Serialize(AnswerTransaction(table, answer.Owner, answer.Id, text, answered))); }
        catch (ExternalCommandException error) when (error.Diagnostic.Contains("ConditionalCheckFailed", StringComparison.Ordinal))
        {
            throw new ControlError("На этот отзыв уже ответили. Обновите список.");
        }
        return new FeedbackAnswered(answer.Id, text, answered);
    }

    /// <summary>Stores the answer and gives the author's pending place back in one transaction; an answered message is not answered again.</summary>
    internal static IReadOnlyList<DynamoTransactItem> AnswerTransaction(string table, string owner, string id, string answer, long now) =>
    [
        new(new DynamoUpdate
        {
            TableName = table, Key = Key(owner, id), UpdateExpression = "SET #s = :answered, answer = :answer, answered_at = :now",
            ConditionExpression = "#s = :pending", ExpressionAttributeNames = new() { ["#s"] = "status" },
            ExpressionAttributeValues = new()
            {
                [":answered"] = Text("answered"), [":pending"] = Text("pending"), [":answer"] = Text(answer), [":now"] = DynamoValue.Number(now),
            },
        }),
        new(new DynamoUpdate
        {
            TableName = table, Key = Key(owner, "pending"), UpdateExpression = "DELETE feedback_ids :ids",
            ExpressionAttributeValues = new() { [":ids"] = new DynamoValue { StringSet = [id] } },
        }),
    ];

    /// <summary>A stored message, or <c>null</c> for an item without the required fields.</summary>
    internal static FeedbackRow? Normalize(IReadOnlyDictionary<string, DynamoValue> item)
    {
        if (item.GetValueOrDefault("owner")?.S is not { } owner || item.GetValueOrDefault("id")?.S is not { } id ||
            item.GetValueOrDefault("text")?.S is not { } text || item.GetValueOrDefault("status")?.S is not { } status ||
            !long.TryParse(item.GetValueOrDefault("created_at")?.N, out var created)) return null;
        var client = item.GetValueOrDefault("client")?.M;
        string? Client(string name) => client?.GetValueOrDefault(name)?.S;
        return new FeedbackRow
        {
            Owner = owner, Id = id, Text = text, Status = status, CreatedAt = created, Answer = item.GetValueOrDefault("answer")?.S,
            AnsweredAt = long.TryParse(item.GetValueOrDefault("answered_at")?.N, out var answered) ? answered : null,
            AppVersion = Client("app_version"), Os = Client("os"), Device = Client("device"), Locale = Client("locale"),
        };
    }

    private static string? Table(Discovery discovery) => ControlMonitoring.Resources(discovery, "AWS::DynamoDB::Table")
        .FirstOrDefault(row => row.LogicalId.StartsWith("Feedback", StringComparison.Ordinal))?.Id;

    private static Dictionary<string, DynamoValue> Key(string owner, string id) => new() { ["owner"] = Text(owner), ["id"] = Text(id) };
    private static DynamoValue Text(string value) => new() { S = value };
}

/// <summary>Body of <c>POST /api/feedback-answer</c>.</summary>
internal sealed record FeedbackAnswer
{
    [JsonPropertyName("owner"), JsonRequired] public required string Owner { get; init; }
    [JsonPropertyName("id"), JsonRequired] public required string Id { get; init; }
    [JsonPropertyName("answer"), JsonRequired] public required string Answer { get; init; }

    /// <summary>The trimmed answer, after checking every field.</summary>
    public string Checked()
    {
        if (string.IsNullOrWhiteSpace(Owner) || !Guid.TryParseExact(Id, "D", out _)) throw new ControlError("Некорректный идентификатор отзыва.");
        var text = Answer?.Trim() ?? "";
        if (text.Length == 0) throw new ControlError("Введите ответ.");
        return text.Length <= ControlFeedback.MaximumAnswer ? text : throw new ControlError($"Ответ длиннее {ControlFeedback.MaximumAnswer} символов.");
    }
}

internal sealed record FeedbackAnswered(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("answer")] string Answer,
    [property: JsonPropertyName("answered_at")] long AnsweredAt);

internal sealed record FeedbackRow
{
    [JsonPropertyName("owner")] public required string Owner { get; init; }
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("text")] public required string Text { get; init; }
    [JsonPropertyName("status")] public required string Status { get; init; }
    [JsonPropertyName("created_at")] public required long CreatedAt { get; init; }
    [JsonPropertyName("answer")] public string? Answer { get; init; }
    [JsonPropertyName("answered_at")] public long? AnsweredAt { get; init; }
    [JsonPropertyName("app_version")] public string? AppVersion { get; init; }
    [JsonPropertyName("os")] public string? Os { get; init; }
    [JsonPropertyName("device")] public string? Device { get; init; }
    [JsonPropertyName("locale")] public string? Locale { get; init; }
    [JsonIgnore] public bool Pending => Status == "pending";
}

/// <summary><c>/api/feedback</c>: every message, pending ones first.</summary>
internal sealed record FeedbackPanel : IPanelSection
{
    [JsonPropertyName("items")] public required IReadOnlyList<FeedbackRow> Items { get; init; }
    [JsonPropertyName("warnings")] public required IReadOnlyList<SourceWarning> Warnings { get; init; }
    [JsonPropertyName("complete")] public required bool Complete { get; init; }
    [JsonPropertyName("checked_at")] public required string CheckedAt { get; init; }
    [JsonPropertyName("available")] public bool Available => true;
}
