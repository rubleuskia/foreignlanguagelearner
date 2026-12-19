using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Release;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlMonitoring(ControlConfig config, ControlAws aws)
{
    private static readonly HashSet<string> Terminal = ["succeeded", "succeeded_with_review", "failed", "cancelled", "expired"];

    public async Task<Discovery> Discover()
    {
        var snapshot = (await aws.Snapshot()).Where(row => config.ExpectedStacks().Contains(row.Name)).ToArray();
        var observed = snapshot.Select(row => (row.Name, row.Status, row.Outputs)).ToList();
        var result = new List<ProjectResource>();
        var warnings = new List<SourceWarning>();
        foreach (var name in new[] { "ForeignLanguageLearnerBookLibrary-prod", "CDKToolkit" })
        {
            try
            {
                if (await aws.Stack(name) is { } stack)
                    observed.Add((name, Required(stack.StackStatus, "StackStatus"), ControlAws.Outputs(stack)));
            }
            catch (Exception error) { Warn(warnings, name, error); }
        }
        foreach (var (name, status, outputs) in observed.Where(row => row.Status != "NOT_DEPLOYED"))
        {
            try
            {
                foreach (var row in await aws.Resources(name))
                {
                    if (row.PhysicalResourceId is not { } physical) continue;
                    result.Add(new ProjectResource(name, Required(row.LogicalResourceId, "LogicalResourceId"), Required(row.ResourceType, "ResourceType"), physical));
                }
            }
            catch (Exception error) { Warn(warnings, name, error); }
            foreach (var key in new[] { "BookLibraryBucket", "BookAlignmentBucket" })
                if (outputs.GetValueOrDefault(key) is { } bucket && !result.Any(row => row.Id == bucket && row.Type == "AWS::S3::Bucket"))
                    result.Add(new ProjectResource(name, key, "AWS::S3::Bucket", bucket));
        }
        return new Discovery(snapshot, result, warnings, Stamp());
    }

    public async Task<StorageView> Storage(Discovery discovery, string? bucket, string? cursor, string prefix)
    {
        var buckets = Resources(discovery, "AWS::S3::Bucket").GroupBy(row => row.Id, StringComparer.Ordinal).Select(group => group.Last()).ToArray();
        var selected = Select(buckets, bucket, "Этот bucket не относится к ресурсам проекта.");
        if (prefix.Length > 1024 || cursor?.Length > 8192) throw new ControlError("Некорректный префикс или страница S3.");
        var result = new StorageView { Buckets = buckets, Bucket = selected, Files = [], CheckedAt = Stamp(), Warnings = discovery.Warnings };
        if (selected is null) return result;
        var args = new List<string> { "s3api", "list-objects-v2", "--bucket", selected.Id, "--prefix", prefix,
            "--max-items", "100", "--page-size", "100" };
        if (cursor is { Length: > 0 }) args.AddRange(["--starting-token", cursor]);
        var page = await aws.Cli.Json<S3Listing>(args.ToArray());
        var files = (page.Contents ?? []).Select(item => new StoredFile(Required(item.Key, "Key"), item.Size,
            ControlAws.Date(Required(item.LastModified, "LastModified")), item.StorageClass ?? "STANDARD")).ToArray();
        return result with
        {
            Files = files, Cursor = page.NextToken, PageBytes = files.Sum(row => row.Bytes ?? 0),
            Scope = "Текущие версии объектов; сумма относится к этой странице. Старые версии также могут занимать место.",
        };
    }

    public async Task<CostsView> Costs(DateTimeOffset now)
    {
        await aws.Identity();
        var start = new DateOnly(now.Year, now.Month, 1).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var end = DateOnly.FromDateTime(now.UtcDateTime).AddDays(1).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var warnings = new List<SourceWarning>();
        var result = new CostsView { Start = start, EndExclusive = end, CheckedAt = Stamp(), Warnings = warnings };
        try
        {
            var filter = JsonSerializer.Serialize(new CostFilter(new CostDimension("LINKED_ACCOUNT", [config.Account])));
            var totals = new Dictionary<string, decimal>();
            var days = new Dictionary<string, decimal>();
            var units = new HashSet<string>();
            var estimated = false;
            string? token = null;
            do
            {
                var args = new List<string> { "ce", "get-cost-and-usage", "--time-period", $"Start={start},End={end}", "--granularity", "DAILY",
                    "--metrics", "UnblendedCost", "--group-by", "Type=DIMENSION,Key=SERVICE", "--filter", filter, "--no-paginate" };
                if (token is not null) args.AddRange(["--next-page-token", token]);
                var page = await aws.Global.Json<CostAndUsage>(args.ToArray());
                token = page.NextPageToken;
                foreach (var period in page.ResultsByTime ?? [])
                {
                    estimated |= period.Estimated == true;
                    var date = period.TimePeriod.Start;
                    foreach (var item in period.Groups ?? [])
                    {
                        var metric = item.Metrics["UnblendedCost"];
                        var amount = decimal.Parse(Required(metric.Amount, "Amount"), NumberStyles.Float, CultureInfo.InvariantCulture);
                        var currency = Required(metric.Unit, "Unit");
                        units.Add(currency);
                        var service = item.Keys[0];
                        totals[service] = totals.GetValueOrDefault(service) + amount;
                        days[date] = days.GetValueOrDefault(date) + amount;
                    }
                }
            } while (token is not null);
            if (units.Count > 1) throw new ControlError("Cost Explorer вернул разные валюты.");
            result = result with
            {
                Currency = units.SingleOrDefault() ?? "USD", Total = totals.Count > 0 ? Money(totals.Values.Sum()) : null, Estimated = estimated,
                Services = totals.OrderByDescending(row => row.Value).Select(row => new ServiceCost(row.Key, Money(row.Value))).ToArray(),
                Daily = days.OrderBy(row => row.Key).Select(row => new DailyCost(row.Key, Money(row.Value))).ToArray(),
                Metric = "UnblendedCost",
            };
        }
        catch (Exception error) { Warn(warnings, "Cost Explorer", error); }
        try
        {
            var state = await aws.Global.Json<AccountPlanState>("freetier", "get-account-plan-state");
            if (Required(state.AccountId, "accountId") != config.Account) throw new ControlError("Сведения о плане относятся к другому проекту.");
            result = result with
            {
                Plan = new AccountPlan(state.AccountPlanType, state.AccountPlanStatus, Text(state.AccountPlanRemainingCredits?.Amount),
                    state.AccountPlanRemainingCredits?.Unit, state.AccountPlanExpirationDate),
            };
        }
        catch (Exception error) { Warn(warnings, "AWS plan", error); }
        if (warnings.Count > 0 && result.Total is null && result.Plan is null)
            result = result with { Available = false, Error = "Данные расходов и плана недоступны." };
        return result;
    }

    public async Task<AlignmentView> Alignment(Discovery discovery, int days, DateTimeOffset now)
    {
        if (days is not (7 or 30 or 90)) throw new ControlError("Период: 7, 30 или 90 дней.");
        var start = now.AddDays(-days).ToUnixTimeSeconds();
        var end = now.ToUnixTimeSeconds();
        var sources = new List<AlignmentSource>();
        var warnings = discovery.Warnings.ToList();
        var tables = Resources(discovery, "AWS::DynamoDB::Table").Where(row => row.Stack.Contains("Alignment", StringComparison.Ordinal) &&
            (row.LogicalId.Contains("JobsTable", StringComparison.Ordinal) || row.LogicalId.Contains("Requests", StringComparison.Ordinal))).ToArray();
        var rows = new List<AlignmentRow>();
        string[] fields = ["job_id", "title", "language", "status", "stage", "progress", "created_at", "updated_at", "completed_at", "worker_claimed_at",
            "attempts", "history", "size_bytes", "expected_audio_bytes", "expected_text_bytes", "start_requested_at", "error_code"];
        var names = fields.Select((field, index) => KeyValuePair.Create($"#f{index}", field)).ToDictionary();
        var values = new Dictionary<string, DynamoValue> { [":start"] = DynamoValue.Number(start), [":end"] = DynamoValue.Number(end) };
        foreach (var table in tables)
        {
            var name = table.Id;
            var count = 0;
            try
            {
                Dictionary<string, DynamoValue>? cursor = null;
                for (var index = 0; index < 50; index++)
                {
                    var args = new List<string> { "dynamodb", "scan", "--table-name", name, "--filter-expression", "attribute_exists(#f0) AND #f6 BETWEEN :start AND :end",
                        "--projection-expression", string.Join(", ", names.Keys), "--expression-attribute-names", JsonSerializer.Serialize(names),
                        "--expression-attribute-values", JsonSerializer.Serialize(values), "--limit", "200", "--no-paginate" };
                    if (cursor is { Count: > 0 }) args.AddRange(["--exclusive-start-key", JsonSerializer.Serialize(cursor)]);
                    var response = await aws.Cli.Json<DynamoScan>(args.ToArray());
                    foreach (var item in response.Items ?? [])
                    {
                        rows.Add(Normalize(item, name, end));
                        count++;
                    }
                    cursor = response.LastEvaluatedKey;
                    if (cursor is not { Count: > 0 } || count >= 10000) break;
                }
                sources.Add(new AlignmentSource(name, cursor is not { Count: > 0 }, count));
            }
            catch (Exception error) { Warn(warnings, name, error); }
        }
        var durations = rows.Where(row => Terminal.Contains(row.Status)).Select(row => row.RuntimeSeconds).OfType<long>().Order().ToArray();
        return new AlignmentView
        {
            Days = days, Start = start, End = end, Requests = rows.Count, Executions = rows.Sum(row => row.Attempts),
            Statuses = rows.GroupBy(row => row.Status).ToDictionary(group => group.Key, group => group.Count()),
            InputBytes = rows.Sum(row => row.InputBytes ?? 0), MeanRuntimeSeconds = durations.Length == 0 ? null : durations.Average(),
            P95RuntimeSeconds = durations.Length == 0 ? null : durations[(int)Math.Ceiling(0.95 * durations.Length) - 1],
            DurationSamples = durations.Length, Jobs = rows.OrderByDescending(row => row.CreatedAt).Take(200).ToArray(),
            Sources = sources, Warnings = warnings, Complete = tables.Length > 0 && warnings.Count == 0 && sources.All(item => item.Complete),
            CheckedAt = Stamp(),
        };
    }

    public async Task<List<ApiRoute>> Routes(Discovery discovery)
    {
        var routes = new List<ApiRoute>();
        foreach (var api in Resources(discovery, "AWS::ApiGatewayV2::Api"))
            routes.AddRange(((await aws.Cli.Json<ApiRoutes>("apigatewayv2", "get-routes", "--api-id", api.Id)).Items ?? []).Where(row => row.RouteKey != "$default"));
        return routes;
    }

    public async Task<ErrorsView> Errors(Discovery discovery, string? group, string? cursor, int hours, DateTimeOffset now)
    {
        if (hours is not (1 or 24 or 168 or 720) || cursor?.Length > 8192) throw new ControlError("Некорректный период или страница логов.");
        var start = now.AddHours(-hours);
        var warnings = discovery.Warnings.ToList();
        var metrics = new List<ApiErrorMetrics>();
        foreach (var api in Resources(discovery, "AWS::ApiGatewayV2::Api"))
        {
            var name = api.Id;
            try
            {
                var sums = new List<double?>();
                foreach (var metric in new[] { "Count", "5xx" })
                {
                    var response = await aws.Cli.Json<MetricStatistics>("cloudwatch", "get-metric-statistics", "--namespace", "AWS/ApiGateway", "--metric-name", metric,
                        "--dimensions", $"Name=ApiId,Value={name}", "--start-time", start.ToString("O"), "--end-time", now.ToString("O"), "--period", "3600", "--statistics", "Sum");
                    var points = response.Datapoints ?? [];
                    sums.Add(points.Count > 0 ? points.Sum(point => point.Sum) : null);
                }
                metrics.Add(new ApiErrorMetrics(name, sums[0], sums[1]));
            }
            catch (Exception error) { Warn(warnings, name, error); }
        }
        var groups = Resources(discovery, "AWS::Logs::LogGroup").OrderBy(row => !row.LogicalId.Contains("AccessLogs", StringComparison.Ordinal)).ThenBy(row => row.LogicalId).ToArray();
        var selected = Select(groups, group, "Эта группа логов не относится к проекту.");
        var events = new List<LogEntry>();
        string? next = null;
        if (selected is not null)
        {
            var name = selected.Id;
            var access = selected.LogicalId.Contains("AccessLogs", StringComparison.Ordinal);
            var args = new List<string> { "logs", "filter-log-events", "--log-group-name", name, "--start-time", start.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture),
                "--end-time", now.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture), "--limit", "50", "--no-paginate", "--filter-pattern",
                access ? "%5[0-9][0-9]%" : "%ERROR|Exception|Traceback|_error|_failed|_retry|timed out|Error%" };
            if (cursor is { Length: > 0 }) args.AddRange(["--next-token", cursor]);
            try
            {
                var response = await aws.Cli.Json<LogEvents>(args.ToArray());
                next = response.NextToken;
                foreach (var item in response.Events ?? [])
                {
                    var message = Required(item.Message, "message");
                    if (access)
                    {
                        try { if (JsonSerializer.Deserialize<AccessLogLine>(message)?.Status is not (>= 500 and <= 599)) continue; }
                        catch (JsonException) { continue; }
                    }
                    events.Add(new LogEntry(item.Timestamp, item.LogStreamName, Redact(message), Required(item.EventId, "eventId")));
                }
            }
            catch (Exception error) { Warn(warnings, name, error); }
        }
        return new ErrorsView(hours, metrics, groups, selected, events.OrderByDescending(row => row.Timestamp).ToArray(), next, warnings, Stamp());
    }

    internal static AlignmentRow Normalize(IReadOnlyDictionary<string, DynamoValue> row, string table, long now)
    {
        var status = Text(row, "status") ?? "unknown";
        var history = (row.GetValueOrDefault("history")?.L ?? []).Select(item => item.M).OfType<Dictionary<string, DynamoValue>>().ToArray();
        var start = Number(row, "worker_claimed_at") ?? history.Where(h => Text(h, "status") == "downloading").Select(h => Number(h, "at")).FirstOrDefault();
        var queued = history.Where(h => Text(h, "status") == "queued").Select(h => Number(h, "at")).FirstOrDefault() ?? Number(row, "start_requested_at");
        var end = Number(row, "completed_at") ?? (Terminal.Contains(status) ? Number(row, "updated_at") : now);
        var size = Number(row, "size_bytes");
        if (size is null && Number(row, "expected_audio_bytes") is { } audio) size = audio + (Number(row, "expected_text_bytes") ?? 0);
        var id = Text(row, "job_id") ?? throw new ControlError("Отсутствует поле job_id.");
        return new AlignmentRow
        {
            JobId = id, Table = table, Title = Text(row, "title") ?? $"Alignment {id[..Math.Min(10, id.Length)]}", Language = Text(row, "language"),
            Status = status, Stage = Text(row, "stage"), Progress = Number(row, "progress"), CreatedAt = Number(row, "created_at") ?? 0, InputBytes = size,
            InputKind = row.ContainsKey("size_bytes") ? "ZIP" : "Аудио + текст", Attempts = Number(row, "attempts") ?? (start is not null ? 1 : 0),
            RuntimeSeconds = start is not null && end >= start ? end - start : null,
            QueueSeconds = start is not null && queued is not null ? Math.Max(0, start.Value - queued.Value) : null, ErrorCode = Text(row, "error_code"),
        };
    }

    internal static string Redact(string value, int limit = 16000)
    {
        value = Regex.Replace(value, @"\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", "[JWT REDACTED]");
        value = Regex.Replace(value, @"\b(?:AKIA|ASIA)[A-Z0-9]{16}\b", "[AWS KEY REDACTED]");
        value = Regex.Replace(value, @"\bsk-[A-Za-z0-9_-]{12,}", "[API KEY REDACTED]");
        value = Regex.Replace(value, """(?i)(Bearer\s+)[^\s"',}]+""", "$1[REDACTED]");
        value = Regex.Replace(value, """(?i)([?&]X-Amz-[^=\s]+)=([^&\s"']+)""", "$1=[REDACTED]");
        value = Regex.Replace(value, """(?i)("?(?:access_?token|refresh_?token|password|client_?secret|secret_?access_?key|session_?token|api_?key)"?\s*[:=]\s*")[^"]*""" + "\"", "$1[REDACTED]\"");
        return value[..Math.Min(limit, value.Length)];
    }

    internal static IEnumerable<ProjectResource> Resources(Discovery discovery, string type) => discovery.Resources.Where(row => row.Type == type);
    private static ProjectResource? Select(ProjectResource[] choices, string? id, string error) =>
        id is { Length: > 0 } ? choices.FirstOrDefault(row => row.Id == id) ?? throw new ControlError(error) : choices.FirstOrDefault();
    private static void Warn(List<SourceWarning> warnings, string source, Exception error) => warnings.Add(new SourceWarning(source, ControlAws.Safe(error)));
    /// <summary>The credit amount as AWS wrote it: a string as is, a number in its original notation.</summary>
    private static string? Text(JsonElement? value) => value is not { } element || element.ValueKind == JsonValueKind.Null ? null
        : element.ValueKind == JsonValueKind.String ? element.GetString() : element.GetRawText();
    private static string Money(decimal value) => value.ToString(CultureInfo.InvariantCulture);
    /// <summary>A string attribute (<c>S</c>) of an alignment record.</summary>
    private static string? Text(IReadOnlyDictionary<string, DynamoValue> row, string name) => row.GetValueOrDefault(name)?.S;
    /// <summary>An integer attribute, stored as a DynamoDB number or as a numeric string.</summary>
    private static long? Number(IReadOnlyDictionary<string, DynamoValue> row, string name) => row.GetValueOrDefault(name) is { } value &&
        long.TryParse(value.N ?? value.S, NumberStyles.Integer, CultureInfo.InvariantCulture, out var number) ? number : null;
}

