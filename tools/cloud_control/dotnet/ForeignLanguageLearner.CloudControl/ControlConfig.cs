using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlError(string message) : Exception(message);

internal sealed class ControlConfig(JsonObject raw)
{
    public const string Region = "eu-north-1";
    public const string Operator = "ForeignLanguageLearnerOperator-prod";
    public const string OperatorAlignment = "ForeignLanguageLearnerOperatorAlignment-prod";
    public const string Foundation = "ForeignLanguageLearnerCloudFoundation-prod";
    public const string Billing = "ForeignLanguageLearnerCloudBilling-prod";
    public const string Translation = "ForeignLanguageLearnerCloudTranslation-prod";
    public const string PaidAlignment = "ForeignLanguageLearnerPaidAlignment-prod";
    public static readonly string[] Stacks = [Foundation, Billing, Translation, PaidAlignment, Operator, OperatorAlignment];
    private static readonly HashSet<string> Fields =
        ["account_id", "region", "profile", "context", "apple_roots", "root_sha256", "policy_file", "alignment_benchmark_file", "access_token_file", "deployment_mode"];
    private static readonly HashSet<string> ContextFields =
    [
        "appleClientId", "appleTeamId", "appleSignInKeyId", "appleSignInSecretArn", "appleApiSecretArn", "openaiSecretArn",
        "callbackUrl", "loginDomainPrefix", "appleProducts", "appAppleId", "acceptTranslations", "paidAlignment", "cloudComponents",
        "workerRepositoryName", "workerImageDigest", "operatorUsername", "dailyModelLimit", "operatorAlignment",
    ];
    private static readonly string[] SubscriptionFields =
        ["appleClientId", "appleTeamId", "appleSignInKeyId", "appleSignInSecretArn", "appleApiSecretArn", "callbackUrl", "loginDomainPrefix", "appleProducts", "appAppleId"];
    private static readonly string[] OperatorFields =
        ["operatorUsername", "dailyModelLimit", "operatorAlignment", "workerRepositoryName", "workerImageDigest", "openaiSecretArn"];

    public JsonObject Raw => raw;
    public string Account => ControlJson.Value(raw, "account_id");
    public string Profile => ControlJson.Value(raw, "profile");
    public string Mode => ControlJson.Maybe(raw, "deployment_mode") ?? "subscription";
    public bool IsOperator => Mode == "operator";
    public JsonObject Context => raw["context"] as JsonObject ?? new JsonObject();
    public bool AudioEnabled => IsOperator && (ControlJson.Maybe(Context, "operatorAlignment") ?? "true") == "true";
    public bool PaidAudioEnabled => !IsOperator && ControlJson.Maybe(Context, "paidAlignment") == "true";
    public bool IncludesTranslation => !IsOperator && ControlJson.Maybe(Context, "cloudComponents") != "billing";
    public string? Get(string name) => ControlJson.Maybe(raw, name);

    public string[] ExpectedStacks() => IsOperator ? (AudioEnabled ? [Operator, OperatorAlignment] : [Operator])
        : [Foundation, Billing, .. IncludesTranslation ? new[] { Translation } : [], .. PaidAudioEnabled ? new[] { PaidAlignment } : []];

    public Dictionary<string, string> DeploymentContext()
    {
        var context = Context.Where(pair => !IsOperator || OperatorFields.Contains(pair.Key, StringComparer.Ordinal))
            .ToDictionary(pair => pair.Key, pair => pair.Value!.GetValue<string>(), StringComparer.Ordinal);
        if (IsOperator)
        {
            if (!context.ContainsKey("openaiSecretArn")) throw new ControlError("Для переводов укажите ARN секрета OpenAI в настройках первого этапа.");
            context.TryAdd("operatorUsername", "operator");
            context.TryAdd("dailyModelLimit", "50");
            context.TryAdd("operatorAlignment", "true");
            if (!Regex.IsMatch(context["operatorUsername"], @"\A[A-Za-z0-9_.@+-]{1,64}\z"))
                throw new ControlError("Логин оператора: 1–64 латинских символа, цифры или _.@+-.");
            if (!Regex.IsMatch(context["dailyModelLimit"], @"\A[1-9][0-9]{0,3}\z") ||
                int.Parse(context["dailyModelLimit"], CultureInfo.InvariantCulture) > 1000)
                throw new ControlError("Дневной предел запросов к модели: от 1 до 1000.");
            if (AudioEnabled) ValidateImage(context);
            return context;
        }
        var required = IncludesTranslation ? SubscriptionFields.Append("openaiSecretArn") : SubscriptionFields;
        var missing = required.Where(field => !context.ContainsKey(field)).Order(StringComparer.Ordinal).ToArray();
        if (missing.Length > 0) throw new ControlError($"Заполните параметры деплоя: {string.Join(", ", missing)}");
        if (!Regex.IsMatch(context["appAppleId"], @"\A[1-9][0-9]*\z")) throw new ControlError("Для prod нужен числовой appAppleId из App Store Connect.");
        if (Get("apple_roots") is null || Get("policy_file") is null || raw["root_sha256"] is not JsonArray { Count: > 0 })
            throw new ControlError("Укажите каталог Apple DER roots, проверенные SHA-256 и файл политики.");
        if (PaidAudioEnabled) ValidateImage(context);
        return context;
    }

