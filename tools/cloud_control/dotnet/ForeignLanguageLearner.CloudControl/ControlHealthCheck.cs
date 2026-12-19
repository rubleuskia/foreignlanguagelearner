using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.CloudControl;

/// <summary>One run of the API checks behind <see cref="ControlHealth.Run"/>: anonymous probes, probes with the saved test token and the
/// paid inference round trip. Every finished probe is added to <see cref="HealthReport"/> and checkpointed.</summary>
internal sealed class HealthCheck
{
    private static readonly JsonElement NullValue = JsonSerializer.SerializeToElement<object?>(null);
    private readonly ControlConfig config;
    private readonly string endpoint;
    private readonly string? token;
    private readonly HealthReport report;
    private readonly Action<HealthReport> checkpoint;

    private HealthCheck(ControlConfig config, string endpoint, string? token, HealthReport report, Action<HealthReport> checkpoint)
    {
        this.config = config;
        this.endpoint = endpoint;
        this.token = token;
        this.report = report;
        this.checkpoint = checkpoint;
    }

    public static async Task<HealthCheck> Start(ControlConfig config, IEnumerable<StackSnapshot> snapshot, string mode, Action<HealthReport> checkpoint)
    {
        if (mode is not ("smoke" or "inference")) throw new ControlError("Неизвестный набор тестов.");
        var endpoint = ControlAws.Endpoint(snapshot);
        var token = await ControlHealth.Token(config);
        if (mode == "inference" && token is null) throw new ControlError("Для сквозного теста нужен access token тестового пользователя.");
        return new HealthCheck(config, endpoint, token, new HealthReport { Mode = mode, Endpoint = endpoint }, checkpoint);
    }

    public bool Failed => report.Cases.Any(row => row.State == "failed");

    /// <summary>Every protected route rejects an anonymous call, and an unknown route is not routed.</summary>
    public async Task ProbeAnonymous()
    {
        foreach (var (method, path) in new[]
        {
            ("GET", "/v1/me"), ("GET", "/v1/me/entitlements"), ("POST", "/v1/context-analyses"), ("POST", "/v1/word-explanations"), ("GET", $"/v1/requests/{Guid.NewGuid():D}"),
        })
        {
            if (config.IsOperator && path == "/v1/me/entitlements") continue;
            await Probe($"{method} {(path.StartsWith("/v1/requests/", StringComparison.Ordinal) ? "/v1/requests/{id}" : path)}: без входа",
                path, 401, method, method == "POST" ? new EmptyRequest() : null);
        }
        if (config.AudioEnabled) await Probe("Аудио оператора: без входа", "/v1/book-alignments", 401, "POST", new EmptyRequest());
        if (config.PaidAudioEnabled) await Probe("Платное аудио: без входа", "/v2/alignments", 401, "POST", new EmptyRequest());
        await Probe("Неизвестный маршрут", $"/control-nonexistent-{Guid.NewGuid():D}", 404);
    }

    /// <summary>With the saved test token: the account profile, its entitlements or the operator health route, and rejection paths.</summary>
    public async Task ProbeAuthenticated()
    {
        if (token is null)
        {
            report.Cases.Add(new HealthCase { Name = "Профиль, подписка и каталог с авторизацией", State = "skipped", Detail = "Не задан файл access token." });
            return;
        }
        report.Coverage = "authenticated";
        await Probe("Профиль тестового аккаунта", "/v1/me", 200, auth: true, check: Expect<ProfileReply>(item =>
            item?.SchemaVersion == 1 && item.UserId is { Length: > 0 } &&
            (config.IsOperator ? item.Role == "operator" : item.AppAccountToken is { Length: > 0 })));
        if (config.IsOperator)
            await Probe("Защищённая проверка доступности", "/v1/health", 200, auth: true, check: Expect<StatusReply>(item => item?.Status == "ok"));
        else
        {
            await Probe("Подписка и остатки лимитов", "/v1/me/entitlements", 200, auth: true, check: Expect<EntitlementsReply>(item =>
                item?.SchemaVersion == 1 && item.Features == JsonValueKind.Object && item.Allowance == JsonValueKind.Object));
            await Probe("Каталог и доступность покупок", "/v1/products", 200, auth: true, check: Expect<ProductsReply>(item =>
                item?.SchemaVersion == 1 && item.Products == JsonValueKind.Array && item.PurchasesEnabled is JsonValueKind.True or JsonValueKind.False));
        }
        await Probe("Чужой или несуществующий ключ запроса", $"/v1/requests/by-key/{Guid.NewGuid():D}", 404, auth: true);
        await Probe("Неверный запрос отклоняется до расхода квоты", "/v1/context-analyses", 400, "POST", new EmptyRequest(), auth: true);
    }

    /// <summary>Up to two paid requests: each must succeed, keep its result durably and replay it for the same idempotency key.</summary>
    public async Task ProbeInference()
    {
        report.Coverage = "inference";
        foreach (var (kind, path) in new[] { ("context", "/v1/context-analyses"), ("word", "/v1/word-explanations") })
        {
            var row = await RoundTrip(kind, path);
            report.Cases.Add(row);
            checkpoint(report);
            if (row.State == "failed") break;
        }
    }

