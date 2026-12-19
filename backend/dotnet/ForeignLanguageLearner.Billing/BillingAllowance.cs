using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using static ForeignLanguageLearner.Billing.DynamoBillingRepository;

namespace ForeignLanguageLearner.Billing;

/// <summary>Adds the monthly allowances of the cloud policy and the features they enable to the entitlements.</summary>
internal sealed class BillingAllowance(IAmazonDynamoDB dynamo, string table, CloudPolicy policy)
{
    public async Task<EntitlementView> Augment(EntitlementView view, BillingAccount account, IReadOnlyList<StoredSubscription> subscriptions,
        long now, CancellationToken cancellation)
    {
        var (period, reset) = CloudPolicy.Period(now);
        var available = subscriptions.Select(item => item.Value).Where(item => item.Status.GrantsAccess() &&
            item.VerifiedAt > now - 3600 && item.AccessExpiresAt > now).ToArray();
        async Task<EntitlementAllowance> Allowance(string feature)
        {
            var limit = available.Select(item => policy.Products.GetValueOrDefault(item.ProductId)?.For(feature) ?? 0).DefaultIfEmpty().Max();
            var response = await dynamo.GetItemAsync(new GetItemRequest
            {
                TableName = table, ConsistentRead = true, Key = Key("counter_id", $"quota:{account.UserId}:{feature}:{period}"),
            }, cancellation);
            var used = response.Item is { Count: > 0 } row ? Entity<UsageCounter>(row).Value : 0;
            return new EntitlementAllowance { Limit = limit, Used = used, Remaining = Math.Max(0, limit - used), ResetAt = reset };
        }
        var allowances = new EntitlementAllowances { Translations = await Allowance("translations"), Alignments = await Allowance("alignments") };
        var translations = policy.Enabled && allowances.Translations.Remaining > 0;
        return view with
        {
            PolicyVersion = policy.Version, Allowance = allowances,
            Features = new EntitlementFeatures
            {
                ContextAnalysis = translations, WordExplanation = translations,
                Alignment = policy.AlignmentEnabled && allowances.Alignments.Remaining > 0,
            },
        };
    }
}
