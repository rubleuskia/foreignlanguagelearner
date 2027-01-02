using System.Globalization;
using System.Text.RegularExpressions;
using Amazon.CDK;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>Operator assembly: the operator stack and, unless disabled, its alignment stack with the book worker.</summary>
internal static class OperatorAssembly
{
    public static void Define(App app, Amazon.CDK.Environment environment)
    {
        var context = new CdkContext(app);
        var options = OperatorAssemblyOptions.FromContext(context, environment.Account ?? throw new ArgumentException("Operator requires an explicit account"));
        // Alignment preparation must not look up availability zones, so the two verified zones are pinned in the context first.
        if (options.Operator.AlignmentEnabled)
            app.Node.SetContext($"availability-zones:account={environment.Account}:region={environment.Region}", options.Zones);
        var props = new StackProps { Env = environment };
        var foundation = new OperatorStack(app, "ForeignLanguageLearnerOperator-prod", props, context.Zip("operatorAsset"), options.Operator);
        if (options.Operator.AlignmentEnabled)
        {
            _ = new AlignmentStack(app, "ForeignLanguageLearnerOperatorAlignment-prod", props, context.Zip("alignmentAsset"),
                operatorStack: foundation, availabilityZones: options.Zones, bookCode: context.Zip("operatorAsset"));
        }
    }
}

/// <summary>Validated operator deployment options read from the CDK context.</summary>
internal sealed record OperatorAssemblyOptions(OperatorOptions Operator, string[] Zones)
{
    public static OperatorAssemblyOptions FromContext(CdkContext context, string account)
    {
        var alignmentEnabled = context.Optional("operatorAlignment") != "false";
        var zones = context.Optional("workerAvailabilityZones")?.Split(',') ?? [];
        if (alignmentEnabled && (zones.Length != 2 || zones.Distinct(StringComparer.Ordinal).Count() != 2 ||
            zones.Any(zone => !Regex.IsMatch(zone, @"\Aeu-north-1[a-z]\z"))))
            throw new ArgumentException("Supply two verified Stockholm workerAvailabilityZones for lookup-free preparation");
        if (!int.TryParse(context.Optional("dailyModelLimit") ?? "50", NumberStyles.None, CultureInfo.InvariantCulture, out var dailyLimit))
            throw new ArgumentException("dailyModelLimit must be an integer");
        static int Number(CdkContext context, string name, int fallback) =>
            int.TryParse(context.Optional(name) ?? fallback.ToString(CultureInfo.InvariantCulture), NumberStyles.None, CultureInfo.InvariantCulture, out var value)
                ? value : throw new ArgumentException($"{name} must be an integer");
        return new OperatorAssemblyOptions(new OperatorOptions
        {
            TrialRequests = Number(context, "trialRequests", 100), TrialDailyLimit = Number(context, "trialDailyLimit", 3000),
            PremiumRequests = Number(context, "premiumRequests", 5000), PremiumDailyLimit = Number(context, "premiumDailyLimit", 25000),
            TrialModel = context.Optional("trialModel") ?? "gpt-6-luna", QuestionDailyLimit = Number(context, "questionDailyLimit", 30),
            TrialDailyAttempts = Number(context, "trialDailyAttempts", 150), PremiumDailyAttempts = Number(context, "premiumDailyAttempts", 600),
            PremiumStorageGigabytes = Number(context, "premiumStorageGigabytes", 10),
            PremiumAlignmentHours = Number(context, "premiumAlignmentHours", 20), AlignmentDailyLimit = Number(context, "alignmentDailyLimit", 10),
            DownloadDailyGigabytes = Number(context, "downloadDailyGigabytes", 5), BookWorkerLimit = Number(context, "bookWorkerLimit", 1),
            MinimumIosVersion = context.Optional("minimumIosVersion"), MinimumAndroidVersion = context.Optional("minimumAndroidVersion"),
            GoogleClientId = context.Required("googleClientId"), GoogleClientSecretArn = context.Required("googleClientSecretArn"),
            LoginDomainPrefix = context.Optional("operatorLoginDomainPrefix") ?? $"fll-operator-{account}", DailyModelLimit = dailyLimit,
            OpenAiSecretArn = context.Required("openaiSecretArn"), AlignmentEnabled = alignmentEnabled,
            FreeLibraryBooks = context.Optional("freeLibraryBooks") is { } free
                ? free.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
                : OperatorOptions.DefaultFreeLibraryBooks,
            AppleSignIn = AppleSignIn(context), Apple = ApplePurchases(context), GooglePlay = GooglePlayPurchases(context),
        }, zones);
    }

    /// <summary><c>appleSignInSecretArn</c> adds Sign in with Apple and then requires the other three settings.</summary>
    private static AppleSignInOptions? AppleSignIn(CdkContext context) => context.Optional("appleSignInSecretArn") is not { } secret ? null
        : new AppleSignInOptions
        {
            SecretArn = secret, ServicesId = context.Required("appleSignInServicesId"),
            TeamId = context.Required("appleSignInTeamId"), KeyId = context.Required("appleSignInKeyId"),
        };

    /// <summary><c>appleApiSecretArn</c> puts Premium on sale; without it the other Apple settings are ignored.</summary>
    private static AppleOptions? ApplePurchases(CdkContext context)
    {
        if (context.Optional("appleApiSecretArn") is not { } secret) return null;
        return new AppleOptions
        {
            ApiSecretArn = secret, Environments = (context.Optional("appleEnvironments") ?? "Sandbox").Split(','),
            AppId = context.Optional("appleAppId") is not { } id ? null
                : long.TryParse(id, NumberStyles.None, CultureInfo.InvariantCulture, out var value) ? value
                : throw new ArgumentException("appleAppId must be an integer"),
        };
    }

    /// <summary><c>googlePlaySecretArn</c> puts Premium on sale in Google Play; without it the other Google Play setting is ignored.</summary>
    private static GooglePlayOptions? GooglePlayPurchases(CdkContext context) => context.Optional("googlePlaySecretArn") is not { } secret ? null
        : new GooglePlayOptions { ServiceAccountSecretArn = secret, PushServiceAccount = context.Required("googlePlayPushAccount") };
}
