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

    internal void ValidateTransaction(AppleTransaction payload)
    {
        if (payload.Environment != Environment || payload.BundleId != BundleId)
            throw BillingException.InvalidSignature();
    }

    internal void ValidateNotification(AppleNotification payload)
    {
        var identity = payload.Data ?? payload.Summary;
        var environment = identity?.Environment;
        if (identity is null)
        {
            identity = payload.ExternalPurchaseToken;
            if (identity is not null)
                environment = identity.ExternalPurchaseId?.StartsWith("SANDBOX", StringComparison.Ordinal) == true ? "Sandbox" : "Production";
            else
            {
                identity = payload.AppData;
                environment = identity?.Environment;
            }
        }
        if (identity?.BundleId != BundleId || environment != Environment ||
            (Environment == "Production" && identity?.AppAppleId != AppAppleId))
            throw BillingException.InvalidSignature();
    }
}
