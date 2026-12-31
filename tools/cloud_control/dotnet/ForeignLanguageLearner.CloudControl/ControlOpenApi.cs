using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal static class ControlOpenApi
{
    private static JsonObject Primitive(string type) => new() { ["type"] = type };
    private static JsonObject Text() => Primitive("string");
    private static JsonObject Integer(int minimum = 1) => new() { ["type"] = "integer", ["minimum"] = minimum };
    private static JsonObject Hash() => new() { ["type"] = "string", ["pattern"] = "^[a-f0-9]{64}$" };
    private static JsonObject Enum(params string[] values) => new() { ["type"] = "string", ["enum"] = JsonSerializer.SerializeToNode(values) };
    private static JsonObject ArrayOf(JsonNode value) => new() { ["type"] = "array", ["items"] = value };
    private static JsonObject Schema(JsonObject fields, string[]? required = null) =>
        new() { ["type"] = "object", ["additionalProperties"] = false, ["properties"] = fields,
            ["required"] = JsonSerializer.SerializeToNode(required ?? fields.Select(field => field.Key).ToArray()) };
    private static JsonObject Language() => Enum("en", "fr", "es", "de", "it", "pl");

    /// <summary>The OpenAPI 3 document of the deployed API. OpenAPI schemas are open, recursive documents, so the specification is
    /// built as a JSON tree rather than as typed models.</summary>
    public static JsonObject Specification(Discovery discovery, IReadOnlyList<ApiRoute> routes)
    {
        var endpoint = ControlAws.Endpoint(discovery.Stacks);
        var paths = new JsonObject();
        foreach (var route in routes)
        {
            var pair = (route.RouteKey ?? "").Split(' ', 2);
            if (pair.Length != 2 || pair[0] is not ("GET" or "POST") || !ApiPath(pair[1])) continue;
            var method = pair[0];
            var path = pair[1];
            var parameters = new JsonArray(Regex.Matches(path, @"\{([A-Za-z_]+)\}").Select(match => new JsonObject
            {
                ["name"] = match.Groups[1].Value, ["in"] = "path", ["required"] = true, ["schema"] = Text(),
            }).ToArray());
            if (method == "POST" && Ends(path, "context-analyses", "precise-translations", "word-explanations", "sentence-questions", "alignments"))
                parameters.Add(new JsonObject { ["name"] = "Idempotency-Key", ["in"] = "header", ["required"] = true,
                    ["schema"] = new JsonObject { ["type"] = "string", ["format"] = "uuid" } });
            if (method == "GET" && path == "/v1/book-alignments") parameters.Add(new JsonObject { ["name"] = "cursor", ["in"] = "query", ["schema"] = Text() });
            var title = path.Contains("sync-reports", StringComparison.Ordinal) ? "Отчёты о рассинхроне" : path.Contains("feedback", StringComparison.Ordinal) ? "Отзывы" : path.Contains("book-alignments", StringComparison.Ordinal) ? "Книжный alignment" : path.Contains("alignments", StringComparison.Ordinal) ? "Alignment"
                : new[] { "analyses", "translations", "explanations", "questions", "requests" }.Any(part => path.Contains(part, StringComparison.Ordinal)) ? "Переводы" : "Профиль и библиотека";
            var responses = new JsonObject();
            foreach (var (code, description) in new[] { ("200", "Результат"), ("202", "Принято"), ("400", "Некорректный запрос"), ("401", "Нужен вход"),
                ("403", "Нет доступа"), ("404", "Не найдено"), ("409", "Конфликт состояния"), ("500", "Ошибка API") })
                responses[code] = new JsonObject { ["description"] = description, ["content"] = new JsonObject { ["application/json"] =
                    new JsonObject { ["schema"] = Primitive("object") } } };
            var operation = new JsonObject
            {
                ["operationId"] = Regex.Replace(method + path, "[^A-Za-z0-9_]", "_"), ["tags"] = new JsonArray(title), ["summary"] = $"{method} {path}",
                ["parameters"] = parameters, ["responses"] = responses,
                ["security"] = route.AuthorizationType == "JWT" ? new JsonArray(new JsonObject { ["Bearer"] = new JsonArray() }) : new JsonArray(),
            };
            if (method == "POST")
            {
                var media = new JsonObject { ["schema"] = Body(path) };
                if (Ends(path, "context-analyses", "precise-translations", "word-explanations"))
                    media["example"] = JsonSerializer.SerializeToNode(ControlHealth.Sample(Ends(path, "word-explanations") ? "word" : "context"));
                else if (Ends(path, "sentence-questions")) media["example"] = JsonSerializer.SerializeToNode(new QuestionSample());
                operation["requestBody"] = new JsonObject { ["required"] = true, ["content"] = new JsonObject { ["application/json"] = media } };
                operation["description"] = "Реальный запрос к выбранному AWS API. Переводы расходуют квоту провайдера; start ставит задачу в очередь.";
            }
            if (paths[path] is null) paths[path] = new JsonObject();
            paths[path]![method.ToLowerInvariant()] = operation;
        }
        return new JsonObject
        {
            ["openapi"] = "3.0.3", ["info"] = new JsonObject { ["title"] = "FLL · развёрнутый API", ["version"] = "1",
                ["description"] = $"Endpoint AWS: {endpoint}. Показаны обнаруженные маршруты. Try it out использует локальный relay." },
            ["servers"] = new JsonArray(new JsonObject { ["url"] = endpoint, ["description"] = "AWS API; Try it out проходит через локальный relay" }),
            ["paths"] = paths, ["components"] = new JsonObject { ["securitySchemes"] = new JsonObject
            { ["Bearer"] = new JsonObject { ["type"] = "http", ["scheme"] = "bearer", ["bearerFormat"] = "JWT" } } },
        };
    }

    /// <summary>Relays a request typed in the panel. The request is read as an open object: unknown fields and non-string values have
    /// their own messages, and <c>body</c> is forwarded unchanged.</summary>
    internal static async Task<(int Code, JsonNode? Data)> Manual(ControlConfig config, Discovery discovery, IReadOnlyList<ApiRoute> routes, JsonObject value)
    {
        var endpoint = ControlAws.Endpoint(discovery.Stacks);
        var allowed = new HashSet<string>(["method", "path", "body", "authorization", "idempotency_key", "use_saved_token"], StringComparer.Ordinal);
        if (value.Any(field => !allowed.Contains(field.Key))) throw new ControlError("Неизвестные поля ручного запроса.");
        var method = Maybe(value, "method");
        var path = Maybe(value, "path");
        if (method is not ("GET" or "POST") || path is null || path.Length > 4096 || !path.StartsWith('/') || path.StartsWith("//", StringComparison.Ordinal) ||
            path.Contains('#') || path.Any(character => char.IsControl(character)))
            throw new ControlError("Нужен GET или POST к маршруту выбранного API.");
        var decoded = Uri.UnescapeDataString(path.Split('?', 2)[0]);
        if (decoded.Contains('\\') || decoded.Any(char.IsControl) || decoded.Split('/').Any(part => part is "." or "..") || !ApiPath(decoded))
            throw new ControlError("Недопустимый путь API.");
        if (!routes.Any(route => Matches(route.RouteKey ?? "", method, decoded)))
            throw new ControlError("Маршрут не найден в развёрнутом API. Обновите Swagger.");
        if (value["authorization"] is not null && Maybe(value, "authorization") is null) throw new ControlError("Некорректный bearer token.");
        if (value["use_saved_token"] is { } saved && saved.GetValueKind() is not (JsonValueKind.True or JsonValueKind.False))
            throw new ControlError("Некорректный выбор авторизации.");
        var token = Maybe(value, "authorization");
        if (string.IsNullOrEmpty(token)) token = value["use_saved_token"]?.GetValue<bool>() != false ? await ControlHealth.Token(config) : null;
        else if (token.StartsWith("Bearer ", StringComparison.Ordinal)) token = token[7..];
        if (token is { Length: > 16384 } || token?.Any(char.IsWhiteSpace) == true) throw new ControlError("Некорректный bearer token.");
        var key = Maybe(value, "idempotency_key");
        if (value["idempotency_key"] is not null && key is null || key is { Length: > 100 } || key?.Any(char.IsWhiteSpace) == true)
            throw new ControlError("Некорректный Idempotency-Key.");
        if (value["body"] is not (null or JsonObject or JsonArray)) throw new ControlError("Тело ручного запроса должно быть JSON.");
        var result = await ControlHealth.Call(endpoint, path, method, value["body"], string.IsNullOrEmpty(token) ? null : token,
            string.IsNullOrEmpty(key) ? null : key);
        return (result.Code, result.Data);
    }

    internal static bool Matches(string route, string method, string path)
    {
        if (!route.StartsWith($"{method} ", StringComparison.Ordinal)) return false;
        var template = route[(method.Length + 1)..];
        if (!ApiPath(template)) return false;
        var components = Regex.Split(template, @"\{[A-Za-z_]+\}").Select(Regex.Escape);
        return Regex.IsMatch(path, @"\A" + string.Join("[^/]+", components) + @"\z", RegexOptions.CultureInvariant);
    }

    private static bool ApiPath(string path) => path.StartsWith("/v1/", StringComparison.Ordinal) || path.StartsWith("/v2/", StringComparison.Ordinal);
    private static bool Ends(string path, params string[] endings) => endings.Any(end => path.EndsWith(end, StringComparison.Ordinal));

    private static JsonObject Body(string path)
    {
        if (path == "/v1/book-alignments")
        {
            var size = Integer();
            size["maximum"] = 2000000000;
            return Schema(new JsonObject { ["title"] = new JsonObject { ["type"] = "string", ["minLength"] = 1, ["maxLength"] = 200 },
                ["language"] = Language(), ["size_bytes"] = size, ["sha256"] = Hash() });
        }
        if (path is "/v1/alignments" or "/v2/alignments")
            return Schema(new JsonObject { ["language"] = Language(), ["profile_id"] = Enum("base-guided-v1"), ["allow_untimed_words"] = Primitive("boolean"),
                ["text"] = Schema(new JsonObject { ["size_bytes"] = Integer(), ["sha256"] = Hash() }),
                ["audio"] = Schema(new JsonObject { ["extension"] = Enum("mp3", "m4a", "wav"), ["size_bytes"] = Integer(), ["sha256"] = Hash() }) });
        if (Ends(path, "/context-analyses", "/precise-translations", "/word-explanations"))
        {
            var props = new JsonObject
            {
                ["schema_version"] = new JsonObject { ["type"] = "integer", ["enum"] = new JsonArray(1) }, ["selected_text"] = Text(), ["context"] = Text(),
                ["selection_location_utf16"] = Integer(0), ["selection_length_utf16"] = Integer(), ["source_language"] = Language(), ["target_language"] = Enum("ru"),
            };
            if (Ends(path, "word-explanations")) props["lemma"] = Text();
            else props["words_to_explain"] = ArrayOf(Text());
            var fields = props.Select(field => field.Key).ToArray();
            props["model"] = Text();
            props["reasoning_effort"] = Enum("none", "minimal", "low", "medium", "high", "xhigh");
            return Schema(props, fields);
        }
        if (Ends(path, "/sentence-questions"))
            return Schema(new JsonObject
            {
                ["schema_version"] = new JsonObject { ["type"] = "integer", ["enum"] = new JsonArray(1) },
                ["sentence"] = new JsonObject { ["type"] = "string", ["minLength"] = 1, ["maxLength"] = 1400 },
                ["selected_text"] = new JsonObject { ["type"] = "string", ["nullable"] = true, ["minLength"] = 1, ["maxLength"] = 256 },
                ["question_kind"] = Enum("why_this_form", "grammar", "other_meanings", "simpler", "custom"),
                ["question"] = new JsonObject { ["type"] = "string", ["nullable"] = true, ["minLength"] = 1, ["maxLength"] = 300 },
                ["source_language"] = Language(), ["target_language"] = Enum("ru"),
            });
        if (Ends(path, "/upload-urls")) return Schema(new JsonObject { ["part_numbers"] = ArrayOf(Integer()), ["include_text"] = Primitive("boolean") }, ["part_numbers"]);
        if (Ends(path, "/complete-upload")) return Schema(new JsonObject { ["parts"] = ArrayOf(Schema(new JsonObject { ["part_number"] = Integer(), ["etag"] = Text() })) });
        return Ends(path, "/start", "/complete", "/cancel", "/upload") ? Schema(new JsonObject()) : Primitive("object");
    }
}
