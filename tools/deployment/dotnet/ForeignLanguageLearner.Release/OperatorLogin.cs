using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Release;

internal static class OperatorLogin
{
    public static async Task<int> Run(string[] arguments)
    {
        var options = ReleaseArguments.Parse(arguments);
        var client = options.Required("--client-id");
        var username = options.Optional("--username") ?? "operator";
        var output = Path.GetFullPath(options.Required("--output"));
        options.RequireComplete();
        if (File.Exists(output)) throw new IOException("Choose a new access-token file");
        if (Console.IsInputRedirected) throw new InvalidOperationException("Run the login in an interactive terminal");
        using var http = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(20) };
        var value = await Call(http, "InitiateAuth", new
        {
            ClientId = client, AuthFlow = "USER_PASSWORD_AUTH",
            AuthParameters = new { USERNAME = username, PASSWORD = Secret("Password") },
        });
        if (value["ChallengeName"]?.ToString() == "NEW_PASSWORD_REQUIRED")
        {
            var password = Secret("New permanent password");
            if (password != Secret("Repeat new password")) throw new InvalidOperationException("Passwords do not match");
            value = await Call(http, "RespondToAuthChallenge", new
            {
                ClientId = client, ChallengeName = "NEW_PASSWORD_REQUIRED", Session = value["Session"]?.ToString(),
                ChallengeResponses = new { USERNAME = username, NEW_PASSWORD = password },
            });
        }
        if (value["AuthenticationResult"] is not JsonObject auth || auth["AccessToken"]?.GetValue<string>() is not { Length: > 0 } token)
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
        await writer.WriteAsync(token);
        Console.WriteLine($"Access token saved to {output}");
        Console.WriteLine($"Expires in {auth["ExpiresIn"]?.GetValue<int>() ?? 900} seconds");
        return 0;
    }

    private static async Task<JsonObject> Call(HttpClient http, string method, object request)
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
                var error = await reply.Content.ReadFromJsonAsync<JsonObject>();
                var type = error?["__type"]?.ToString().Split('#').Last();
                throw new InvalidOperationException(
                    $"Cognito login failed with HTTP {(int)reply.StatusCode}: {type ?? "unknown error"} {error?["message"]}".TrimEnd());
            }
            return (await reply.Content.ReadFromJsonAsync<JsonObject>()) ?? throw new InvalidOperationException("Cognito returned an empty response");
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
