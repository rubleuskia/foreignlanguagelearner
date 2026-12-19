using System.Text.Json;
using Xunit;

namespace ForeignLanguageLearner.Billing.Tests;

/// <summary>Wire formats that the app and the maintenance queue depend on.</summary>
public sealed class BillingContractTests
{
    [Fact]
    public void EntitlementsWriteNullsAndStatusNames()
    {
        var view = BillingService.Entitlement(
            [new StoredSubscription(new Subscription("c", "t", "monthly", "k", SubscriptionStatus.GracePeriod, 5000, 100), "u", 1)], 4000);
        Assert.Equal("""{"schema_version":1,"subscription_access":"reconciliation_required","access_expires_at":null,"subscriptions":[{"product_id":"monthly","status":"grace_period","access_expires_at":5000,"verified_at":100}],"features":{"context_analysis":false,"word_explanation":false,"alignment":false},"allowance":null,"policy_version":"billing-foundation-v1"}""",
            JsonSerializer.Serialize(view, CloudJsonOptions.Wire));
        Assert.Equal("""{"schema_version":1,"user_id":"u","app_account_token":null,"apple_subject":null}""",
            JsonSerializer.Serialize(new AccountResponse { UserId = "u", AppAccountToken = null, AppleSubject = null }, CloudJsonOptions.Wire));
    }

    [Fact]
    public void MaintenanceTasksKeepTheirShape()
    {
        Assert.Equal("""{"kind":"event","id":"e"}""", JsonSerializer.Serialize(new BillingMaintenanceTask { Kind = "event", Id = "e" }, CloudJsonOptions.Wire));
        Assert.Equal("""{"kind":"subscriptions","cursor":{"chain_key":{"S":"Sandbox#c"}}}""", JsonSerializer.Serialize(new BillingMaintenanceTask
        {
            Kind = "subscriptions", Cursor = new BillingSweepCursor { ChainKey = new DynamoStreamValue { S = "Sandbox#c" } },
        }, CloudJsonOptions.Wire));
    }
}
