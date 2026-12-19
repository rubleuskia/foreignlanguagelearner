using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.Billing.Tests;

public sealed class DynamoBillingTests
{
    [LocalDynamoFact]
    public async Task SubscriptionRevisionAndAccountOwnershipAreTransactional()
    {
        await using var local = new LocalDynamo();
        var repository = new DynamoBillingRepository(local.Client, await local.Create("accounts", "user_id"),
            await local.Create("subscriptions", "chain_key"), await local.Create("events", "event_id"), "Sandbox", TimeProvider.System);
        var alice = await repository.Account("alice", default);
        var bob = await repository.Account("bob", default);
        var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        var original = new Subscription("chain", "transaction-1", "monthly", alice.AppAccountToken!, SubscriptionStatus.Subscribed, now + 3600, now);
        await repository.SaveSubscription(alice, original, null, default);
        var first = Assert.IsType<StoredSubscription>(await repository.Subscription("chain", default));
        Assert.Equal(1, first.Revision);
        Assert.Equal("alice", first.UserId);
        Assert.Equal("chain", Assert.Single((await repository.Account("alice", default)).ChainIds));
        var competing = original with { AppAccountToken = bob.AppAccountToken!, TransactionId = "unrelated" };
        var conflict = await Assert.ThrowsAsync<BillingException>(() => repository.SaveSubscription(bob, competing, first, default));
        Assert.Equal("RECONCILIATION_CONFLICT", conflict.Code);
        Assert.Empty((await repository.Account("bob", default)).ChainIds);
        var updated = original with { TransactionId = "transaction-2" };
        await repository.SaveSubscription(alice, updated, first, default);
        await Assert.ThrowsAsync<BillingException>(() => repository.SaveSubscription(alice, original, first, default));
        var stored = Assert.IsType<StoredSubscription>(await repository.Subscription("chain", default));
        Assert.Equal(2, stored.Revision);
        Assert.Equal(updated, stored.Value);
    }
}
