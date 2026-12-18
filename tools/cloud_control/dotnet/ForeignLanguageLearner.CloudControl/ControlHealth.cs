using System.Diagnostics;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlHealth
{
    private static readonly HttpClient Http = new(new HttpClientHandler { AllowAutoRedirect = false });

    private static readonly SemaphoreSlim Refreshing = new(1, 1);
    private static (string Key, string Token, DateTimeOffset Until)? minted;

    /// <summary>
    /// The saved test token. The file holds either one Cognito access token or an operator session written by
    /// `operator-login --session-output` ({"client_id", "refresh_token"}); a session is exchanged for a short-lived access token,
    /// cached in memory until a minute before it expires. Neither value is returned to the UI or written to reports.
    /// </summary>
    public static async Task<string?> Token(ControlConfig config)
    {
        if (config.Get("access_token_file") is not { } path) return null;
        if (!OperatingSystem.IsWindows() && (File.GetUnixFileMode(path) & (UnixFileMode)0x3f) != 0)
            throw new ControlError("Файл access token должен быть доступен только владельцу (chmod 600).");
        var text = File.ReadAllText(path).Trim();
        if (Session(text) is not var (client, refresh))
        {
            if (text.Length is < 20 or > 16384 || text.Any(char.IsWhiteSpace)) throw new ControlError("В файле ожидается один Cognito access token.");
            return text;
        }
        var key = Convert.ToHexStringLower(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(text)));
        await Refreshing.WaitAsync();
        try
        {
            if (minted is { } cached && cached.Key == key && cached.Until > DateTimeOffset.UtcNow) return cached.Token;
            try
            {
                var (token, seconds) = await ForeignLanguageLearner.Release.OperatorLogin.Refresh(client, refresh);
                minted = (key, token, DateTimeOffset.UtcNow.AddSeconds(Math.Max(0, seconds - 60)));
                return token;
            }
            catch (InvalidOperationException error)
            {
                // The message names only the Cognito error type (e.g. NotAuthorizedException for an expired or revoked session).
                throw new ControlError($"Не удалось обновить сессию оператора: {error.Message}. Если она истекла, выполните operator-login --session-output заново.");
            }
        }
        finally { Refreshing.Release(); }
    }

    internal static (string Client, string Refresh)? Session(string text)
    {
        if (!text.StartsWith('{')) return null;
        JsonObject? value;
        try { value = JsonNode.Parse(text) as JsonObject; }
        catch (JsonException) { value = null; }
        if (value?["client_id"]?.GetValueKind() != JsonValueKind.String || value["refresh_token"]?.GetValueKind() != JsonValueKind.String ||
            value.Count != 2 || Maybe(value, "client_id") is not { Length: > 0 and <= 128 } client || client.Any(character => !char.IsAsciiLetterOrDigit(character)) ||
            Maybe(value, "refresh_token") is not { Length: > 20 and <= 16384 } refresh || refresh.Any(char.IsWhiteSpace))
            throw new ControlError("В файле ожидается access token или сессия оператора от operator-login.");
        return (client, refresh);
    }

    public static async Task<(int Code, JsonNode? Data, long Latency)> Call(string endpoint, string path, string method = "GET",
        JsonNode? body = null, string? token = null, string? key = null, CancellationToken cancellation = default)
    {
        using var request = new HttpRequestMessage(new HttpMethod(method), endpoint + path);
        request.Headers.UserAgent.ParseAdd("FLL-Local-Control/1");
        if (token is not null) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        if (key is not null) request.Headers.Add("Idempotency-Key", key);
        if (body is not null) request.Content = JsonContent.Create(body);
        using var timer = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        timer.CancelAfter(TimeSpan.FromSeconds(30));
        var started = Stopwatch.StartNew();
        using var response = await Http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, timer.Token);
        var buffer = new byte[131073];
        await using var stream = await response.Content.ReadAsStreamAsync(timer.Token);
        var size = await stream.ReadAtLeastAsync(buffer, buffer.Length, false, timer.Token);
        if (size >= buffer.Length) throw new ControlError("Ответ API превышает допустимый размер.");
        JsonNode? data;
        try { data = JsonNode.Parse(buffer.AsSpan(0, size)); }
        catch (JsonException) { data = null; }
        return ((int)response.StatusCode, data, started.ElapsedMilliseconds);
    }

    public static async Task<JsonObject> Run(ControlConfig config, JsonArray snapshot, string mode, Action<JsonObject> checkpoint)
    {
        if (mode is not ("smoke" or "inference")) throw new ControlError("Неизвестный набор тестов.");
        var endpoint = ControlAws.Endpoint(snapshot);
        var token = await Token(config);
        if (mode == "inference" && token is null) throw new ControlError("Для сквозного теста нужен access token тестового пользователя.");
        var cases = new JsonArray();
        var requests = new JsonArray();
        var report = new JsonObject { ["mode"] = mode, ["endpoint"] = endpoint, ["cases"] = cases, ["requests"] = requests, ["coverage"] = "public" };
        foreach (var (method, path) in new[]
        {
            ("GET", "/v1/me"), ("GET", "/v1/me/entitlements"), ("POST", "/v1/context-analyses"), ("POST", "/v1/word-explanations"), ("GET", $"/v1/requests/{Guid.NewGuid():D}"),
        })
        {
            if (config.IsOperator && path == "/v1/me/entitlements") continue;
            await Probe($"{method} {(path.StartsWith("/v1/requests/", StringComparison.Ordinal) ? "/v1/requests/{id}" : path)}: без входа",
                path, 401, method, method == "POST" ? new JsonObject() : null);
        }
        if (config.AudioEnabled) await Probe("Аудио оператора: без входа", "/v1/book-alignments", 401, "POST", new JsonObject());
        if (config.PaidAudioEnabled) await Probe("Платное аудио: без входа", "/v2/alignments", 401, "POST", new JsonObject());
        await Probe("Неизвестный маршрут", $"/control-nonexistent-{Guid.NewGuid():D}", 404);
        if (token is null)
            cases.Add(new JsonObject { ["name"] = "Профиль, подписка и каталог с авторизацией", ["state"] = "skipped", ["detail"] = "Не задан файл access token." });
        else
        {
            report["coverage"] = "authenticated";
            await Probe("Профиль тестового аккаунта", "/v1/me", 200, auth: true, check: item =>
                item?["schema_version"]?.GetValue<int>() == 1 && item["user_id"]?.ToString() is { Length: > 0 } &&
                (config.IsOperator ? item["role"]?.ToString() == "operator" : item["app_account_token"]?.ToString() is { Length: > 0 }));
            if (config.IsOperator)
                await Probe("Защищённая проверка доступности", "/v1/health", 200, auth: true, check: item => item?["status"]?.ToString() == "ok");
            else
            {
                await Probe("Подписка и остатки лимитов", "/v1/me/entitlements", 200, auth: true,
                    check: item => item?["schema_version"]?.GetValue<int>() == 1 && item["features"] is JsonObject && item["allowance"] is JsonObject);
                await Probe("Каталог и доступность покупок", "/v1/products", 200, auth: true,
                    check: item => item?["schema_version"]?.GetValue<int>() == 1 && item["products"] is JsonArray &&
                    item["purchases_enabled"]?.GetValueKind() is JsonValueKind.True or JsonValueKind.False);
            }
            await Probe("Чужой или несуществующий ключ запроса", $"/v1/requests/by-key/{Guid.NewGuid():D}", 404, auth: true);
            await Probe("Неверный запрос отклоняется до расхода квоты", "/v1/context-analyses", 400, "POST", new JsonObject(), auth: true);
        }
        if (mode == "inference" && !Failed())
        {
            report["coverage"] = "inference";
            foreach (var (kind, path) in new[] { ("context", "/v1/context-analyses"), ("word", "/v1/word-explanations") })
            {
                var input = Sample(kind);
                var key = Guid.NewGuid().ToString();
                var item = new JsonObject { ["kind"] = kind, ["key"] = key, ["state"] = "submitting" };
                requests.Add(item);
                checkpoint(report);
                var row = new JsonObject { ["name"] = $"{kind}: результат, схема и повтор ключа" };
                try
                {
                    JsonNode? returned;
                    try
                    {
                        var reply = await Call(endpoint, path, "POST", input, token, key);
                        if (!Accepted(reply.Code)) throw new ControlError("Admission rejected");
                        returned = reply.Data;
                    }
                    catch (Exception)
                    {
                        var reply = await Call(endpoint, $"/v1/requests/by-key/{key}", token: token);
                        if (reply.Code != 200) throw new ControlError("Submission outcome is unknown");
                        returned = reply.Data;
                    }
                    var id = returned?["request_id"]?.ToString() ?? throw new ControlError("Missing request ID");
                    if (id.Length > 250 || id.Any(character => !char.IsAsciiLetterOrDigit(character) && character != '-'))
                        throw new ControlError("Invalid request ID");
                    item["request_id"] = id;
                    item["state"] = returned?["state"]?.ToString();
                    checkpoint(report);
                    var timer = Stopwatch.StartNew();
                    while (Maybe(item, "state") is "accepted" or "running" && timer.Elapsed < TimeSpan.FromSeconds(150))
                    {
                        await Task.Delay(TimeSpan.FromSeconds(2));
                        var response = await Call(endpoint, $"/v1/requests/{id}", token: token);
                        if (response.Code != 200) throw new ControlError("Polling failed");
                        item["state"] = response.Data?["state"]?.ToString();
                        checkpoint(report);
                    }
                    if (Maybe(item, "state") != "succeeded") throw new ControlError("No successful result");
                    var verified = await Call(endpoint, $"/v1/requests/{id}", token: token);
                    var value = verified.Data;
                    if (verified.Code != 200 || value?["request_id"]?.ToString() != id || value["state"]?.ToString() != "succeeded")
                        throw new ControlError("Durable result retrieval failed");
                    TranslationText.ValidateOutput(kind, JsonSerializer.SerializeToElement(value["result"]), JsonSerializer.SerializeToElement(input));
                    var replay = await Call(endpoint, path, "POST", input, token, key);
                    if (!Accepted(replay.Code) || replay.Data?["request_id"]?.ToString() != id || replay.Data["state"]?.ToString() != "succeeded" ||
                        !JsonNode.DeepEquals(value["result"], replay.Data["result"]))
                        throw new ControlError("Idempotency failed");
                    row["state"] = "passed";
                }
                catch (Exception)
                {
                    row["state"] = "failed";
                    row["detail"] = "Запрос не завершён успешно. Ключ сохранён.";
                    if (Maybe(item, "state") is "submitting" or "accepted" or "running") item["state"] = "outcome_unknown";
                }
                cases.Add(row);
                checkpoint(report);
                if (Maybe(row, "state") == "failed") break;
            }
        }
        report["state"] = Failed() ? "failed" : cases.OfType<JsonObject>().Any(row => Maybe(row, "state") == "skipped") ? "warning" : "passed";
        checkpoint(report);
        return report;

        bool Failed() => cases.OfType<JsonObject>().Any(row => Maybe(row, "state") == "failed");
        bool Accepted(int code) => code == 202 || (config.IsOperator && code == 200);

        async Task Probe(string name, string path, int code, string method = "GET", JsonNode? body = null, bool auth = false, Func<JsonNode?, bool>? check = null)
        {
            var row = new JsonObject { ["name"] = name };
            try
            {
                var reply = await Call(endpoint, path, method, body, auth ? token : null);
                row["http"] = reply.Code;
                row["latency_ms"] = reply.Latency;
                row["state"] = reply.Code == code && (check?.Invoke(reply.Data) ?? true) ? "passed" : "failed";
            }
            catch (Exception) { row["state"] = "failed"; row["detail"] = "Нет корректного ответа HTTPS API."; }
            cases.Add(row);
            checkpoint(report);
        }
    }

    internal static JsonObject Sample(string kind)
    {
        var value = new JsonObject
        {
            ["schema_version"] = 1, ["selected_text"] = "dom", ["context"] = "To jest dom.",
            ["selection_location_utf16"] = 8, ["selection_length_utf16"] = 3, ["source_language"] = "pl", ["target_language"] = "ru",
        };
        if (kind == "context") value["words_to_explain"] = new JsonArray("dom");
        else value["lemma"] = "dom";
        return value;
    }
}
