using System.Diagnostics;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlHealth
{
    private static readonly HttpClient Http = new(new HttpClientHandler { AllowAutoRedirect = false });

    private static readonly SemaphoreSlim Refreshing = new(1, 1);
    private static (string Key, string Token, DateTimeOffset Until)? minted;

    /// <summary>
    /// The saved test token. The file holds either one Cognito access token or an operator session written by
    /// `operator-login --session-output` ({"client_id", "login_url", "refresh_token"}); a session is exchanged for a short-lived access token,
    /// cached in memory until a minute before it expires. Neither value is returned to the UI or written to reports.
    /// </summary>
    public static async Task<string?> Token(ControlConfig config)
    {
        if (config.AccessTokenFile is not { } path) return null;
        if (!OperatingSystem.IsWindows() && (File.GetUnixFileMode(path) & (UnixFileMode)0x3f) != 0)
            throw new ControlError("Файл access token должен быть доступен только владельцу (chmod 600).");
        var text = File.ReadAllText(path).Trim();
        if (Session(text) is not var (client, login, refresh))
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
                var (token, seconds) = await ForeignLanguageLearner.Release.OperatorLogin.Refresh(login, client, refresh);
                minted = (key, token, DateTimeOffset.UtcNow.AddSeconds(Math.Max(0, seconds - 60)));
                return token;
            }
            catch (InvalidOperationException error)
            {
                // The message names only the OAuth error (e.g. invalid_grant for an expired or revoked session).
                throw new ControlError($"Не удалось обновить сессию оператора: {error.Message}. Если она истекла, выполните operator-login --session-output заново.");
            }
        }
        finally { Refreshing.Release(); }
    }

    internal static (string Client, string Login, string Refresh)? Session(string text)
    {
        if (!text.StartsWith('{')) return null;
        SessionFile? value;
        try { value = JsonSerializer.Deserialize<SessionFile>(text, Strict); }
        catch (JsonException) { value = null; }
        if (value?.ClientId is not { Length: > 0 and <= 128 } client || client.Any(character => !char.IsAsciiLetterOrDigit(character)) ||
            value.RefreshToken is not { Length: > 20 and <= 16384 } refresh || refresh.Any(char.IsWhiteSpace) ||
            value.LoginUrl is not { Length: <= 256 } raw || !ValidLogin(raw, out var login))
            throw new ControlError("В файле ожидается access token или сессия оператора от operator-login.");
        return (client, login, refresh);
    }

    private static bool ValidLogin(string raw, out string login)
    {
        try { login = ForeignLanguageLearner.Release.OperatorLogin.LoginUrl(raw); return login == raw; }
        catch (ArgumentException) { login = ""; return false; }
    }

    private static readonly JsonSerializerOptions Strict = new() { AllowDuplicateProperties = false };

    /// <summary>The file written by <c>operator-login --session-output</c>: exactly these three string fields.</summary>
    [JsonUnmappedMemberHandling(JsonUnmappedMemberHandling.Disallow)]
    private sealed record SessionFile(
        [property: JsonPropertyName("client_id"), JsonRequired] string? ClientId,
        [property: JsonPropertyName("login_url"), JsonRequired] string? LoginUrl,
        [property: JsonPropertyName("refresh_token"), JsonRequired] string? RefreshToken);

    /// <summary>Calls the deployed API. The response stays an open document: the manual relay returns it to the panel verbatim, and the
    /// API checks read it through their typed reply models.</summary>
    public static async Task<(int Code, JsonNode? Data, long Latency)> Call(string endpoint, string path, string method = "GET",
        object? body = null, string? token = null, string? key = null, CancellationToken cancellation = default)
    {
        using var request = new HttpRequestMessage(new HttpMethod(method), endpoint + path);
        request.Headers.UserAgent.ParseAdd("FLL-Local-Control/1");
        if (token is not null) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        if (key is not null) request.Headers.Add("Idempotency-Key", key);
        if (body is not null) request.Content = JsonContent.Create(body, body.GetType());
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

    /// <summary>Runs the API checks. The report is a progress document: <paramref name="checkpoint"/> stores it in the operation record
    /// after every probe, and rows gain fields as a probe advances.</summary>
    public static async Task<HealthReport> Run(ControlConfig config, IEnumerable<StackSnapshot> snapshot, string mode, Action<HealthReport> checkpoint)
    {
        var check = await HealthCheck.Start(config, snapshot, mode, checkpoint);
        await check.ProbeAnonymous();
        await check.ProbeAuthenticated();
        if (mode == "inference" && !check.Failed) await check.ProbeInference();
        return check.Finish();
    }

    internal static TranslationSample Sample(string kind) => new()
    {
        WordsToExplain = kind == "context" ? ["dom"] : null,
        Lemma = kind == "context" ? null : "dom",
    };
}

/// <summary>The sample sentence question used as the Swagger example of <c>POST /v1/sentence-questions</c>. The nullable fields are
/// part of the body and are written as <c>null</c>.</summary>
internal sealed record QuestionSample
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("sentence")] public string Sentence { get; init; } = "To jest dom.";
    [JsonPropertyName("selected_text")] public string? SelectedText { get; init; } = "jest";
    [JsonPropertyName("question_kind")] public string QuestionKind { get; init; } = "why_this_form";
    [JsonPropertyName("question")] public string? Question { get; init; }
    [JsonPropertyName("source_language")] public string SourceLanguage { get; init; } = "pl";
    [JsonPropertyName("target_language")] public string TargetLanguage { get; init; } = "ru";
}

/// <summary>The sample translation request used as the Swagger example and by the inference check.</summary>
internal sealed record TranslationSample
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("selected_text")] public string SelectedText { get; init; } = "dom";
    [JsonPropertyName("context")] public string Context { get; init; } = "To jest dom.";
    [JsonPropertyName("selection_location_utf16")] public int SelectionLocation { get; init; } = 8;
    [JsonPropertyName("selection_length_utf16")] public int SelectionLength { get; init; } = 3;
    [JsonPropertyName("source_language")] public string SourceLanguage { get; init; } = "pl";
    [JsonPropertyName("target_language")] public string TargetLanguage { get; init; } = "ru";
    [JsonPropertyName("words_to_explain"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<string>? WordsToExplain { get; init; }
    [JsonPropertyName("lemma"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Lemma { get; init; }
}
