using System.Text.Json.Nodes;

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

    public async Task<JsonObject> Json(params string[] args)
    {
        var raw = await Run(args);
        return string.IsNullOrWhiteSpace(raw) ? new JsonObject() : JsonNode.Parse(raw)!.AsObject();
    }

    public Task<string> Run(params string[] args) => ExternalCommand.Run(root, "aws",
        ["--profile", profile, "--region", region, "--no-cli-pager", "--output", "json",
            .. fast ? new[] { "--cli-connect-timeout", "5", "--cli-read-timeout", "10" } : [], .. args], environment);

    public async Task Project(string expected)
    {
        var value = await Json("sts", "get-caller-identity");
        if (value["Account"]?.ToString() != expected) throw new InvalidOperationException("Selected AWS project does not match");
    }
}
