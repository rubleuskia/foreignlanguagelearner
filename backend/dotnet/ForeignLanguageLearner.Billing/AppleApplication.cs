using System.Text.Json;

namespace ForeignLanguageLearner.Billing;

public sealed class AppleApplication
{
    public AppleApplication(string environment, string bundleId, long? appAppleId = null)
    {
        if (environment is not ("Sandbox" or "Production"))
            throw new ArgumentException("App Store billing requires Sandbox or Production");
        ArgumentException.ThrowIfNullOrWhiteSpace(bundleId);
        if (environment == "Production" && appAppleId is not > 0)
            throw new ArgumentException("Production App Store verification requires a positive Apple app ID");
        Environment = environment;
        BundleId = bundleId;
        AppAppleId = appAppleId;
    }

    public string Environment { get; }
    public string BundleId { get; }
    public long? AppAppleId { get; }

    internal void ValidateTransaction(JsonElement payload)
    {
        if (payload.Text("environment") != Environment || payload.Text("bundleId") != BundleId)
            throw BillingException.InvalidSignature();
    }

    internal void ValidateNotification(JsonElement payload)
    {
        var identity = payload.Child("data");
        if (identity.ValueKind != JsonValueKind.Object) identity = payload.Child("summary");
        var environment = identity.Text("environment");
        if (identity.ValueKind != JsonValueKind.Object)
        {
            identity = payload.Child("externalPurchaseToken");
            if (identity.ValueKind == JsonValueKind.Object)
                environment = identity.Text("externalPurchaseId")?.StartsWith("SANDBOX", StringComparison.Ordinal) == true
                    ? "Sandbox" : "Production";
            else
            {
                identity = payload.Child("appData");
                environment = identity.Text("environment");
            }
        }
        if (identity.Text("bundleId") != BundleId || environment != Environment ||
            (Environment == "Production" && identity.Integer("appAppleId") != AppAppleId))
            throw BillingException.InvalidSignature();
    }
}
