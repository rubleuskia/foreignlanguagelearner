using System.Diagnostics;
using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

/// <summary>
/// Operator sign-in for local tools: Google through the operator pool's hosted login (authorization code + PKCE) with the
/// browser returning to a one-shot listener on <see cref="CallbackUrl"/>. Nothing is typed into the terminal.
/// </summary>
internal static class OperatorLogin
{
    /// <summary>Registered on the operator app client (<c>OperatorSignIn.LocalCallbackUrl</c>).</summary>
    public const string CallbackUrl = "http://localhost:53180/callback";
    internal const string Scope = "openid email profile aws.cognito.signin.user.admin";

    public static async Task<int> Run(string[] arguments)
    {
        var options = ReleaseArguments.Parse(arguments);
        var client = ClientId(options.Required("--client-id"));
        var login = LoginUrl(options.Required("--login-url"));
        // --output keeps a 15-minute access token; --session-output keeps the refresh token so Cloud Control can mint access tokens
        // itself until the refresh token expires (OperatorStack RefreshTokenValidity).
        var access = options.Optional("--output");
        var session = options.Optional("--session-output");
        if ((access is null) == (session is null)) throw new ArgumentException("Supply exactly one of --output or --session-output");
        var output = Path.GetFullPath(access ?? session!);
        options.RequireComplete();
        if (File.Exists(output)) throw new IOException("Choose a new file for the operator credentials");

        var request = new OperatorAuthorization(login, client);
        var code = await WaitForCode(request, TimeSpan.FromMinutes(5));
        using var http = Http();
        var tokens = await Token(http, login, new()
        {
            ["grant_type"] = "authorization_code", ["client_id"] = client, ["redirect_uri"] = CallbackUrl,
            ["code"] = code, ["code_verifier"] = request.Verifier,
        });

        var file = new FileStreamOptions { Mode = FileMode.CreateNew, Access = FileAccess.Write };
        if (OperatingSystem.IsWindows()) Directory.CreateDirectory(Path.GetDirectoryName(output)!);
        else
        {
            Directory.CreateDirectory(Path.GetDirectoryName(output)!, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
            file.UnixCreateMode = UnixFileMode.UserRead | UnixFileMode.UserWrite;
        }
        await using var stream = new FileStream(output, file);
        await using var writer = new StreamWriter(stream);
        if (session is null)
        {
            await writer.WriteAsync(tokens.AccessToken!);
            Console.WriteLine($"Access token saved to {output}");
            Console.WriteLine($"Expires in {tokens.ExpiresIn} seconds");
            return 0;
        }
        if (tokens.RefreshToken is not { Length: > 0 } refresh) throw new InvalidOperationException("Cognito returned no refresh token");
        await writer.WriteAsync(Session(client, login, refresh));
        Console.WriteLine($"Operator session saved to {output}");
        Console.WriteLine("Cloud Control refreshes access tokens from it until the refresh token expires");
        return 0;
    }

    internal static string Session(string client, string login, string refresh) =>
        JsonSerializer.Serialize(new OperatorSession(client, login, refresh));

    /// <summary>Exchanges a saved operator session for a fresh access token and its lifetime in seconds.</summary>
    internal static async Task<(string Token, int Seconds)> Refresh(string login, string client, string refresh, CancellationToken cancellation = default)
    {
        using var http = Http();
        var tokens = await Token(http, LoginUrl(login), new()
        {
            ["grant_type"] = "refresh_token", ["client_id"] = ClientId(client), ["refresh_token"] = refresh,
        }, cancellation);
        return (tokens.AccessToken!, tokens.ExpiresIn);
    }

    internal static string ClientId(string value) => Regex.IsMatch(value, @"\A[A-Za-z0-9]{1,128}\z") ? value
        : throw new ArgumentException("--client-id must be the operator app client ID (stack output ClientId)");

    /// <summary>The hosted login base URL (stack output LoginUrl): https, a host and nothing else.</summary>
    internal static string LoginUrl(string value) =>
        Uri.TryCreate(value.TrimEnd('/'), UriKind.Absolute, out var url) && url.Scheme == Uri.UriSchemeHttps && url.IsDefaultPort &&
        url.AbsolutePath == "/" && url.Query.Length == 0 && url.Fragment.Length == 0 && url.UserInfo.Length == 0
            ? $"https://{url.Host}"
            : throw new ArgumentException("--login-url must be the operator hosted login URL (stack output LoginUrl)");

    private static HttpClient Http() => new(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(20) };

    /// <summary>Opens the browser on Google's sign-in and waits for the single callback that carries this request's state.</summary>
    private static async Task<string> WaitForCode(OperatorAuthorization request, TimeSpan timeout)
    {
        using var listener = new HttpListener();
        listener.Prefixes.Add(CallbackUrl[..CallbackUrl.LastIndexOf('/')] + "/");
        try { listener.Start(); }
        catch (HttpListenerException) { throw new InvalidOperationException("Port 53180 is busy: close the other operator-login and retry"); }
        var url = request.Url();
        Console.WriteLine("Sign in with the operator's Google account in the browser.");
        Console.WriteLine($"If it did not open, visit: {url}");
        OpenBrowser(url);
        using var deadline = new CancellationTokenSource(timeout);
        while (true)
        {
            HttpListenerContext context;
            try { context = await listener.GetContextAsync().WaitAsync(deadline.Token); }
            catch (OperationCanceledException) { throw new InvalidOperationException("Timed out waiting for the Google sign-in"); }
            if (context.Request.Url?.AbsolutePath != "/callback") { Reply(context, 404, "Not found"); continue; }
            try
            {
                var code = request.Code(context.Request.Url.Query);
                Reply(context, 200, "Operator sign-in complete. You can close this tab.");
                return code;
            }
            catch (InvalidOperationException error)
            {
                Reply(context, 400, "Operator sign-in failed. Return to the terminal.");
                throw new InvalidOperationException(error.Message);
            }
        }
    }

    private static void Reply(HttpListenerContext context, int status, string text)
    {
        var body = Encoding.UTF8.GetBytes(text);
        context.Response.StatusCode = status;
        context.Response.ContentType = "text/plain; charset=utf-8";
        context.Response.OutputStream.Write(body);
        context.Response.Close();
    }

    private static void OpenBrowser(string url)
    {
        var command = OperatingSystem.IsMacOS() ? "open" : OperatingSystem.IsWindows() ? "explorer" : "xdg-open";
        try { using var _ = Process.Start(new ProcessStartInfo(command) { ArgumentList = { url }, UseShellExecute = false }); }
        catch (System.ComponentModel.Win32Exception) { }
    }

    private static async Task<CognitoTokens> Token(HttpClient http, string login, Dictionary<string, string> fields,
        CancellationToken cancellation = default)
    {
        try
        {
            using var content = new FormUrlEncodedContent(fields);
            using var reply = await http.PostAsync(login + "/oauth2/token", content, cancellation);
            if (!reply.IsSuccessStatusCode)
            {
                // The token endpoint names the reason (invalid_grant for an expired or revoked session); it never echoes tokens.
                var error = await reply.Content.ReadFromJsonAsync<OAuthError>(cancellation);
                throw new InvalidOperationException($"Cognito token request failed with HTTP {(int)reply.StatusCode}: {error?.Error ?? "unknown error"}");
            }
            var tokens = await reply.Content.ReadFromJsonAsync<CognitoTokens>(cancellation);
            return tokens is { AccessToken.Length: > 0, ExpiresIn: > 0 } ? tokens
                : throw new InvalidOperationException("Cognito returned no access token");
        }
        catch (Exception error) when (error is JsonException or HttpRequestException or TaskCanceledException)
        {
            throw new InvalidOperationException("Could not complete the Cognito token request");
        }
    }
}

/// <summary>One authorization request: PKCE verifier and state, the Google-only authorize URL, and the callback check.</summary>
internal sealed class OperatorAuthorization(string login, string client)
{
    public string Verifier { get; } = Random();
    public string State { get; } = Random();

