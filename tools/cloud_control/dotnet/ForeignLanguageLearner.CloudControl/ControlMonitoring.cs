using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlMonitoring(ControlConfig config, ControlAws aws)
{
    private static readonly HashSet<string> Terminal = ["succeeded", "succeeded_with_review", "failed", "cancelled", "expired"];

    public async Task<JsonObject> Discover()
    {
        var snapshot = (await aws.Snapshot()).OfType<JsonObject>().Where(row => config.ExpectedStacks().Contains(Value(row, "name"))).ToArray();
        var observed = snapshot.ToList();
        var result = new JsonArray();
        var warnings = new JsonArray();
        foreach (var name in new[] { "ForeignLanguageLearnerBookLibrary-prod", "CDKToolkit" })
        {
            try
            {
                if (await aws.Stack(name) is { } stack) observed.Add(new JsonObject
                {
                    ["name"] = name, ["status"] = Value(stack, "StackStatus"),
                    ["outputs"] = ControlAws.Map(stack, "Outputs", "OutputKey", "OutputValue"),
                });
            }
            catch (Exception error) { Warn(warnings, name, error); }
        }
        foreach (var stack in observed.Where(row => Value(row, "status") != "NOT_DEPLOYED"))
        {
            var name = Value(stack, "name");
            try
            {
                foreach (var row in await aws.Resources(name))
                {
                    var physical = Maybe(row, "PhysicalResourceId");
                    if (physical is null) continue;
                    result.Add(Resource(name, Value(row, "LogicalResourceId"), Value(row, "ResourceType"), physical));
                }
            }
            catch (Exception error) { Warn(warnings, name, error); }
            foreach (var key in new[] { "BookLibraryBucket", "BookAlignmentBucket" })
                if (stack["outputs"]?[key]?.ToString() is { } bucket &&
                    !result.OfType<JsonObject>().Any(row => Value(row, "id") == bucket && Value(row, "type") == "AWS::S3::Bucket"))
                    result.Add(Resource(name, key, "AWS::S3::Bucket", bucket));
        }
        return new JsonObject { ["stacks"] = new JsonArray(snapshot.Select(row => row.DeepClone()).ToArray()), ["resources"] = result,
            ["warnings"] = warnings, ["checked_at"] = Stamp() };
    }

    public async Task<JsonObject> Storage(JsonObject discovery, string? bucket, string? cursor, string prefix)
    {
        var buckets = Resources(discovery, "AWS::S3::Bucket").GroupBy(row => Value(row, "id"), StringComparer.Ordinal).Select(group => group.Last()).ToArray();
        var selected = Select(buckets, bucket, "Этот bucket не относится к ресурсам проекта.");
        if (prefix.Length > 1024 || cursor?.Length > 8192) throw new ControlError("Некорректный префикс или страница S3.");
        var result = new JsonObject { ["buckets"] = Copies(buckets), ["bucket"] = selected?.DeepClone(), ["files"] = new JsonArray(), ["cursor"] = null,
            ["checked_at"] = Stamp(), ["warnings"] = discovery["warnings"]?.DeepClone() };
        if (selected is null) return result;
        var args = new List<string> { "s3api", "list-objects-v2", "--bucket", Value(selected, "id"), "--prefix", prefix,
            "--max-items", "100", "--page-size", "100" };
        if (cursor is { Length: > 0 }) args.AddRange(["--starting-token", cursor]);
        var page = await aws.Cli.Json(args.ToArray());
        var files = new JsonArray(Objects(page, "Contents").Select(item => new JsonObject
        {
            ["key"] = Value(item, "Key"), ["bytes"] = item["Size"]?.DeepClone(), ["modified_at"] = ControlAws.Date(Value(item, "LastModified")),
            ["storage_class"] = Maybe(item, "StorageClass") ?? "STANDARD",
        }).ToArray());
        result["files"] = files;
        result["cursor"] = page["NextToken"]?.DeepClone();
        result["page_bytes"] = files.OfType<JsonObject>().Sum(row => Number(row, "bytes") ?? 0);
        result["scope"] = "Текущие версии объектов; сумма относится к этой странице. Старые версии также могут занимать место.";
        return result;
    }

    public async Task<JsonObject> Costs(DateTimeOffset now)
    {
        await aws.Identity();
        var start = new DateOnly(now.Year, now.Month, 1).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var end = DateOnly.FromDateTime(now.UtcDateTime).AddDays(1).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var warnings = new JsonArray();
        var result = new JsonObject { ["total"] = null, ["services"] = new JsonArray(), ["daily"] = new JsonArray(), ["currency"] = "USD",
            ["estimated"] = false, ["start"] = start, ["end_exclusive"] = end, ["checked_at"] = Stamp(), ["warnings"] = warnings,
            ["plan"] = null, ["scope"] = "Выбранный проект AWS. Оплата OpenAI сюда не входит.", ["note"] = "Cost Explorer обновляется с задержкой. Кэш — 15 минут." };
        try
        {
            var filter = JsonSerializer.Serialize(new { Dimensions = new { Key = "LINKED_ACCOUNT", Values = new[] { config.Account } } });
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
                var page = await aws.Global.Json(args.ToArray());
                token = Maybe(page, "NextPageToken");
                foreach (var period in Objects(page, "ResultsByTime"))
                {
                    estimated |= period["Estimated"]?.GetValue<bool>() == true;
                    var date = period["TimePeriod"]!["Start"]!.ToString();
                    foreach (var item in Objects(period, "Groups"))
                    {
                        var metric = item["Metrics"]!["UnblendedCost"]!.AsObject();
                        var amount = decimal.Parse(Value(metric, "Amount"), NumberStyles.Float, CultureInfo.InvariantCulture);
                        var currency = Value(metric, "Unit");
                        units.Add(currency);
                        var service = item["Keys"]![0]!.ToString();
                        totals[service] = totals.GetValueOrDefault(service) + amount;
                        days[date] = days.GetValueOrDefault(date) + amount;
                    }
                }
            } while (token is not null);
            if (units.Count > 1) throw new ControlError("Cost Explorer вернул разные валюты.");
            result["currency"] = units.SingleOrDefault() ?? "USD";
            result["total"] = totals.Count > 0 ? Money(totals.Values.Sum()) : null;
            result["estimated"] = estimated;
            result["services"] = new JsonArray(totals.OrderByDescending(row => row.Value).Select(row => new JsonObject { ["name"] = row.Key, ["amount"] = Money(row.Value) }).ToArray());
            result["daily"] = new JsonArray(days.OrderBy(row => row.Key).Select(row => new JsonObject { ["date"] = row.Key, ["amount"] = Money(row.Value) }).ToArray());
            result["metric"] = "UnblendedCost";
        }
        catch (Exception error) { Warn(warnings, "Cost Explorer", error); }
        try
        {
            var state = await aws.Global.Json("freetier", "get-account-plan-state");
            if (Value(state, "accountId") != config.Account) throw new ControlError("Сведения о плане относятся к другому проекту.");
            result["plan"] = new JsonObject { ["type"] = state["accountPlanType"]?.DeepClone(), ["status"] = state["accountPlanStatus"]?.DeepClone(),
                ["remaining_credits"] = state["accountPlanRemainingCredits"]?["amount"]?.ToString(),
                ["currency"] = state["accountPlanRemainingCredits"]?["unit"]?.DeepClone(), ["expires_at"] = state["accountPlanExpirationDate"]?.ToString() };
        }
        catch (Exception error) { Warn(warnings, "AWS plan", error); }
        if (warnings.Count > 0 && result["total"] is null && result["plan"] is null)
        {
            result["available"] = false;
            result["error"] = "Данные расходов и плана недоступны.";
        }
        return result;
    }

    public async Task<JsonObject> Alignment(JsonObject discovery, int days, DateTimeOffset now)
    {
        if (days is not (7 or 30 or 90)) throw new ControlError("Период: 7, 30 или 90 дней.");
        var start = now.AddDays(-days).ToUnixTimeSeconds();
        var end = now.ToUnixTimeSeconds();
        var sources = new JsonArray();
        var warnings = discovery["warnings"]?.DeepClone().AsArray() ?? new JsonArray();
        var tables = Resources(discovery, "AWS::DynamoDB::Table").Where(row => Value(row, "stack").Contains("Alignment", StringComparison.Ordinal) &&
            (Value(row, "logical_id").Contains("JobsTable", StringComparison.Ordinal) || Value(row, "logical_id").Contains("Requests", StringComparison.Ordinal))).ToArray();
        var rows = new List<JsonObject>();
        string[] fields = ["job_id", "title", "language", "status", "stage", "progress", "created_at", "updated_at", "completed_at", "worker_claimed_at",
            "attempts", "history", "size_bytes", "expected_audio_bytes", "expected_text_bytes", "start_requested_at", "error_code"];
        var names = fields.Select((field, index) => KeyValuePair.Create($"#f{index}", field)).ToDictionary();
        var values = new JsonObject { [":start"] = new JsonObject { ["N"] = start.ToString(CultureInfo.InvariantCulture) }, [":end"] = new JsonObject { ["N"] = end.ToString(CultureInfo.InvariantCulture) } };
        foreach (var table in tables)
        {
            var name = Value(table, "id");
            var count = 0;
            try
            {
                JsonObject? cursor = null;
                for (var index = 0; index < 50; index++)
                {
                    var args = new List<string> { "dynamodb", "scan", "--table-name", name, "--filter-expression", "attribute_exists(#f0) AND #f6 BETWEEN :start AND :end",
                        "--projection-expression", string.Join(", ", names.Keys), "--expression-attribute-names", JsonSerializer.Serialize(names),
                        "--expression-attribute-values", values.ToJsonString(), "--limit", "200", "--no-paginate" };
                    if (cursor is { Count: > 0 }) args.AddRange(["--exclusive-start-key", cursor.ToJsonString()]);
                    var response = await aws.Cli.Json(args.ToArray());
                    foreach (var item in Objects(response, "Items"))
                    {
                        rows.Add(Normalize(Decode(item), name, end));
                        count++;
                    }
                    cursor = response["LastEvaluatedKey"] as JsonObject;
                    if (cursor is not { Count: > 0 } || count >= 10000) break;
                }
                sources.Add(new JsonObject { ["table"] = name, ["complete"] = cursor is not { Count: > 0 }, ["records"] = count });
            }
            catch (Exception error) { Warn(warnings, name, error); }
        }
        var durations = rows.Where(row => Terminal.Contains(Value(row, "status"))).Select(row => Number(row, "runtime_seconds")).OfType<long>().Order().ToArray();
        return new JsonObject
        {
            ["days"] = days, ["start"] = start, ["end"] = end, ["requests"] = rows.Count, ["executions"] = rows.Sum(row => Number(row, "attempts") ?? 0),
            ["statuses"] = new JsonObject(rows.GroupBy(row => Value(row, "status")).Select(group => KeyValuePair.Create<string, JsonNode?>(group.Key, JsonValue.Create(group.Count())))),
            ["input_bytes"] = rows.Sum(row => Number(row, "input_bytes") ?? 0), ["mean_runtime_seconds"] = durations.Length == 0 ? null : durations.Average(),
            ["p95_runtime_seconds"] = durations.Length == 0 ? null : durations[(int)Math.Ceiling(0.95 * durations.Length) - 1],
            ["duration_samples"] = durations.Length, ["jobs"] = new JsonArray(rows.OrderByDescending(row => Number(row, "created_at")).Take(200).ToArray()),
            ["sources"] = sources, ["warnings"] = warnings, ["complete"] = tables.Length > 0 && warnings.Count == 0 && sources.All(item => item!["complete"]!.GetValue<bool>()),
            ["checked_at"] = Stamp(), ["scope"] = "Задачи за выбранный период, сохранившиеся в DynamoDB.",
            ["duration_note"] = "Время от первого захвата worker до завершения, включая повторы; ожидание очереди показано отдельно.",
        };
    }

    public async Task<JsonArray> Routes(JsonObject discovery)
    {
        var routes = new JsonArray();
        foreach (var api in Resources(discovery, "AWS::ApiGatewayV2::Api"))
            foreach (var route in Objects(await aws.Cli.Json("apigatewayv2", "get-routes", "--api-id", Value(api, "id")), "Items").Where(row => Maybe(row, "RouteKey") != "$default"))
                routes.Add(route.DeepClone());
        return routes;
    }

    public async Task<JsonObject> Errors(JsonObject discovery, string? group, string? cursor, int hours, DateTimeOffset now)
    {
        if (hours is not (1 or 24 or 168 or 720) || cursor?.Length > 8192) throw new ControlError("Некорректный период или страница логов.");
        var start = now.AddHours(-hours);
        var warnings = discovery["warnings"]?.DeepClone().AsArray() ?? new JsonArray();
        var metrics = new JsonArray();
        foreach (var api in Resources(discovery, "AWS::ApiGatewayV2::Api"))
        {
            var name = Value(api, "id");
            try
            {
                var row = new JsonObject { ["api_id"] = name };
                foreach (var (metric, field) in new[] { ("Count", "requests"), ("5xx", "errors_5xx") })
                {
                    var response = await aws.Cli.Json("cloudwatch", "get-metric-statistics", "--namespace", "AWS/ApiGateway", "--metric-name", metric,
                        "--dimensions", $"Name=ApiId,Value={name}", "--start-time", start.ToString("O"), "--end-time", now.ToString("O"), "--period", "3600", "--statistics", "Sum");
                    var points = Objects(response, "Datapoints").ToArray();
                    row[field] = points.Length > 0 ? points.Sum(point => double.Parse(point["Sum"]!.ToString(), CultureInfo.InvariantCulture)) : null;
                }
                metrics.Add(row);
            }
            catch (Exception error) { Warn(warnings, name, error); }
        }
        var groups = Resources(discovery, "AWS::Logs::LogGroup").OrderBy(row => !Value(row, "logical_id").Contains("AccessLogs", StringComparison.Ordinal)).ThenBy(row => Value(row, "logical_id")).ToArray();
        var selected = Select(groups, group, "Эта группа логов не относится к проекту.");
        var events = new List<JsonObject>();
        string? next = null;
        if (selected is not null)
        {
            var name = Value(selected, "id");
            var access = Value(selected, "logical_id").Contains("AccessLogs", StringComparison.Ordinal);
            var args = new List<string> { "logs", "filter-log-events", "--log-group-name", name, "--start-time", start.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture),
                "--end-time", now.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture), "--limit", "50", "--no-paginate", "--filter-pattern",
                access ? "%5[0-9][0-9]%" : "%ERROR|Exception|Traceback|_error|_failed|_retry|timed out|Error%" };
            if (cursor is { Length: > 0 }) args.AddRange(["--next-token", cursor]);
            try
            {
                var response = await aws.Cli.Json(args.ToArray());
                next = Maybe(response, "nextToken");
                foreach (var item in Objects(response, "events"))
                {
                    var message = Value(item, "message");
                    if (access)
                    {
                        try { if (!int.TryParse(JsonNode.Parse(message)?["status"]?.ToString(), out var status) || status is < 500 or > 599) continue; }
                        catch (JsonException) { continue; }
                    }
                    events.Add(new JsonObject { ["timestamp"] = item["timestamp"]?.DeepClone(), ["stream"] = item["logStreamName"]?.DeepClone(),
                        ["message"] = Redact(message), ["id"] = Value(item, "eventId") });
                }
            }
            catch (Exception error) { Warn(warnings, name, error); }
        }
        return new JsonObject { ["hours"] = hours, ["metrics"] = metrics, ["groups"] = Copies(groups), ["group"] = selected?.DeepClone(),
            ["events"] = new JsonArray(events.OrderByDescending(row => Number(row, "timestamp")).ToArray()), ["cursor"] = next,
            ["warnings"] = warnings, ["checked_at"] = Stamp(), ["scope"] = "Счётчики 5xx из CloudWatch и отдельная страница событий выбранной группы." };
    }

    internal static JsonObject Normalize(JsonObject row, string table, long now)
    {
        var status = Maybe(row, "status") ?? "unknown";
        var history = Objects(row, "history").ToArray();
        var start = Number(row, "worker_claimed_at") ?? history.Where(h => Maybe(h, "status") == "downloading").Select(h => Number(h, "at")).FirstOrDefault();
        var queued = history.Where(h => Maybe(h, "status") == "queued").Select(h => Number(h, "at")).FirstOrDefault() ?? Number(row, "start_requested_at");
        var end = Number(row, "completed_at") ?? (Terminal.Contains(status) ? Number(row, "updated_at") : now);
        var size = Number(row, "size_bytes");
        if (size is null && Number(row, "expected_audio_bytes") is { } audio) size = audio + (Number(row, "expected_text_bytes") ?? 0);
        var id = Value(row, "job_id");
        return new JsonObject { ["job_id"] = id, ["table"] = table, ["title"] = Maybe(row, "title") ?? $"Alignment {id[..Math.Min(10, id.Length)]}",
            ["language"] = row["language"]?.DeepClone(), ["status"] = status, ["stage"] = row["stage"]?.DeepClone(), ["progress"] = Number(row, "progress"),
            ["created_at"] = Number(row, "created_at") ?? 0, ["input_bytes"] = size, ["input_kind"] = row.ContainsKey("size_bytes") ? "ZIP" : "Аудио + текст",
            ["attempts"] = Number(row, "attempts") ?? (start is not null ? 1 : 0), ["runtime_seconds"] = start is not null && end >= start ? end - start : null,
            ["queue_seconds"] = start is not null && queued is not null ? Math.Max(0, start.Value - queued.Value) : null, ["error_code"] = row["error_code"]?.DeepClone() };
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

    private static JsonObject Resource(string stack, string logical, string type, string id) =>
        new() { ["stack"] = stack, ["logical_id"] = logical, ["type"] = type, ["id"] = id };
    internal static IEnumerable<JsonObject> Resources(JsonObject discovery, string type) => Objects(discovery, "resources").Where(row => Value(row, "type") == type);
    internal static JsonArray Copies(IEnumerable<JsonObject> values) => new(values.Select(value => value.DeepClone()).ToArray());
    private static JsonObject? Select(JsonObject[] choices, string? id, string error) =>
        id is { Length: > 0 } ? choices.FirstOrDefault(row => Value(row, "id") == id) ?? throw new ControlError(error) : choices.FirstOrDefault();
    private static void Warn(JsonArray warnings, string source, Exception error) => warnings.Add(new JsonObject { ["source"] = source, ["error"] = ControlAws.Safe(error) });
    private static long? Number(JsonObject value, string name) => long.TryParse(value[name]?.ToString(), NumberStyles.Integer, CultureInfo.InvariantCulture, out var number) ? number : null;
    private static string Money(decimal value) => value.ToString(CultureInfo.InvariantCulture);
    private static JsonObject Decode(JsonObject row) => new(row.Select(item => KeyValuePair.Create(item.Key, Attribute(item.Value!.AsObject()))));
    private static JsonNode? Attribute(JsonObject item)
    {
        if (item["S"] is { } text) return text.DeepClone();
        if (item["N"] is { } number) return JsonNode.Parse(number.ToString());
        if (item["BOOL"] is { } boolean) return boolean.DeepClone();
        if (item["M"] is JsonObject map) return Decode(map);
        if (item["L"] is JsonArray list) return new JsonArray(list.Select(value => Attribute(value!.AsObject())).ToArray());
        return null;
    }
}
