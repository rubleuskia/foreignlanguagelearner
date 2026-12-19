using Xunit;

namespace ForeignLanguageLearner.Billing.Tests;

public sealed class BillingServiceTests
{
    private const string Token = "1790f1b1-eef0-47ac-99b7-b31aadd6a8c9";
    private readonly MutableClock clock = new(DateTimeOffset.FromUnixTimeSeconds(10_000));

    [Fact]
    public async Task InitialSyncChecksBothSignedBindingAndLiveAppleState()
    {
        var repo = new RepositoryFixture();
        var apple = new AppleFixture();
        var service = new BillingService(repo, apple, clock);
        var response = await service.Sync("alice", "signed", default);
        Assert.Equal("active", response.SubscriptionAccess);
        Assert.Equal(30_000L, response.AccessExpiresAt);
        Assert.Equal("alice", repo.Saved!.UserId);
        Assert.Equal(1, apple.Reconciliations);

        apple.LiveToken = Guid.NewGuid().ToString();
        var error = await Assert.ThrowsAsync<BillingException>(() => service.Sync("alice", "signed", default));
        Assert.Equal("PURCHASE_ACCOUNT_CONFLICT", error.Code);
        Assert.Equal(1, repo.Saved.Revision);
    }

    [Fact]
    public async Task WebhookDoesNotAdoptAnUnboundPurchaseAndProcessesDuplicateOnlyOnce()
    {
        var repo = new RepositoryFixture();
        var apple = new AppleFixture();
        var service = new BillingService(repo, apple, clock);
        await service.Webhook("notification", default);
        await service.ProcessEvent("event", default);
        await service.ProcessEvent("event", default);
        Assert.Equal(BillingEventState.Processed, repo.Item!.State);
        Assert.Equal(1, repo.Acknowledged);
        Assert.Equal(0, apple.Reconciliations);
        Assert.Null(repo.Saved);
    }

    [Fact]
    public async Task ExpiryAndFreshnessAreCheckedOnEveryEntitlementRead()
    {
        var repo = new RepositoryFixture();
        var service = new BillingService(repo, new AppleFixture(), clock);
        await service.Sync("alice", "signed", default);
        clock.Advance(TimeSpan.FromHours(1));
        Assert.Equal("reconciliation_required", (await service.Status("alice", default)).SubscriptionAccess);
        clock.Advance(TimeSpan.FromSeconds(16_400));
        Assert.Equal("inactive", (await service.Status("alice", default)).SubscriptionAccess);
        repo.AccountState = AccountState.Deleted;
        Assert.Equal("ACCOUNT_DISABLED", (await Assert.ThrowsAsync<BillingException>(() => service.Status("alice", default))).Code);
    }

    private sealed class AppleFixture : IAppleBillingGateway
    {
        public string LiveToken { get; set; } = Token;
        public int Reconciliations { get; private set; }
        public Task<PurchaseBinding> Purchase(string signed, CancellationToken cancellation) => Task.FromResult(new PurchaseBinding("chain", Token));
        public Task<AppleBillingEvent> Notification(string signed, CancellationToken cancellation) => Task.FromResult(new AppleBillingEvent("event", "chain"));
        public Task<Subscription> Reconcile(string chainId, long now, CancellationToken cancellation)
        {
            Reconciliations++;
            return Task.FromResult(new Subscription(chainId, "transaction", "monthly", LiveToken, SubscriptionStatus.Subscribed, 30_000, now));
        }
    }

    private sealed class RepositoryFixture : IBillingRepository
    {
        public AccountState AccountState { get; set; } = AccountState.Active;
        public StoredSubscription? Saved { get; private set; }
        public StoredBillingEvent? Item { get; private set; }
        public int Acknowledged { get; private set; }
        public Task<BillingAccount> Account(string userId, CancellationToken cancellation) =>
            Task.FromResult(new BillingAccount(userId, AccountState, Token, [], "username", null, 0));
        public Task<StoredSubscription?> Subscription(string chainId, CancellationToken cancellation) => Task.FromResult(Saved);
        public Task<IReadOnlyList<StoredSubscription>> Subscriptions(BillingAccount account, CancellationToken cancellation) =>
            Task.FromResult<IReadOnlyList<StoredSubscription>>(Saved is null ? [] : [Saved]);
        public Task SaveSubscription(BillingAccount account, Subscription snapshot, StoredSubscription? previous, CancellationToken cancellation)
        {
            Saved = new StoredSubscription(snapshot, account.UserId, (previous?.Revision ?? 0) + 1);
            return Task.CompletedTask;
        }
        public Task RecordEvent(string id, string? chainId, long now, CancellationToken cancellation)
        {
            Item ??= new StoredBillingEvent(id, chainId, BillingEventState.Pending, null, now, null, null, 0);
            return Task.CompletedTask;
        }
        public Task<StoredBillingEvent?> Event(string id, CancellationToken cancellation) => Task.FromResult(Item);
        public Task<IReadOnlyList<string>> ApplyIdentityEvent(StoredBillingEvent item, long now, CancellationToken cancellation) =>
            Task.FromResult<IReadOnlyList<string>>([]);
        public Task FinishEvent(string id, long now, CancellationToken cancellation)
        {
            Item = Item! with { State = BillingEventState.Processed };
            Acknowledged++;
            return Task.CompletedTask;
        }
    }
}
