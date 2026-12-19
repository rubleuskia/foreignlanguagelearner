using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Release;

internal sealed class AwsCommand(string root, string profile, string region = AwsCommand.Region, bool fast = false)
{
    public const string Region = "eu-north-1";
    private readonly Dictionary<string, string?> environment = new()
    {
        ["AWS_ACCESS_KEY_ID"] = null, ["AWS_SECRET_ACCESS_KEY"] = null, ["AWS_SESSION_TOKEN"] = null,
        ["AWS_SECURITY_TOKEN"] = null, ["AWS_WEB_IDENTITY_TOKEN_FILE"] = null, ["AWS_ROLE_ARN"] = null,
        ["AWS_ROLE_SESSION_NAME"] = null, ["AWS_PROFILE"] = profile, ["AWS_REGION"] = region,
        ["AWS_DEFAULT_REGION"] = region, ["AWS_PAGER"] = "", ["AWS_MAX_ATTEMPTS"] = fast ? "1" : null,
    };

    /// <summary>Runs an AWS CLI command and deserializes its JSON output; commands that print nothing yield an empty response.</summary>
    public async Task<T> Json<T>(params string[] args)
    {
        var raw = await Run(args);
        return JsonSerializer.Deserialize<T>(string.IsNullOrWhiteSpace(raw) ? "{}" : raw)
            ?? throw new JsonException("AWS CLI returned null instead of a JSON object");
    }

    public Task<string> Run(params string[] args) => ExternalCommand.Run(root, "aws",
        ["--profile", profile, "--region", region, "--no-cli-pager", "--output", "json",
            .. fast ? new[] { "--cli-connect-timeout", "5", "--cli-read-timeout", "10" } : [], .. args], environment);

    public async Task Project(string expected)
    {
        var value = await Json<CallerIdentity>("sts", "get-caller-identity");
        if (value.Account != expected) throw new InvalidOperationException("Selected AWS project does not match");
    }

    private sealed record CallerIdentity([property: JsonPropertyName("Account")] string? Account);
}