    public HealthReport Finish()
    {
        report.State = Failed ? "failed" : report.Cases.Any(row => row.State == "skipped") ? "warning" : "passed";
        checkpoint(report);
        return report;
    }

    private async Task<HealthCase> RoundTrip(string kind, string path)
    {
        var input = ControlHealth.Sample(kind);
        var key = Guid.NewGuid().ToString();
        var item = new InferenceRequest { Kind = kind, Key = key, State = "submitting" };
        report.Requests.Add(item);
        checkpoint(report);
        var name = $"{kind}: результат, схема и повтор ключа";
        try
        {
            var returned = Reply(await Submit(path, input, key));
            var id = returned?.RequestId ?? throw new ControlError("Missing request ID");
            if (id.Length > 250 || id.Any(character => !char.IsAsciiLetterOrDigit(character) && character != '-'))
                throw new ControlError("Invalid request ID");
            item.RequestId = id;
            item.State = returned.State;
            checkpoint(report);
            var timer = Stopwatch.StartNew();
            while (item.State is "accepted" or "running" && timer.Elapsed < TimeSpan.FromSeconds(150))
            {
                await Task.Delay(TimeSpan.FromSeconds(2));
                var response = await ControlHealth.Call(endpoint, $"/v1/requests/{id}", token: token);
                if (response.Code != 200) throw new ControlError("Polling failed");
                item.State = Reply(response.Data)?.State;
                checkpoint(report);
            }
            if (item.State != "succeeded") throw new ControlError("No successful result");
            var verified = await ControlHealth.Call(endpoint, $"/v1/requests/{id}", token: token);
            var value = Reply(verified.Data);
            if (verified.Code != 200 || value?.RequestId != id || value.State != "succeeded")
                throw new ControlError("Durable result retrieval failed");
            TranslationText.ValidateOutput(kind, value.Result ?? NullValue, JsonSerializer.SerializeToElement(input));
            var replay = await ControlHealth.Call(endpoint, path, "POST", input, token, key);
            var repeated = Reply(replay.Data);
            if (!Accepted(replay.Code) || repeated?.RequestId != id || repeated.State != "succeeded" ||
                !JsonElement.DeepEquals(value.Result ?? NullValue, repeated.Result ?? NullValue))
                throw new ControlError("Idempotency failed");
            return new HealthCase { Name = name, State = "passed" };
        }
        catch (Exception)
        {
            if (item.State is "submitting" or "accepted" or "running") item.State = "outcome_unknown";
            return new HealthCase { Name = name, State = "failed", Detail = "Запрос не завершён успешно. Ключ сохранён." };
        }
    }

    /// <summary>Submits a request; when the outcome is unknown (rejected or no answer) the request is looked up by its key.</summary>
    private async Task<JsonNode?> Submit(string path, TranslationSample input, string key)
    {
        try
        {
            var reply = await ControlHealth.Call(endpoint, path, "POST", input, token, key);
            if (!Accepted(reply.Code)) throw new ControlError("Admission rejected");
            return reply.Data;
        }
        catch (Exception)
        {
            var reply = await ControlHealth.Call(endpoint, $"/v1/requests/by-key/{key}", token: token);
            if (reply.Code != 200) throw new ControlError("Submission outcome is unknown");
            return reply.Data;
        }
    }

    private bool Accepted(int code) => code == 202 || (config.IsOperator && code == 200);

    /// <summary>A response that is not an object fails here, as a malformed response.</summary>
    private static RequestReply? Reply(JsonNode? data) => data?.Deserialize<RequestReply>();

    /// <summary>A response check on the typed reply. A response that cannot be read as <typeparamref name="T"/> fails the probe with
    /// its detail, like a transport error.</summary>
    private static Func<JsonNode?, bool> Expect<T>(Func<T?, bool> test) where T : class => data => test(data?.Deserialize<T>());

    private async Task Probe(string name, string path, int code, string method = "GET", object? body = null, bool auth = false, Func<JsonNode?, bool>? check = null)
    {
        HealthCase row;
        int? http = null;
        long? latency = null;
        try
        {
            var reply = await ControlHealth.Call(endpoint, path, method, body, auth ? token : null);
            (http, latency) = (reply.Code, reply.Latency);
            row = new HealthCase { Name = name, Http = http, LatencyMs = latency,
                State = reply.Code == code && (check?.Invoke(reply.Data) ?? true) ? "passed" : "failed" };
        }
        catch (Exception)
        {
            row = new HealthCase { Name = name, Http = http, LatencyMs = latency, State = "failed", Detail = "Нет корректного ответа HTTPS API." };
        }
        report.Cases.Add(row);
        checkpoint(report);
    }

    /// <summary>The empty JSON object sent to routes that must reject a request before reading it.</summary>
    private sealed record EmptyRequest;
}

#region Report

