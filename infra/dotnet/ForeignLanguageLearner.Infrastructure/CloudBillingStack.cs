using System.Text.RegularExpressions;
using Amazon.CDK;
using Amazon.CDK.AWS.Lambda;
using Constructs;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed record CloudBillingOptions
{
    public required string AppleApiSecretArn { get; init; }
    public required string[] Products { get; init; }
    public required string? AppAppleId { get; init; }
}

/// <summary>
/// App Store billing: the notification inbox and maintenance queue, purchase-sync, webhook, event-worker and reconciliation
/// Lambdas, their routes on the foundation API and the billing alarms. Each entity group is built in <c>CloudBillingStackParts.cs</c>.
/// </summary>
internal sealed class CloudBillingStack : Stack
{
    public CloudBillingStack(Construct scope, string id, StackProps props, CloudFoundationStack foundation, Code code,
        CloudBillingOptions options) : base(scope, id, props)
    {
        if (options.Products.Length == 0 || options.Products.Any(string.IsNullOrWhiteSpace))
            throw new ArgumentException("Explicit Apple product allowlist required");
        if (foundation.Common["APPLE_ENVIRONMENT"] == "Production" &&
            (options.AppAppleId is null || !Regex.IsMatch(options.AppAppleId, @"\A[1-9][0-9]*\z")))
            throw new ArgumentException("Production requires numeric appAppleId");
        var storage = new BillingStorage(this);
        var functions = new BillingFunctions(this, new BillingFunctionsProps
        {
            Code = code, Foundation = foundation, Storage = storage, Options = options,
        });
        BillingRoutes.Add(this, foundation, functions);
        BillingMonitoring.Add(this, foundation, storage, functions);
    }
}