/// <summary>A panel section that can report that its data source is unavailable; such results are cached for a shorter time.</summary>
internal interface IPanelSection
{
    bool Available { get; }
}

/// <summary>Resources of the expected stacks, cached and shared by the monitoring sections.</summary>
internal sealed record Discovery(
    [property: JsonPropertyName("stacks")] IReadOnlyList<StackSnapshot> Stacks,
    [property: JsonPropertyName("resources")] IReadOnlyList<ProjectResource> Resources,
    [property: JsonPropertyName("warnings")] IReadOnlyList<SourceWarning> Warnings,
    [property: JsonPropertyName("checked_at")] string CheckedAt);

internal sealed record ProjectResource(
    [property: JsonPropertyName("stack")] string Stack,
    [property: JsonPropertyName("logical_id")] string LogicalId,
    [property: JsonPropertyName("type")] string Type,
    [property: JsonPropertyName("id")] string Id);

internal sealed record SourceWarning([property: JsonPropertyName("source")] string Source, [property: JsonPropertyName("error")] string Error);

/// <summary><c>/api/storage</c>: the project's buckets and one page of the selected bucket.</summary>
internal sealed record StorageView : IPanelSection
{
    [JsonPropertyName("buckets")] public required IReadOnlyList<ProjectResource> Buckets { get; init; }
    [JsonPropertyName("bucket")] public ProjectResource? Bucket { get; init; }
    [JsonPropertyName("files")] public required IReadOnlyList<StoredFile> Files { get; init; }
    [JsonPropertyName("cursor")] public string? Cursor { get; init; }
    [JsonPropertyName("checked_at")] public required string CheckedAt { get; init; }
    [JsonPropertyName("warnings")] public required IReadOnlyList<SourceWarning> Warnings { get; init; }
    [JsonPropertyName("page_bytes"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? PageBytes { get; init; }
    [JsonPropertyName("scope"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Scope { get; init; }
    [JsonPropertyName("available")] public bool Available => true;
}

internal sealed record StoredFile(
    [property: JsonPropertyName("key")] string Key,
    [property: JsonPropertyName("bytes")] long? Bytes,
    [property: JsonPropertyName("modified_at")] string ModifiedAt,
    [property: JsonPropertyName("storage_class")] string StorageClass);

/// <summary><c>/api/costs</c>: month-to-date Cost Explorer totals and the AWS plan state.</summary>
internal sealed record CostsView : IPanelSection
{
    [JsonPropertyName("total")] public string? Total { get; init; }
    [JsonPropertyName("services")] public IReadOnlyList<ServiceCost> Services { get; init; } = [];
    [JsonPropertyName("daily")] public IReadOnlyList<DailyCost> Daily { get; init; } = [];
    [JsonPropertyName("currency")] public string Currency { get; init; } = "USD";
    [JsonPropertyName("estimated")] public bool Estimated { get; init; }
    [JsonPropertyName("start")] public required string Start { get; init; }
    [JsonPropertyName("end_exclusive")] public required string EndExclusive { get; init; }
    [JsonPropertyName("checked_at")] public required string CheckedAt { get; init; }
    [JsonPropertyName("warnings")] public required IReadOnlyList<SourceWarning> Warnings { get; init; }
    [JsonPropertyName("plan")] public AccountPlan? Plan { get; init; }
    [JsonPropertyName("scope")] public string Scope { get; init; } = "Выбранный проект AWS. Оплата OpenAI сюда не входит.";
    [JsonPropertyName("note")] public string Note { get; init; } = "Cost Explorer обновляется с задержкой. Кэш — 15 минут.";
    [JsonPropertyName("metric"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Metric { get; init; }
    [JsonPropertyName("available")] public bool Available { get; init; } = true;
    [JsonPropertyName("error"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Error { get; init; }
}

internal sealed record ServiceCost([property: JsonPropertyName("name")] string Name, [property: JsonPropertyName("amount")] string Amount);

internal sealed record DailyCost([property: JsonPropertyName("date")] string Date, [property: JsonPropertyName("amount")] string Amount);

internal sealed record AccountPlan(
    [property: JsonPropertyName("type")] string? Type,
    [property: JsonPropertyName("status")] string? Status,
    [property: JsonPropertyName("remaining_credits")] string? RemainingCredits,
    [property: JsonPropertyName("currency")] string? Currency,
    [property: JsonPropertyName("expires_at")] string? ExpiresAt);

/// <summary>Cost Explorer <c>--filter</c> limiting costs to the selected project.</summary>
internal sealed record CostFilter([property: JsonPropertyName("Dimensions")] CostDimension Dimensions);

internal sealed record CostDimension(
    [property: JsonPropertyName("Key")] string Key,
    [property: JsonPropertyName("Values")] IReadOnlyList<string> Values);

/// <summary><c>/api/alignment-usage</c>: alignment jobs of the period read from the alignment tables.</summary>
internal sealed record AlignmentView : IPanelSection
{
    [JsonPropertyName("days")] public required int Days { get; init; }
    [JsonPropertyName("start")] public required long Start { get; init; }
    [JsonPropertyName("end")] public required long End { get; init; }
    [JsonPropertyName("requests")] public required int Requests { get; init; }
    [JsonPropertyName("executions")] public required long Executions { get; init; }
    [JsonPropertyName("statuses")] public required IReadOnlyDictionary<string, int> Statuses { get; init; }
    [JsonPropertyName("input_bytes")] public required long InputBytes { get; init; }
    [JsonPropertyName("mean_runtime_seconds")] public double? MeanRuntimeSeconds { get; init; }
    [JsonPropertyName("p95_runtime_seconds")] public long? P95RuntimeSeconds { get; init; }
    [JsonPropertyName("duration_samples")] public required int DurationSamples { get; init; }
    [JsonPropertyName("jobs")] public required IReadOnlyList<AlignmentRow> Jobs { get; init; }
    [JsonPropertyName("sources")] public required IReadOnlyList<AlignmentSource> Sources { get; init; }
    [JsonPropertyName("warnings")] public required IReadOnlyList<SourceWarning> Warnings { get; init; }
    [JsonPropertyName("complete")] public required bool Complete { get; init; }
    [JsonPropertyName("checked_at")] public required string CheckedAt { get; init; }
    [JsonPropertyName("scope")] public string Scope { get; init; } = "Задачи за выбранный период, сохранившиеся в DynamoDB.";
    [JsonPropertyName("duration_note")] public string DurationNote { get; init; } =
        "Время от первого захвата worker до завершения, включая повторы; ожидание очереди показано отдельно.";
    [JsonPropertyName("available")] public bool Available => true;
}

internal sealed record AlignmentSource(
    [property: JsonPropertyName("table")] string Table,
    [property: JsonPropertyName("complete")] bool Complete,
    [property: JsonPropertyName("records")] int Records);

/// <summary>One alignment job as shown in the panel, normalized from the job records of either alignment table.</summary>
internal sealed record AlignmentRow
{
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    [JsonPropertyName("table")] public required string Table { get; init; }
    [JsonPropertyName("title")] public required string Title { get; init; }
    [JsonPropertyName("language")] public string? Language { get; init; }
    [JsonPropertyName("status")] public required string Status { get; init; }
    [JsonPropertyName("stage")] public string? Stage { get; init; }
    [JsonPropertyName("progress")] public long? Progress { get; init; }
    [JsonPropertyName("created_at")] public required long CreatedAt { get; init; }
    [JsonPropertyName("input_bytes")] public long? InputBytes { get; init; }
    [JsonPropertyName("input_kind")] public required string InputKind { get; init; }
    [JsonPropertyName("attempts")] public required long Attempts { get; init; }
    [JsonPropertyName("runtime_seconds")] public long? RuntimeSeconds { get; init; }
    [JsonPropertyName("queue_seconds")] public long? QueueSeconds { get; init; }
    [JsonPropertyName("error_code")] public string? ErrorCode { get; init; }
}

/// <summary><c>/api/errors</c>: API Gateway 5xx counters and one page of error events of the selected log group.</summary>
internal sealed record ErrorsView(
    [property: JsonPropertyName("hours")] int Hours,
    [property: JsonPropertyName("metrics")] IReadOnlyList<ApiErrorMetrics> Metrics,
    [property: JsonPropertyName("groups")] IReadOnlyList<ProjectResource> Groups,
    [property: JsonPropertyName("group")] ProjectResource? Group,
    [property: JsonPropertyName("events")] IReadOnlyList<LogEntry> Events,
    [property: JsonPropertyName("cursor")] string? Cursor,
    [property: JsonPropertyName("warnings")] IReadOnlyList<SourceWarning> Warnings,
    [property: JsonPropertyName("checked_at")] string CheckedAt) : IPanelSection
{
    [JsonPropertyName("scope"), JsonPropertyOrder(1)] public string Scope => "Счётчики 5xx из CloudWatch и отдельная страница событий выбранной группы.";
    [JsonPropertyName("available"), JsonPropertyOrder(2)] public bool Available => true;
}

internal sealed record ApiErrorMetrics(
    [property: JsonPropertyName("api_id")] string ApiId,
    [property: JsonPropertyName("requests")] double? Requests,
    [property: JsonPropertyName("errors_5xx")] double? Errors5xx);

internal sealed record LogEntry(
    [property: JsonPropertyName("timestamp")] long? Timestamp,
    [property: JsonPropertyName("stream")] string? Stream,
    [property: JsonPropertyName("message")] string Message,
    [property: JsonPropertyName("id")] string Id);
