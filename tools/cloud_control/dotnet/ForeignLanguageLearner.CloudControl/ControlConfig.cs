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
    public const string Foundation = "ForeignLanguageLearnerCloudFoundation-prod";
    public const string Billing = "ForeignLanguageLearnerCloudBilling-prod";
    public const string Translation = "ForeignLanguageLearnerCloudTranslation-prod";
    public const string PaidAlignment = "ForeignLanguageLearnerPaidAlignment-prod";
    public static readonly string[] Stacks = [Foundation, Billing, Translation, PaidAlignment, Operator, OperatorAlignment];
    private static readonly HashSet<string> ContextFields =
    [
        "appleClientId", "appleTeamId", "appleSignInKeyId", "appleSignInSecretArn", "appleApiSecretArn", "openaiSecretArn",
        "callbackUrl", "loginDomainPrefix", "appleProducts", "appAppleId", "acceptTranslations", "paidAlignment", "cloudComponents",
        "workerRepositoryName", "workerImageDigest", "googleClientId", "googleClientSecretArn", "operatorLoginDomainPrefix",
        "dailyModelLimit", "operatorAlignment",
    ];
    private static readonly string[] SubscriptionFields =
        ["appleClientId", "appleTeamId", "appleSignInKeyId", "appleSignInSecretArn", "appleApiSecretArn", "callbackUrl", "loginDomainPrefix", "appleProducts", "appAppleId"];
    private static readonly string[] OperatorFields =
        ["googleClientId", "googleClientSecretArn", "operatorLoginDomainPrefix", "dailyModelLimit", "operatorAlignment",
            "workerRepositoryName", "workerImageDigest", "openaiSecretArn"];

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
    public string Mode => settings.DeploymentMode.Value ?? "subscription";
    public bool IsOperator => Mode == "operator";
    /// <summary>CDK context parameters; validation guarantees every value is a single-line string.</summary>
    public IReadOnlyDictionary<string, string> Context { get; }
    public bool AudioEnabled => IsOperator && (Context.GetValueOrDefault("operatorAlignment") ?? "true") == "true";
    public bool PaidAudioEnabled => !IsOperator && Context.GetValueOrDefault("paidAlignment") == "true";
    public bool IncludesTranslation => !IsOperator && Context.GetValueOrDefault("cloudComponents") != "billing";
    public string? AppleRoots => settings.AppleRoots.Value;
    public string? PolicyFile => settings.PolicyFile.Value;
    public string? AlignmentBenchmarkFile => settings.AlignmentBenchmarkFile.Value;
    public string? AccessTokenFile => settings.AccessTokenFile.Value;
    public IReadOnlyList<string> RootSha256 => (settings.RootSha256.Value ?? []).Select(hash => hash.Value!).ToArray();

    public string[] ExpectedStacks() => IsOperator ? (AudioEnabled ? [Operator, OperatorAlignment] : [Operator])
        : [Foundation, Billing, .. IncludesTranslation ? new[] { Translation } : [], .. PaidAudioEnabled ? new[] { PaidAlignment } : []];

    public Dictionary<string, string> DeploymentContext()
    {
        var context = Context.Where(pair => !IsOperator || OperatorFields.Contains(pair.Key, StringComparer.Ordinal))
            .ToDictionary(pair => pair.Key, pair => pair.Value, StringComparer.Ordinal);
        if (IsOperator)
        {
            if (!context.ContainsKey("openaiSecretArn")) throw new ControlError("Для переводов укажите ARN секрета OpenAI в настройках первого этапа.");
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
            if (AudioEnabled) ValidateImage(context);
            return context;
        }
        var required = IncludesTranslation ? SubscriptionFields.Append("openaiSecretArn") : SubscriptionFields;
        var missing = required.Where(field => !context.ContainsKey(field)).Order(StringComparer.Ordinal).ToArray();
        if (missing.Length > 0) throw new ControlError($"Заполните параметры деплоя: {string.Join(", ", missing)}");
        if (!Regex.IsMatch(context["appAppleId"], @"\A[1-9][0-9]*\z")) throw new ControlError("Для prod нужен числовой appAppleId из App Store Connect.");
        if (AppleRoots is null || PolicyFile is null || RootSha256.Count == 0)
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
        if ((settings.DeploymentMode.Value ?? "subscription") is not ("operator" or "subscription"))
            throw new ControlError("Выберите первый или второй этап развёртывания.");
        if (settings.Profile.Value is not { } profile || !Regex.IsMatch(profile, @"\A[\w.@+-]{1,100}\z"))
            throw new ControlError("Укажите имя локального AWS-профиля.");
        if (settings.Context.Present && settings.Context.Value is null) throw new ControlError("Ожидаются параметры CDK в JSON.");
        foreach (var (key, node) in settings.Context.Value ?? [])
        {
            if (!ContextFields.Contains(key) || node.Value is not { } text || text.Length > 2048 || text.Contains('\n'))
                throw new ControlError("Допускаются только перечисленные параметры CDK.");
            if (key is "appleSignInSecretArn" or "appleApiSecretArn" or "openaiSecretArn" or "googleClientSecretArn" &&
                !Regex.IsMatch(text, $@"\Aarn:aws:secretsmanager:{Region}:{account}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
                throw new ControlError($"Для {key} укажите полный ARN секрета в выбранном проекте.");
            if (key is "acceptTranslations" or "paidAlignment" or "operatorAlignment" && text is not ("true" or "false"))
                throw new ControlError($"Для {key} укажите true или false.");
            if (key == "cloudComponents" && text is not ("billing" or "all")) throw new ControlError("Укажите billing или all.");
        }
        foreach (var (field, path) in new[]
        {
            ("apple_roots", settings.AppleRoots), ("policy_file", settings.PolicyFile),
            ("alignment_benchmark_file", settings.AlignmentBenchmarkFile), ("access_token_file", settings.AccessTokenFile),
        })
            if (path.Present && (path.Value is null || !Path.IsPathFullyQualified(path.Value)))
                throw new ControlError($"Для {field} укажите абсолютный локальный путь.");
        if (settings.RootSha256.Present && (settings.RootSha256.Value is not { } hashes ||
            hashes.Any(hash => hash.Value is not { Length: 64 } text || !text.All(char.IsAsciiHexDigit))))
            throw new ControlError("Отпечатки сертификатов должны быть SHA-256 в hex.");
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
    [JsonPropertyName("apple_roots")] public Lenient<string> AppleRoots { get; init; }
    [JsonPropertyName("root_sha256")] public Lenient<List<Lenient<string>>> RootSha256 { get; init; }
    [JsonPropertyName("policy_file")] public Lenient<string> PolicyFile { get; init; }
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