/// <summary>The <c>report</c> of a <c>tests</c> or <c>deploy</c> operation. It is checkpointed while the checks run, so its lists grow and
/// <see cref="Coverage"/> advances; <see cref="State"/> appears once the checks finish.</summary>
internal sealed class HealthReport
{
    [JsonPropertyName("mode")] public required string Mode { get; init; }
    [JsonPropertyName("endpoint")] public required string Endpoint { get; init; }
    [JsonPropertyName("cases")] public List<HealthCase> Cases { get; } = [];
    [JsonPropertyName("requests")] public List<InferenceRequest> Requests { get; } = [];
    [JsonPropertyName("coverage")] public string Coverage { get; set; } = "public";
    [JsonPropertyName("state"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? State { get; set; }
}

/// <summary>One finished check. A probe that got an HTTP answer records its status and latency; a failure that is not a plain status
/// mismatch carries a detail.</summary>
internal sealed record HealthCase
{
    [JsonPropertyName("name")] public required string Name { get; init; }
    [JsonPropertyName("http"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Http { get; init; }
    [JsonPropertyName("latency_ms"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? LatencyMs { get; init; }
    [JsonPropertyName("state")] public required string State { get; init; }
    [JsonPropertyName("detail"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Detail { get; init; }
}

/// <summary>A paid request of the inference check. Its key is kept so the request can be found if its outcome is unknown; the state is
/// the one the API last reported, written even when the API returned none.</summary>
internal sealed class InferenceRequest
{
    [JsonPropertyName("kind")] public required string Kind { get; init; }
    [JsonPropertyName("key")] public required string Key { get; init; }
    [JsonPropertyName("state")] public string? State { get; set; }
    [JsonPropertyName("request_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? RequestId { get; set; }
}

#endregion

#region API replies

// The deployed API's responses, read only as far as the checks need. Fields are read leniently so that a check fails the same way
// whatever the response shape: text fields accept any JSON value (see ReplyText), shape fields record only the JSON kind.

internal sealed record ProfileReply
{
    [JsonPropertyName("schema_version")] public int? SchemaVersion { get; init; }
    [JsonPropertyName("user_id"), JsonConverter(typeof(ReplyText))] public string? UserId { get; init; }
    [JsonPropertyName("role"), JsonConverter(typeof(ReplyText))] public string? Role { get; init; }
    [JsonPropertyName("app_account_token"), JsonConverter(typeof(ReplyText))] public string? AppAccountToken { get; init; }
}

internal sealed record StatusReply
{
    [JsonPropertyName("status"), JsonConverter(typeof(ReplyText))] public string? Status { get; init; }
}

internal sealed record EntitlementsReply
{
    [JsonPropertyName("schema_version")] public int? SchemaVersion { get; init; }
    [JsonPropertyName("features"), JsonConverter(typeof(ReplyKind))] public JsonValueKind Features { get; init; }
    [JsonPropertyName("allowance"), JsonConverter(typeof(ReplyKind))] public JsonValueKind Allowance { get; init; }
}

internal sealed record ProductsReply
{
    [JsonPropertyName("schema_version")] public int? SchemaVersion { get; init; }
    [JsonPropertyName("products"), JsonConverter(typeof(ReplyKind))] public JsonValueKind Products { get; init; }
    [JsonPropertyName("purchases_enabled"), JsonConverter(typeof(ReplyKind))] public JsonValueKind PurchasesEnabled { get; init; }
}

/// <summary>A translation request as returned by submission, lookup by key and polling.</summary>
internal sealed record RequestReply
{
    [JsonPropertyName("request_id"), JsonConverter(typeof(ReplyText))] public string? RequestId { get; init; }
    [JsonPropertyName("state"), JsonConverter(typeof(ReplyText))] public string? State { get; init; }
    /// <summary>The model output: open JSON whose shape is fixed by the request's schema; it is validated by
    /// <see cref="TranslationText.ValidateOutput"/> and compared verbatim with the replayed result.</summary>
    [JsonPropertyName("result")] public JsonElement? Result { get; init; }
}

/// <summary>A reply field as text: a string as is, null as null, and any other value as its JSON text (indented for objects and arrays).</summary>
internal sealed class ReplyText : JsonConverter<string?>
{
    private static readonly JsonSerializerOptions Indented = new() { WriteIndented = true };
    public override bool HandleNull => true;

    public override string? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.Null) return null;
        if (reader.TokenType == JsonTokenType.String) return reader.GetString();
        var value = JsonElement.ParseValue(ref reader);
        return value.ValueKind is JsonValueKind.Object or JsonValueKind.Array ? JsonSerializer.Serialize(value, Indented) : value.GetRawText();
    }

    public override void Write(Utf8JsonWriter writer, string? value, JsonSerializerOptions options) => throw new NotSupportedException();
}

/// <summary>Only the JSON kind of a reply field; a missing field is <see cref="JsonValueKind.Undefined"/>.</summary>
internal sealed class ReplyKind : JsonConverter<JsonValueKind>
{
    public override bool HandleNull => true;

    public override JsonValueKind Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options) =>
        JsonElement.ParseValue(ref reader).ValueKind;

    public override void Write(Utf8JsonWriter writer, JsonValueKind value, JsonSerializerOptions options) => throw new NotSupportedException();
}

#endregion
