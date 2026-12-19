using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Release;

internal static class OperatorLogin
{
    public static async Task<int> Run(string[] arguments)
    {
        var options = ReleaseArguments.Parse(arguments);
        var client = options.Required("--client-id");
        var username = options.Optional("--username") ?? "operator";
        // --output keeps a 15-minute access token; --session-output keeps the refresh token so Cloud Control can mint access tokens
        // itself until the refresh token expires (OperatorStack RefreshTokenValidity).
        var access = options.Optional("--output");
        var session = options.Optional("--session-output");
        if ((access is null) == (session is null)) throw new ArgumentException("Supply exactly one of --output or --session-output");
        var output = Path.GetFullPath(access ?? session!);
        options.RequireComplete();
        if (File.Exists(output)) throw new IOException("Choose a new access-token file");
        if (Console.IsInputRedirected) throw new InvalidOperationException("Run the login in an interactive terminal");
        using var http = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(20) };
        var value = await Call(http, "InitiateAuth", new
        {
            ClientId = client, AuthFlow = "USER_PASSWORD_AUTH",
            AuthParameters = new { USERNAME = username, PASSWORD = Secret("Password") },
        });
        if (value.ChallengeName == "NEW_PASSWORD_REQUIRED")
        {
            var password = Secret("New permanent password");
            if (password != Secret("Repeat new password")) throw new InvalidOperationException("Passwords do not match");
            value = await Call(http, "RespondToAuthChallenge", new
            {
                ClientId = client, ChallengeName = "NEW_PASSWORD_REQUIRED", Session = value.Session,
                ChallengeResponses = new { USERNAME = username, NEW_PASSWORD = password },
            });
        }
        if (value.AuthenticationResult is not { } auth || auth.AccessToken is not { Length: > 0 } token)
            throw new InvalidOperationException("Complete the required Cognito challenge in the configured login client");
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
            await writer.WriteAsync(token);
            Console.WriteLine($"Access token saved to {output}");
            Console.WriteLine($"Expires in {auth.ExpiresIn ?? 900} seconds");
            return 0;
        }
        if (auth.RefreshToken is not { Length: > 0 } refresh) throw new InvalidOperationException("Cognito returned no refresh token");
        await writer.WriteAsync(Session(client, refresh));
        Console.WriteLine($"Operator session saved to {output}");
        Console.WriteLine("Cloud Control refreshes access tokens from it until the refresh token expires");
        return 0;
    }

    internal static string Session(string client, string refresh) =>
        JsonSerializer.Serialize(new OperatorSession(client, refresh));

    /// <summary>Exchanges a saved operator session for a fresh access token and its lifetime in seconds.</summary>
    internal static async Task<(string Token, int Seconds)> Refresh(string client, string refresh, CancellationToken cancellation = default)
    {
        using var http = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(20) };
        var value = await Call(http, "InitiateAuth", new { ClientId = client, AuthFlow = "REFRESH_TOKEN_AUTH", AuthParameters = new { REFRESH_TOKEN = refresh } });
        if (value.AuthenticationResult is not { } auth || auth.AccessToken is not { Length: > 0 } token)
            throw new InvalidOperationException("Cognito returned no access token for the saved session");
        return (token, auth.ExpiresIn ?? 900);
    }

    private static async Task<CognitoAuthResponse> Call(HttpClient http, string method, object request)
    {
        try
        {
            using var message = new HttpRequestMessage(HttpMethod.Post, "https://cognito-idp.eu-north-1.amazonaws.com")
            {
                Content = new StringContent(Body(request), System.Text.Encoding.UTF8, "application/x-amz-json-1.1"),
            };
            message.Headers.Add("X-Amz-Target", $"AWSCognitoIdentityProviderService.{method}");
            using var reply = await http.SendAsync(message);
            if (!reply.IsSuccessStatusCode)
            {
                // Cognito names the reason (NotAuthorizedException, PasswordResetRequiredException, ...); it never echoes the password.
                var error = await reply.Content.ReadFromJsonAsync<CognitoError>();
                var type = error?.Type?.Split('#').Last();
                throw new InvalidOperationException(
                    $"Cognito login failed with HTTP {(int)reply.StatusCode}: {type ?? "unknown error"} {error?.Message}".TrimEnd());
            }
            return (await reply.Content.ReadFromJsonAsync<CognitoAuthResponse>()) ?? throw new InvalidOperationException("Cognito returned an empty response");
        }
        catch (Exception error) when (error is JsonException or HttpRequestException or TaskCanceledException)
        {
            throw new InvalidOperationException("Could not complete the Cognito login request");
        }
    }

    // Cognito field names are PascalCase (ClientId, AuthFlow, AuthParameters.USERNAME); JsonContent's web defaults would camel-case them.
    internal static string Body(object request) => JsonSerializer.Serialize(request);

    private static string Secret(string label)
    {
        Console.Error.Write($"{label}: ");
        var characters = new List<char>();
        while (true)
        {
            var key = Console.ReadKey(intercept: true);
            if (key.Key == ConsoleKey.Enter) break;
            if (key.Key == ConsoleKey.Backspace && characters.Count > 0) characters.RemoveAt(characters.Count - 1);
            else if (!char.IsControl(key.KeyChar)) characters.Add(key.KeyChar);
        }
        Console.Error.WriteLine();
        return new string(characters.ToArray());
    }
}

/// <summary>Operator session file written by <c>operator-login --session-output</c> and read by Cloud Control.</summary>
internal sealed record OperatorSession(
    [property: JsonPropertyName("client_id")] string? ClientId,
    [property: JsonPropertyName("refresh_token")] string? RefreshToken);

/// <summary>Cognito <c>InitiateAuth</c> / <c>RespondToAuthChallenge</c> response.</summary>
internal sealed record CognitoAuthResponse
{
    [JsonPropertyName("ChallengeName")] public string? ChallengeName { get; init; }
    [JsonPropertyName("Session")] public string? Session { get; init; }
    [JsonPropertyName("AuthenticationResult")] public CognitoTokens? AuthenticationResult { get; init; }
}

internal sealed record CognitoTokens
{
    [JsonPropertyName("AccessToken")] public string? AccessToken { get; init; }
    [JsonPropertyName("RefreshToken")] public string? RefreshToken { get; init; }
    [JsonPropertyName("ExpiresIn")] public int? ExpiresIn { get; init; }
}

internal sealed record CognitoError(
    [property: JsonPropertyName("__type")] string? Type,
    [property: JsonPropertyName("message")] string? Message);
