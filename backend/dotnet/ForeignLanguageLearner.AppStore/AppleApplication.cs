namespace ForeignLanguageLearner.AppStore;

/// <summary>
/// The app whose purchases are accepted, and from which App Store environments. A released app needs both: App Review and TestFlight
/// buy in Sandbox with the production build. Any other environment, such as Xcode's local StoreKit testing, is refused.
/// </summary>
public sealed class AppleApplication
{
    public const string Production = "Production";
    public const string Sandbox = "Sandbox";

    public AppleApplication(IReadOnlyCollection<string> environments, string bundleId, long? appAppleId = null)
    {
        if (environments.Count == 0 || environments.Any(item => item is not (Production or Sandbox)))
            throw new ArgumentException("App Store purchases require Sandbox or Production");
        ArgumentException.ThrowIfNullOrWhiteSpace(bundleId);
        if (environments.Contains(Production) && appAppleId is not > 0)
            throw new ArgumentException("Production App Store verification requires a positive Apple app ID");
        Environments = environments.ToHashSet(StringComparer.Ordinal);
        BundleId = bundleId;
        AppAppleId = appAppleId;
    }

    public IReadOnlySet<string> Environments { get; }
    public string BundleId { get; }
    public long? AppAppleId { get; }

    internal bool Accepts(string? environment) => environment is not null && Environments.Contains(environment);

    internal void ValidateTransaction(AppleTransaction payload)
    {
        if (!Accepts(payload.Environment) || payload.BundleId != BundleId) throw AppStoreException.InvalidSignature();
    }

    internal void ValidateNotification(AppleNotification payload)
    {
        var identity = payload.Data ?? payload.Summary;
        var environment = identity?.Environment;
        if (identity is null)
        {
            identity = payload.ExternalPurchaseToken;
            if (identity is not null)
                environment = identity.ExternalPurchaseId?.StartsWith("SANDBOX", StringComparison.Ordinal) == true ? Sandbox : Production;
            else
            {
                identity = payload.AppData;
                environment = identity?.Environment;
            }
        }
        if (identity?.BundleId != BundleId || !Accepts(environment) || (environment == Production && identity?.AppAppleId != AppAppleId))
            throw AppStoreException.InvalidSignature();
    }
}
