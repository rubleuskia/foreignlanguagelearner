using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using static ForeignLanguageLearner.Billing.DynamoBillingRepository;

namespace ForeignLanguageLearner.Billing;

internal sealed class BillingAllowance(IAmazonDynamoDB dynamo, string table, CloudPolicy policy)
{
    public async Task Augment(JsonObject view, BillingAccount account, IReadOnlyList<StoredSubscription> subscriptions,
        long now, CancellationToken cancellation)
    {
        var (period, reset) = CloudPolicy.Period(now);
        var allowances = new JsonObject();
        var available = subscriptions.Select(item => item.Value).Where(item => item.Status is "subscribed" or "grace_period" &&
            item.VerifiedAt > now - 3600 && item.AccessExpiresAt > now).ToArray();
        foreach (var feature in new[] { "translations", "alignments" })
        {
            var limit = available.Select(item => policy.Products.GetValueOrDefault(item.ProductId)?.For(feature) ?? 0).DefaultIfEmpty().Max();
            var response = await dynamo.GetItemAsync(new GetItemRequest
            {
                TableName = table, ConsistentRead = true, Key = Key("counter_id", $"quota:{account.UserId}:{feature}:{period}"),
            }, cancellation);
            var used = response.Item is { } row ? ReadLong(row, "value") : 0;
            allowances[feature] = new JsonObject
            {
                ["limit"] = limit, ["used"] = used, ["remaining"] = Math.Max(0, limit - used), ["reset_at"] = reset,
            };
        }
        view["policy_version"] = policy.Version;
        view["allowance"] = allowances;
        var translations = policy.Enabled && allowances["translations"]!["remaining"]!.GetValue<long>() > 0;
        view["features"] = new JsonObject
        {
            ["context_analysis"] = translations, ["word_explanation"] = translations,
            ["alignment"] = policy.AlignmentEnabled && allowances["alignments"]!["remaining"]!.GetValue<long>() > 0,
        };
    }
}
