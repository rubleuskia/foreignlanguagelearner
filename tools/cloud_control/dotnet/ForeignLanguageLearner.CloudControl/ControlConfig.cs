using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlError(string message) : Exception(message);

/// <summary>
/// Validated Cloud Control settings (<c>config.json</c>, see <c>tools/cloud_control/operator-config.example.json</c>). All reads go
/// through the typed <see cref="ControlSettings"/>; <see cref="Raw"/> is the operator's document exactly as saved, because it is written
/// back verbatim, shown in the panel and fingerprinted into prepared plans (<c>config_hash</c>).
/// </summary>
internal sealed class ControlConfig
{
    public const string Region = "eu-north-1";
    public const string Operator = "ForeignLanguageLearnerOperator-prod";
    public const string OperatorAlignment = "ForeignLanguageLearnerOperatorAlignment-prod";
    public static readonly string[] Stacks = [Operator, OperatorAlignment];
    private static readonly HashSet<string> ContextFields =
    [
        "googleClientId", "googleClientSecretArn", "operatorLoginDomainPrefix", "dailyModelLimit", "questionDailyLimit", "operatorAlignment",
        "workerRepositoryName", "workerImageDigest", "openaiSecretArn", "bookWorkerLimit",
        // The oldest served version of each app (docs/OPERATOR_CLOUD.md, "Version of the app").
        "minimumIosVersion", "minimumAndroidVersion",
        // The limits of the free plan and of Premium (docs/PURCHASES.md, "Limits"): changed here, deployed without a new app version.
        "trialRequests", "trialDailyLimit", "trialDailyAttempts", "premiumRequests", "premiumDailyLimit", "premiumDailyAttempts",
        "premiumAlignmentHours", "alignmentDailyLimit", "premiumStorageGigabytes", "downloadDailyGigabytes", "freeLibraryBooks",
        "appleSignInSecretArn", "appleSignInServicesId", "appleSignInTeamId", "appleSignInKeyId",
        "appleApiSecretArn", "appleEnvironments", "appleAppId", "googlePlaySecretArn", "googlePlayPushAccount",
    ];

    /// <summary>The numeric limits of the plans with the ranges the stack accepts (OperatorStack), so a wrong number is refused here,
    /// before a deployment is prepared.</summary>
    private static readonly (string Name, int Maximum, string Label)[] PlanLimits =
    [
        ("trialRequests", 10_000, "Запросов к модели без Premium, за всё время"),
        ("trialDailyLimit", 100_000, "Запросов всех пользователей без Premium в сутки"),
        ("trialDailyAttempts", 100_000, "Попыток запроса на человека без Premium в сутки"),
        ("premiumRequests", 100_000, "Запросов к модели в месяц с Premium"),
        ("premiumDailyLimit", 100_000, "Запросов всех подписчиков Premium в сутки"),
        ("premiumDailyAttempts", 100_000, "Попыток запроса на подписчика Premium в сутки"),
        ("premiumAlignmentHours", 1000, "Часов аудио своих книг в месяц с Premium"),
        ("alignmentDailyLimit", 1000, "Своих книг на синхронизацию в сутки"),
        ("premiumStorageGigabytes", 1000, "Гигабайт своих книг в облаке на человека"),
        ("downloadDailyGigabytes", 1000, "Гигабайт скачивания книг в сутки на человека"),
    ];

    private readonly ControlSettings settings;

    private ControlConfig(JsonObject raw, ControlSettings settings)
    {
        Raw = raw;
        this.settings = settings;
        Context = (settings.Context.Value ?? []).ToDictionary(pair => pair.Key, pair => pair.Value.Value!, StringComparer.Ordinal);
    }

    // Kept verbatim: persisted, returned to the panel and fingerprinted (see the class summary).
    public JsonObject Raw { get; }
    public string Account => settings.AccountId.Value!;
    public string Profile => settings.Profile.Value!;
    /// <summary>CDK context parameters; validation guarantees every value is a single-line string.</summary>
    public IReadOnlyDictionary<string, string> Context { get; }
    public bool AudioEnabled => (Context.GetValueOrDefault("operatorAlignment") ?? "true") == "true";
    public string? AlignmentBenchmarkFile => settings.AlignmentBenchmarkFile.Value;
    public string? AccessTokenFile => settings.AccessTokenFile.Value;

