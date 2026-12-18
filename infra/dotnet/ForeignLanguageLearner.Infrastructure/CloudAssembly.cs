using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using Amazon.CDK;
using Amazon.CDK.AWS.Lambda;

namespace ForeignLanguageLearner.Infrastructure;

internal static class CloudAssembly
{
    public static void Define(App app, StackProps props)
    {
        var stage = Required("stage");
        if (stage is not ("dev" or "prod")) throw new ArgumentException("stage must be dev or prod");
        var products = Required("appleProducts").Split(',').Select(product => product.Trim()).ToArray();
        var allowAlignment = Context("paidAlignment") == "true";
        var allowTranslation = Context("acceptTranslations") == "true";
        var billingOnly = Context("cloudComponents") == "billing";
        string? policy = null;
        if (Context("cloudPolicy") is { Length: > 0 } policyPath)
        {
            using var document = JsonDocument.Parse(File.ReadAllText(policyPath));
            policy = JsonSerializer.Serialize(document.RootElement, new JsonSerializerOptions { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping });
            if (Encoding.UTF8.GetByteCount(policy) > 1024) throw new ArgumentException("Cloud policy must fit within 1024 bytes");
            if (document.RootElement.TryGetProperty("products", out var allowed) &&
                allowed.EnumerateObject().Any(product => !products.Contains(product.Name, StringComparer.Ordinal)))
                throw new ArgumentException("Cloud policy contains an unapproved Apple product");
        }
        if (allowTranslation && policy is null) throw new ArgumentException("Enabling translations requires an explicit product policy file");
        if (allowAlignment && policy is null) throw new ArgumentException("Paid alignment requires an explicit product policy");
        if (billingOnly && allowTranslation) throw new ArgumentException("Billing-only assembly cannot enable translations");

        var configuration = new CloudConfiguration(stage, Required("appleClientId"), Required("appleTeamId"), Required("appleSignInKeyId"),
            SecretArn("appleSignInSecretArn"), Required("callbackUrl"), Required("loginDomainPrefix"), products, policy, allowTranslation, allowAlignment);
        var billingAsset = Zip("billingAsset");
        var foundation = new CloudFoundationStack(app, $"ForeignLanguageLearnerCloudFoundation-{stage}", props, billingAsset, configuration);
        new CloudBillingStack(app, $"ForeignLanguageLearnerCloudBilling-{stage}", props, foundation, Zip("billingAsset"),
            appleApiSecretArn: SecretArn("appleApiSecretArn"), products: products, appAppleId: Context("appAppleId"));
        if (!billingOnly)
            new CloudTranslationStack(app, $"ForeignLanguageLearnerCloudTranslation-{stage}", props, foundation, Zip("translationAsset"),
                SecretArn("openaiSecretArn"));
        if (allowAlignment)
            _ = new AlignmentStack(app, $"ForeignLanguageLearnerPaidAlignment-{stage}", props, Zip("alignmentAsset"), foundation);

        string? Context(string name) => app.Node.TryGetContext(name) as string;
        string Required(string name) => Context(name) is { } value && !string.IsNullOrWhiteSpace(value)
            ? value : throw new ArgumentException($"Supply CDK context {name}");
        string SecretArn(string name)
        {
            var value = Required(name);
            return value.StartsWith($"arn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:", StringComparison.Ordinal)
                ? value : throw new ArgumentException($"{name} must reference a Secrets Manager secret in {ExamWebStack.DeploymentRegion}");
        }

        Code Zip(string name)
        {
            var path = Path.GetFullPath(Required(name));
            if (!path.EndsWith(".zip", StringComparison.Ordinal) || !File.Exists(path))
                throw new ArgumentException($"Supply a packaged Lambda ZIP for {name}");
            return Code.FromAsset(path);
        }
    }
}