    public string Url() => login + "/oauth2/authorize?" + string.Join('&', new Dictionary<string, string>
    {
        ["response_type"] = "code", ["client_id"] = client, ["redirect_uri"] = OperatorLogin.CallbackUrl,
        ["identity_provider"] = "Google", ["scope"] = OperatorLogin.Scope, ["state"] = State,
        ["code_challenge"] = Base64Url(SHA256.HashData(Encoding.ASCII.GetBytes(Verifier))), ["code_challenge_method"] = "S256",
    }.Select(pair => $"{pair.Key}={Uri.EscapeDataString(pair.Value)}"));

    /// <summary>The code from a callback query that carries exactly this request's state, one code and no error.</summary>
    public string Code(string query)
    {
        var fields = query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries)
            .Select(part => part.Split('=', 2)).Select(pair => (Key: Uri.UnescapeDataString(pair[0]),
                Value: pair.Length == 2 ? Uri.UnescapeDataString(pair[1].Replace('+', ' ')) : "")).ToArray();
        string[] Values(string name) => fields.Where(field => field.Key == name).Select(field => field.Value).ToArray();
        if (Values("error") is [var error, ..]) throw new InvalidOperationException($"Sign-in was refused: {error}");
        if (Values("state") is not [var state] || !CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(state), Encoding.UTF8.GetBytes(State)))
            throw new InvalidOperationException("The sign-in callback does not belong to this login");
        return Values("code") is [{ Length: > 0 } code] ? code : throw new InvalidOperationException("The sign-in callback carries no code");
    }

    private static string Random() => Base64Url(RandomNumberGenerator.GetBytes(32));
    private static string Base64Url(byte[] bytes) => Convert.ToBase64String(bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_');
}

/// <summary>Operator session file written by <c>operator-login --session-output</c> and read by Cloud Control.</summary>
internal sealed record OperatorSession(
    [property: JsonPropertyName("client_id")] string? ClientId,
    [property: JsonPropertyName("login_url")] string? LoginUrl,
    [property: JsonPropertyName("refresh_token")] string? RefreshToken);

/// <summary>Cognito <c>/oauth2/token</c> response.</summary>
internal sealed record CognitoTokens
{
    [JsonPropertyName("access_token")] public string? AccessToken { get; init; }
    [JsonPropertyName("refresh_token")] public string? RefreshToken { get; init; }
    [JsonPropertyName("expires_in")] public int ExpiresIn { get; init; }
}

internal sealed record OAuthError([property: JsonPropertyName("error")] string? Error);