    public string[] ExpectedStacks() => AudioEnabled ? [Operator, OperatorAlignment] : [Operator];

    public Dictionary<string, string> DeploymentContext()
    {
        var context = Context.ToDictionary(pair => pair.Key, pair => pair.Value, StringComparer.Ordinal);
        if (!context.ContainsKey("openaiSecretArn")) throw new ControlError("Для переводов укажите ARN секрета OpenAI в настройках.");
        context.TryAdd("dailyModelLimit", "50");
        context.TryAdd("operatorAlignment", "true");
        if (!Regex.IsMatch(context.GetValueOrDefault("googleClientId") ?? "", @"\A[0-9]+-[a-z0-9]+\.apps\.googleusercontent\.com\z"))
            throw new ControlError("Для входа оператора укажите client ID веб-клиента Google OAuth (…apps.googleusercontent.com).");
        if (!context.ContainsKey("googleClientSecretArn"))
            throw new ControlError("Для входа оператора укажите ARN секрета Google OAuth (поле client_secret).");
        if (context.TryGetValue("operatorLoginDomainPrefix", out var prefix) && !Regex.IsMatch(prefix, @"\A[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\z"))
            throw new ControlError("Префикс домена входа: строчные латинские буквы, цифры и дефис.");
        if (!Regex.IsMatch(context["dailyModelLimit"], @"\A[1-9][0-9]{0,3}\z") ||
            int.Parse(context["dailyModelLimit"], CultureInfo.InvariantCulture) > 1000)
            throw new ControlError("Дневной предел запросов к модели: от 1 до 1000.");
        if (context.TryGetValue("questionDailyLimit", out var questions) &&
            (!Regex.IsMatch(questions, @"\A[1-9][0-9]{0,3}\z") || int.Parse(questions, CultureInfo.InvariantCulture) > 1000))
            throw new ControlError("Дневной предел вопросов о предложении на человека: от 1 до 1000.");
        foreach (var (name, maximum, label) in PlanLimits)
            if (context.TryGetValue(name, out var limit) &&
                (!Regex.IsMatch(limit, @"\A[1-9][0-9]{0,5}\z") || int.Parse(limit, CultureInfo.InvariantCulture) > maximum))
                throw new ControlError($"{label} ({name}): от 1 до {maximum}.");
        if (context.TryGetValue("freeLibraryBooks", out var free) && !Regex.IsMatch(free, @"\A[a-z0-9-]{1,120}(?:,[a-z0-9-]{1,120})*\z"))
            throw new ControlError("Бесплатные книги (freeLibraryBooks): идентификаторы каталога через запятую, без пробелов.");
        foreach (var name in new[] { "minimumIosVersion", "minimumAndroidVersion" })
            if (context.TryGetValue(name, out var version) && !Regex.IsMatch(version, @"\A[0-9]{1,4}(?:\.[0-9]{1,4}){2}\z"))
                throw new ControlError($"Минимальная версия приложения ({name}): три числа через точку, например 1.2.0.");
        ValidateAppleSignIn(context);
        ValidateApple(context);
        ValidateGooglePlay(context);
        // One worker until the App Store release, four after it (docs/PRODUCTION_CHECKLIST.md); each takes 8 vCPU of the Fargate quota of 32.
        if (context.TryGetValue("bookWorkerLimit", out var workers) && !Regex.IsMatch(workers, @"\A(?:[1-9]|10)\z"))
            throw new ControlError("Предел одновременных обработчиков книг: от 1 до 10.");
        if (AudioEnabled) ValidateImage(context);
        return context;
    }

    private static void ValidateAppleSignIn(IReadOnlyDictionary<string, string> context)
    {
        if (!context.ContainsKey("appleSignInSecretArn")) return;
        if (!Regex.IsMatch(context.GetValueOrDefault("appleSignInServicesId") ?? "", @"\A[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+\z"))
            throw new ControlError("Для входа через Apple укажите appleSignInServicesId — Services ID из портала Apple Developer.");
        if (!Regex.IsMatch(context.GetValueOrDefault("appleSignInTeamId") ?? "", @"\A[A-Z0-9]{10}\z") ||
            !Regex.IsMatch(context.GetValueOrDefault("appleSignInKeyId") ?? "", @"\A[A-Z0-9]{10}\z"))
            throw new ControlError("Для входа через Apple укажите appleSignInTeamId и appleSignInKeyId — по 10 знаков.");
    }

