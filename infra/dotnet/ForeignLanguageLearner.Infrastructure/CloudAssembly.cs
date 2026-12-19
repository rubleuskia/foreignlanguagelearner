using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon.CDK;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>Paid cloud assembly: foundation and billing always, translations unless billing-only, paid alignment when enabled.</summary>
internal static class CloudAssembly
{
    public static void Define(App app, StackProps props)
    {
        var context = new CdkContext(app);
        var options = CloudAssemblyOptions.FromContext(context);
        var stage = options.Configuration.Stage;
        var foundation = new CloudFoundationStack(app, $"ForeignLanguageLearnerCloudFoundation-{stage}", props, context.Zip("billingAsset"),
            options.Configuration);
        new CloudBillingStack(app, $"ForeignLanguageLearnerCloudBilling-{stage}", props, foundation, context.Zip("billingAsset"), options.Billing);
        if (!options.BillingOnly)
            new CloudTranslationStack(app, $"ForeignLanguageLearnerCloudTranslation-{stage}", props, foundation, context.Zip("translationAsset"),
                context.SecretArn("openaiSecretArn"));
        if (options.Configuration.AcceptAlignments)
            _ = new AlignmentStack(app, $"ForeignLanguageLearnerPaidAlignment-{stage}", props, context.Zip("alignmentAsset"), foundation);
    }
}

/// <summary>Validated cloud deployment options read from the CDK context.</summary>
internal sealed record CloudAssemblyOptions(CloudConfiguration Configuration, CloudBillingOptions Billing, bool BillingOnly)
{
    private static readonly JsonSerializerOptions PolicyFormat = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    public static CloudAssemblyOptions FromContext(CdkContext context)
    {
        var stage = context.Required("stage");
        if (stage is not ("dev" or "prod")) throw new ArgumentException("stage must be dev or prod");
        var products = context.Required("appleProducts").Split(',').Select(product => product.Trim()).ToArray();
        var allowAlignment = context.Optional("paidAlignment") == "true";
        var allowTranslation = context.Optional("acceptTranslations") == "true";
        var billingOnly = context.Optional("cloudComponents") == "billing";
        var policy = context.Optional("cloudPolicy") is { Length: > 0 } policyPath ? Policy(policyPath, products) : null;
        if (allowTranslation && policy is null) throw new ArgumentException("Enabling translations requires an explicit product policy file");
        if (allowAlignment && policy is null) throw new ArgumentException("Paid alignment requires an explicit product policy");
        if (billingOnly && allowTranslation) throw new ArgumentException("Billing-only assembly cannot enable translations");

        var configuration = new CloudConfiguration(stage, context.Required("appleClientId"), context.Required("appleTeamId"),
            context.Required("appleSignInKeyId"), context.SecretArn("appleSignInSecretArn"), context.Required("callbackUrl"),
            context.Required("loginDomainPrefix"), products, policy, allowTranslation, allowAlignment);
        var billing = new CloudBillingOptions
        {
            AppleApiSecretArn = context.SecretArn("appleApiSecretArn"), Products = products, AppAppleId = context.Optional("appAppleId"),
        };
        return new CloudAssemblyOptions(configuration, billing, billingOnly);
    }

    /// <summary>Reads the product policy file, checks its products against the approved list and returns it compacted for the
    /// <c>CLOUD_POLICY</c> variable.</summary>
    private static string Policy(string path, string[] products)
    {
        // The policy document belongs to the backend, which validates it; infrastructure passes it through unchanged apart from
        // whitespace, so it is kept as an open JSON element instead of a model of the backend's schema.
        using var document = JsonDocument.Parse(File.ReadAllText(path));
        var policy = JsonSerializer.Serialize(document.RootElement, PolicyFormat);
        if (Encoding.UTF8.GetByteCount(policy) > 1024) throw new ArgumentException("Cloud policy must fit within 1024 bytes");
        var listed = document.RootElement.Deserialize<CloudPolicyProducts>()?.Products?.Keys.ToArray() ?? [];
        if (listed.Any(product => !products.Contains(product, StringComparer.Ordinal)))
            throw new ArgumentException("Cloud policy contains an unapproved Apple product");
        return policy;
    }
}

/// <summary>The product section of a cloud policy file. Each product's settings are the backend's concern (kept open here); the
/// infrastructure only checks that every listed product is approved.</summary>
internal sealed record CloudPolicyProducts
{
    [JsonPropertyName("products")] public Dictionary<string, JsonElement>? Products { get; init; }
}