    private static void ValidateImage(IReadOnlyDictionary<string, string> context)
    {
        if (!Regex.IsMatch(context.GetValueOrDefault("workerRepositoryName") ?? "", @"\A[a-z0-9][a-z0-9._/-]{1,254}\z"))
            throw new ControlError("Для аудио укажите ECR-репозиторий проверенного образа обработчика.");
        if (!Regex.IsMatch(context.GetValueOrDefault("workerImageDigest") ?? "", @"\Asha256:[a-f0-9]{64}\z"))
            throw new ControlError("Для аудио нужен неизменяемый digest образа sha256:…");
    }

    public static ControlConfig Validate(JsonObject value)
    {
        if (value.Any(field => !Fields.Contains(field.Key))) throw new ControlError("Неизвестные поля настройки.");
        if (ControlJson.Maybe(value, "account_id") is not { } account || !Regex.IsMatch(account, @"\A[0-9]{12}\z"))
            throw new ControlError("Нужен 12-значный AWS project ID.");
        if (ControlJson.Maybe(value, "region") != Region) throw new ControlError("Облачные стеки поддерживают регион eu-north-1.");
        if ((ControlJson.Maybe(value, "deployment_mode") ?? "subscription") is not ("operator" or "subscription"))
            throw new ControlError("Выберите первый или второй этап развёртывания.");
        if (ControlJson.Maybe(value, "profile") is not { } profile || !Regex.IsMatch(profile, @"\A[\w.@+-]{1,100}\z"))
            throw new ControlError("Укажите имя локального AWS-профиля.");
        if (value.ContainsKey("context") && value["context"] is not JsonObject) throw new ControlError("Ожидаются параметры CDK в JSON.");
        var config = new ControlConfig(value);
        foreach (var (key, node) in config.Context)
        {
            if (!ContextFields.Contains(key) || node is not JsonValue json || !json.TryGetValue<string>(out var text) ||
                text.Length > 2048 || text.Contains('\n'))
                throw new ControlError("Допускаются только перечисленные параметры CDK.");
            if (key is "appleSignInSecretArn" or "appleApiSecretArn" or "openaiSecretArn" &&
                !Regex.IsMatch(text, $@"\Aarn:aws:secretsmanager:{Region}:{account}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
                throw new ControlError($"Для {key} укажите полный ARN секрета в выбранном проекте.");
            if (key is "acceptTranslations" or "paidAlignment" or "operatorAlignment" && text is not ("true" or "false"))
                throw new ControlError($"Для {key} укажите true или false.");
            if (key == "cloudComponents" && text is not ("billing" or "all")) throw new ControlError("Укажите billing или all.");
        }
        foreach (var field in new[] { "apple_roots", "policy_file", "alignment_benchmark_file", "access_token_file" })
            if (value.ContainsKey(field) && (ControlJson.Maybe(value, field) is not { } path || !Path.IsPathFullyQualified(path)))
                throw new ControlError($"Для {field} укажите абсолютный локальный путь.");
        if (value.ContainsKey("root_sha256") && (value["root_sha256"] is not JsonArray hashes ||
            hashes.Any(hash => hash is not JsonValue item || !item.TryGetValue<string>(out var text) || text.Length != 64 || !text.All(char.IsAsciiHexDigit))))
            throw new ControlError("Отпечатки сертификатов должны быть SHA-256 в hex.");
        return config;
    }
}

internal static class ControlJson
{
    public static string? Maybe(JsonObject data, string field) =>
        data[field] is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;
    public static string Value(JsonObject data, string field) => Maybe(data, field) ?? throw new ControlError($"Отсутствует поле {field}.");
    public static string Digest(JsonNode value) => CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(value), asciiOnly: true);
    public static JsonArray Array(JsonObject obj, string key) => obj[key] as JsonArray ?? [];
    /// <summary>A parentless copy of an array field, safe to attach to another JSON object.</summary>
    public static JsonArray Detached(JsonObject obj, string key) => Array(obj, key).DeepClone().AsArray();
    public static IEnumerable<JsonObject> Objects(JsonObject obj, string key) => Array(obj, key).OfType<JsonObject>();
    public static string Stamp() => DateTimeOffset.UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss.ffffffzzz", CultureInfo.InvariantCulture);

    public static JsonObject Read(string path) => JsonNode.Parse(File.ReadAllText(path))?.AsObject() ?? throw new ControlError("Ожидался JSON-объект.");

    public static void Write(string path, JsonNode value)
    {
        var temp = $"{path}.{Guid.NewGuid():N}.tmp";
        try
        {
            var options = new FileStreamOptions { Mode = FileMode.CreateNew, Access = FileAccess.Write };
            if (!OperatingSystem.IsWindows()) options.UnixCreateMode = UnixFileMode.UserRead | UnixFileMode.UserWrite;
            using (var stream = new FileStream(temp, options)) JsonSerializer.Serialize(stream, value, new JsonSerializerOptions { WriteIndented = true });
            File.Move(temp, path, overwrite: true);
        }
        finally { File.Delete(temp); }
    }
}