    private static void ValidateApple(IReadOnlyDictionary<string, string> context)
    {
        var environments = context.GetValueOrDefault("appleEnvironments");
        if (environments is not (null or "Sandbox" or "Production" or "Sandbox,Production" or "Production,Sandbox"))
            throw new ControlError("Среды App Store: Sandbox, Production или обе через запятую.");
        if (context.TryGetValue("appleAppId", out var id) && !Regex.IsMatch(id, @"\A[1-9][0-9]{0,17}\z"))
            throw new ControlError("Apple ID приложения — число из App Store Connect.");
        if (environments?.Contains("Production", StringComparison.Ordinal) == true && id is null)
            throw new ControlError("Для покупок в Production укажите appleAppId — числовой Apple ID приложения.");
    }

    private static void ValidateGooglePlay(IReadOnlyDictionary<string, string> context)
    {
        var push = context.GetValueOrDefault("googlePlayPushAccount");
        if (push is not null && !Regex.IsMatch(push, @"\A[a-z0-9-]+@[a-z0-9.-]+\.gserviceaccount\.com\z"))
            throw new ControlError("googlePlayPushAccount — адрес сервисного аккаунта Google вида имя@проект.iam.gserviceaccount.com.");
        if (context.ContainsKey("googlePlaySecretArn") && push is null)
            throw new ControlError("Для покупок в Google Play укажите googlePlayPushAccount — сервисный аккаунт подписки Pub/Sub.");
    }

    private static void ValidateImage(IReadOnlyDictionary<string, string> context)
    {
        if (!Regex.IsMatch(context.GetValueOrDefault("workerRepositoryName") ?? "", @"\A[a-z0-9][a-z0-9._/-]{1,254}\z"))
            throw new ControlError("Для аудио укажите ECR-репозиторий проверенного образа обработчика.");
        if (!Regex.IsMatch(context.GetValueOrDefault("workerImageDigest") ?? "", @"\Asha256:[a-f0-9]{64}\z"))
            throw new ControlError("Для аудио нужен неизменяемый digest образа sha256:…");
    }

    private static void Index(JsonNode? node)
    {
        if (node is JsonObject obj) foreach (var (_, child) in obj) Index(child);
        else if (node is JsonArray array) foreach (var child in array) Index(child);
    }

