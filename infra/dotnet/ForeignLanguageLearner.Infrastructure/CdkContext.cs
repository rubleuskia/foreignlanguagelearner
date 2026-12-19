using Amazon.CDK;
using Amazon.CDK.AWS.Lambda;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>Typed access to the CDK context values the assemblies are configured with.</summary>
internal sealed class CdkContext(App app)
{
    public string? Optional(string name) => app.Node.TryGetContext(name) as string;

    public string Required(string name) => Optional(name) is { } value && !string.IsNullOrWhiteSpace(value)
        ? value : throw new ArgumentException($"Supply CDK context {name}");

    /// <summary>A packaged Lambda ZIP named by the context value.</summary>
    public Code Zip(string name)
    {
        var path = Path.GetFullPath(Required(name));
        if (!path.EndsWith(".zip", StringComparison.Ordinal) || !File.Exists(path))
            throw new ArgumentException($"Supply a packaged Lambda ZIP for {name}");
        return Code.FromAsset(path);
    }

    /// <summary>A Secrets Manager secret ARN in the deployment Region.</summary>
    public string SecretArn(string name)
    {
        var value = Required(name);
        return value.StartsWith($"arn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:", StringComparison.Ordinal)
            ? value : throw new ArgumentException($"{name} must reference a Secrets Manager secret in {ExamWebStack.DeploymentRegion}");
    }
}
