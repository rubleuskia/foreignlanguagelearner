using System.Collections.Concurrent;
using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Release;

/// <summary>Runs the AWS CLI for one profile. The profile's credentials are resolved once per process with
/// <c>aws configure export-credentials</c>, one resolution at a time, and handed to every command as environment variables. Profiles
/// signed in with <c>aws login</c> get 15-minute credentials: if each of many parallel commands refreshed them on its own, the sign-in
/// service would answer the burst with 429.</summary>
internal sealed class AwsCommand(string root, string profile, string region = AwsCommand.Region, bool fast = false, string executable = "aws")
{
    public const string Region = "eu-north-1";
    /// <summary>Credentials closer than this to expiry are resolved again, so no command starts with a key about to lapse.</summary>
    private static readonly TimeSpan Margin = TimeSpan.FromMinutes(3);
    /// <summary>How long credentials without an expiry (long-term access keys) are reused before the profile is read again.</summary>
    private static readonly TimeSpan Unbounded = TimeSpan.FromMinutes(10);
    private static readonly ConcurrentDictionary<string, SemaphoreSlim> Gates = new(StringComparer.Ordinal);
    private static readonly ConcurrentDictionary<string, ProfileCredentials> Resolved = new(StringComparer.Ordinal);
    /// <summary>Errors after which the reused credentials are dropped: the next command resolves the profile again.</summary>
    private static readonly string[] Rejections = ["ExpiredToken", "InvalidClientTokenId", "UnrecognizedClientException", "InvalidAccessKeyId"];
    private static readonly string[] Throttles = ["(429)", "TooManyRequests", "Throttl"];

    /// <summary>Drops the credentials resolved for a profile, after it signed in again.</summary>
    public static void Forget(string profile) => Resolved.TryRemove(profile, out _);

    /// <summary>Runs an AWS CLI command and deserializes its JSON output; commands that print nothing yield an empty response.</summary>
    public async Task<T> Json<T>(params string[] args)
    {
        var raw = await Run(args);
        return JsonSerializer.Deserialize<T>(string.IsNullOrWhiteSpace(raw) ? "{}" : raw)
            ?? throw new JsonException("AWS CLI returned null instead of a JSON object");
    }

    public async Task<string> Run(params string[] args)
    {
        var credentials = await Credentials();
        try
        {
            return await ExternalCommand.Run(root, executable,
                ["--region", region, "--no-cli-pager", "--output", "json",
                    .. fast ? new[] { "--cli-connect-timeout", "5", "--cli-read-timeout", "10" } : [], .. args], Environment(credentials));
        }
        catch (ExternalCommandException error) when (Rejections.Any(code => error.Diagnostic.Contains(code, StringComparison.Ordinal)))
        {
            Resolved.TryRemove(new KeyValuePair<string, ProfileCredentials>(profile, credentials));
            throw;
        }
    }

    public async Task Project(string expected)
    {
        var value = await Json<CallerIdentity>("sts", "get-caller-identity");
        if (value.Account != expected) throw new InvalidOperationException("Selected AWS project does not match");
    }

    /// <summary>Reads exported credentials: <c>Expiration</c> is absent for long-term keys, which are then reused for a fixed time.</summary>
    internal static ProfileCredentials Parse(string json, DateTimeOffset now)
    {
        var value = JsonSerializer.Deserialize<ExportedCredentials>(json) ?? throw new JsonException("AWS CLI exported no credentials");
        if (string.IsNullOrEmpty(value.AccessKeyId) || string.IsNullOrEmpty(value.SecretAccessKey))
            throw new JsonException("AWS CLI exported credentials without an access key");
        var expires = value.Expiration is { } text && DateTimeOffset.TryParse(text, CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out var parsed)
            ? parsed : now + Unbounded;
        return new ProfileCredentials(value.AccessKeyId, value.SecretAccessKey, value.SessionToken, expires);
    }

    private async Task<ProfileCredentials> Credentials()
    {
        if (Fresh() is { } cached) return cached;
        var gate = Gates.GetOrAdd(profile, _ => new SemaphoreSlim(1, 1));
        await gate.WaitAsync();
        try
        {
            if (Fresh() is { } again) return again;
            for (var attempt = 1; ; attempt++)
            {
                try
                {
                    var raw = await ExternalCommand.Run(root, executable,
                        ["configure", "export-credentials", "--profile", profile, "--format", "process"], ProfileEnvironment(),
                        TimeSpan.FromSeconds(30));
                    return Resolved[profile] = Parse(raw, DateTimeOffset.UtcNow);
                }
                catch (ExternalCommandException error) when (attempt < 3 && Throttles.Any(code => error.Diagnostic.Contains(code, StringComparison.Ordinal)))
                {
                    await Task.Delay(TimeSpan.FromSeconds(2 * attempt));
                }
            }
        }
        finally { gate.Release(); }
    }

    private ProfileCredentials? Fresh() =>
        Resolved.TryGetValue(profile, out var value) && value.Expires - DateTimeOffset.UtcNow > Margin ? value : null;

    /// <summary>The environment for resolving the profile: ambient credentials removed so the profile itself is read.</summary>
    private Dictionary<string, string?> ProfileEnvironment() => new()
    {
        ["AWS_ACCESS_KEY_ID"] = null, ["AWS_SECRET_ACCESS_KEY"] = null, ["AWS_SESSION_TOKEN"] = null,
        ["AWS_SECURITY_TOKEN"] = null, ["AWS_WEB_IDENTITY_TOKEN_FILE"] = null, ["AWS_ROLE_ARN"] = null,
        ["AWS_ROLE_SESSION_NAME"] = null, ["AWS_PROFILE"] = profile, ["AWS_REGION"] = region,
        ["AWS_DEFAULT_REGION"] = region, ["AWS_PAGER"] = "",
    };

    /// <summary>The environment for a command: the resolved credentials and no profile, so the CLI does not resolve it again.</summary>
    private Dictionary<string, string?> Environment(ProfileCredentials credentials) => new()
    {
        ["AWS_ACCESS_KEY_ID"] = credentials.AccessKeyId, ["AWS_SECRET_ACCESS_KEY"] = credentials.SecretAccessKey,
        ["AWS_SESSION_TOKEN"] = credentials.SessionToken, ["AWS_SECURITY_TOKEN"] = null, ["AWS_WEB_IDENTITY_TOKEN_FILE"] = null,
        ["AWS_ROLE_ARN"] = null, ["AWS_ROLE_SESSION_NAME"] = null, ["AWS_PROFILE"] = null, ["AWS_DEFAULT_PROFILE"] = null,
        ["AWS_REGION"] = region, ["AWS_DEFAULT_REGION"] = region, ["AWS_PAGER"] = "", ["AWS_MAX_ATTEMPTS"] = fast ? "1" : null,
    };

    private sealed record CallerIdentity([property: JsonPropertyName("Account")] string? Account);

    private sealed record ExportedCredentials(
        [property: JsonPropertyName("AccessKeyId")] string? AccessKeyId,
        [property: JsonPropertyName("SecretAccessKey")] string? SecretAccessKey,
        [property: JsonPropertyName("SessionToken")] string? SessionToken,
        [property: JsonPropertyName("Expiration")] string? Expiration);
}

/// <summary>Credentials resolved for a profile, kept in memory only.</summary>
internal sealed record ProfileCredentials(string AccessKeyId, string SecretAccessKey, string? SessionToken, DateTimeOffset Expires);