    public static ControlConfig Validate(JsonObject value)
    {
        // Indexing the document rejects duplicate keys (ArgumentException), as reading the open object always did.
        Index(value);
        ControlSettings settings;
        try { settings = value.Deserialize<ControlSettings>() ?? throw new ControlError("Ожидался JSON-объект."); }
        catch (JsonException) { throw new ControlError("Неизвестные поля настройки."); }
        if (settings.AccountId.Value is not { } account || !Regex.IsMatch(account, @"\A[0-9]{12}\z"))
            throw new ControlError("Нужен 12-значный AWS project ID.");
        if (settings.Region.Value != Region) throw new ControlError("Облачные стеки поддерживают регион eu-north-1.");
        // Saved configurations of the operator panel still carry the former stage switch; only the operator value remains valid.
        if (settings.DeploymentMode.Present && settings.DeploymentMode.Value != "operator")
            throw new ControlError("Поддерживается только операторское развёртывание (deployment_mode: operator).");
        if (settings.Profile.Value is not { } profile || !Regex.IsMatch(profile, @"\A[\w.@+-]{1,100}\z"))
            throw new ControlError("Укажите имя локального AWS-профиля.");
        if (settings.Context.Present && settings.Context.Value is null) throw new ControlError("Ожидаются параметры CDK в JSON.");
        foreach (var (key, node) in settings.Context.Value ?? [])
        {
            if (!ContextFields.Contains(key) || node.Value is not { } text || text.Length > 2048 || text.Contains('\n'))
                throw new ControlError("Допускаются только перечисленные параметры CDK.");
            if (key is "openaiSecretArn" or "googleClientSecretArn" or "appleSignInSecretArn" or "appleApiSecretArn" or "googlePlaySecretArn" &&
                !Regex.IsMatch(text, $@"\Aarn:aws:secretsmanager:{Region}:{account}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
                throw new ControlError($"Для {key} укажите полный ARN секрета в выбранном проекте.");
            if (key == "operatorAlignment" && text is not ("true" or "false"))
                throw new ControlError($"Для {key} укажите true или false.");
        }
        foreach (var (field, path) in new[]
        {
            ("alignment_benchmark_file", settings.AlignmentBenchmarkFile), ("access_token_file", settings.AccessTokenFile),
        })
            if (path.Present && (path.Value is null || !Path.IsPathFullyQualified(path.Value)))
                throw new ControlError($"Для {field} укажите абсолютный локальный путь.");
        return new ControlConfig(value, settings);
    }
}

/// <summary>
/// The settings document. Every field is <see cref="Lenient{T}"/> so that a value of the wrong JSON type is reported by
/// <see cref="ControlConfig.Validate"/> with its own message, in the same order as the checks, instead of failing deserialization;
/// only an unknown field fails deserialization.
/// </summary>
[JsonUnmappedMemberHandling(JsonUnmappedMemberHandling.Disallow)]
internal sealed record ControlSettings
{
    [JsonPropertyName("account_id")] public Lenient<string> AccountId { get; init; }
    [JsonPropertyName("region")] public Lenient<string> Region { get; init; }
    [JsonPropertyName("profile")] public Lenient<string> Profile { get; init; }
    [JsonPropertyName("context")] public Lenient<Dictionary<string, Lenient<string>>> Context { get; init; }
    [JsonPropertyName("alignment_benchmark_file")] public Lenient<string> AlignmentBenchmarkFile { get; init; }
    [JsonPropertyName("access_token_file")] public Lenient<string> AccessTokenFile { get; init; }
    [JsonPropertyName("deployment_mode")] public Lenient<string> DeploymentMode { get; init; }
}

/// <summary>
/// A field read without failing on a wrong JSON type: <see cref="Present"/> tells whether the key exists, <see cref="Value"/> is set
/// only when the JSON value has the expected kind (a string for <c>string</c>, an array for lists, an object otherwise).
/// </summary>
[JsonConverter(typeof(LenientConverterFactory))]
internal readonly record struct Lenient<T>(bool Present, T? Value);

internal sealed class LenientConverterFactory : JsonConverterFactory
{
    public override bool CanConvert(Type type) => type.IsGenericType && type.GetGenericTypeDefinition() == typeof(Lenient<>);

    public override JsonConverter CreateConverter(Type type, JsonSerializerOptions options) =>
        (JsonConverter)Activator.CreateInstance(typeof(LenientConverter<>).MakeGenericType(type.GetGenericArguments()[0]))!;

    private sealed class LenientConverter<T> : JsonConverter<Lenient<T>>
    {
        public override Lenient<T> Read(ref Utf8JsonReader reader, Type type, JsonSerializerOptions options)
        {
            var expected = typeof(T) == typeof(string) ? JsonTokenType.String
                : typeof(System.Collections.IEnumerable).IsAssignableFrom(typeof(T)) && !typeof(System.Collections.IDictionary).IsAssignableFrom(typeof(T))
                    ? JsonTokenType.StartArray : JsonTokenType.StartObject;
            if (reader.TokenType != expected)
            {
                reader.Skip();
                return new(true, default);
            }
            return new(true, JsonSerializer.Deserialize<T>(ref reader, options));
        }

        public override void Write(Utf8JsonWriter writer, Lenient<T> value, JsonSerializerOptions options) =>
            JsonSerializer.Serialize(writer, value.Value, options);
    }
}

internal static class ControlJson
{
    public static string? Maybe(JsonObject data, string field) =>
        data[field] is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;
    public static string Value(JsonObject data, string field) => Maybe(data, field) ?? throw new ControlError($"Отсутствует поле {field}.");
    /// <summary>A required field of a typed AWS or panel document; reports a missing value like <see cref="Value"/> does.</summary>
    public static string Required(string? value, string field) => value ?? throw new ControlError($"Отсутствует поле {field}.");
    public static string Digest<T>(T value) => CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(value), asciiOnly: true);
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
