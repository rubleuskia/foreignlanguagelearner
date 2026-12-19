namespace ForeignLanguageLearner.Billing;

public sealed record BillingAccount(string UserId, AccountState State, string? AppAccountToken, IReadOnlyList<string> ChainIds,
    string? CognitoUsername, long? ValidAfter, long LastAuthTime);
public sealed record BillingIdentity(string UserId, string Username, string? AppleSubject, long AuthTime);
public sealed record StoredSubscription(Subscription Value, string UserId, long Revision);
public sealed record StoredBillingEvent(string EventId, string? ChainId, BillingEventState State, BillingEventKind? Kind, long ReceivedAt,
    string? IdentitySubject, AppleIdentityEventType? IdentityType, long OccurredAt);

internal interface IBillingRepository
{
    Task<BillingAccount> Account(string userId, CancellationToken cancellation);
    Task<IReadOnlyList<StoredSubscription>> Subscriptions(BillingAccount account, CancellationToken cancellation);
    Task<StoredSubscription?> Subscription(string chainId, CancellationToken cancellation);
    Task SaveSubscription(BillingAccount account, Subscription snapshot, StoredSubscription? previous, CancellationToken cancellation);
    Task RecordEvent(string id, string? chainId, long now, CancellationToken cancellation);
    Task<StoredBillingEvent?> Event(string id, CancellationToken cancellation);
    Task<IReadOnlyList<string>> ApplyIdentityEvent(StoredBillingEvent item, long now, CancellationToken cancellation);
    Task FinishEvent(string id, long now, CancellationToken cancellation);
}

public interface IAppleBillingGateway
{
    Task<PurchaseBinding> Purchase(string signed, CancellationToken cancellation = default);
    Task<AppleBillingEvent> Notification(string signed, CancellationToken cancellation = default);
    Task<Subscription> Reconcile(string chainId, long now, CancellationToken cancellation = default);
}

internal sealed class BillingService(IBillingRepository repository, IAppleBillingGateway? apple, TimeProvider clock,
    Func<EntitlementView, BillingAccount, IReadOnlyList<StoredSubscription>, long, CancellationToken, Task<EntitlementView>>? projectAllowances = null,
    Func<string, CancellationToken, Task>? deleteIdentity = null)
{
    public async Task<BillingAccount> Account(string userId, CancellationToken cancellation)
    {
        var account = await repository.Account(userId, cancellation);
        if (account.State != AccountState.Active) throw new BillingException("ACCOUNT_DISABLED", 403);
        return account;
    }

    public async Task<EntitlementView> Status(string userId, CancellationToken cancellation)
    {
        var account = await Account(userId, cancellation);
        var subscriptions = await repository.Subscriptions(account, cancellation);
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var view = Entitlement(subscriptions, now);
        return projectAllowances is null ? view : await projectAllowances(view, account, subscriptions, now, cancellation);
    }

    public async Task<EntitlementView> Sync(string userId, string signed, CancellationToken cancellation)
    {
        var account = await Account(userId, cancellation);
        var binding = await Gateway.Purchase(signed, cancellation);
        RequireAccountToken(account, binding.AppAccountToken);
        await Reconcile(binding.ChainId, cancellation, userId, account);
        return await Status(userId, cancellation);
    }

    public async Task Reconcile(string chainId, CancellationToken cancellation, string? userId = null, BillingAccount? account = null)
    {
        var previous = await repository.Subscription(chainId, cancellation);
        if (previous is not null)
        {
            if (userId is not null && previous.UserId != userId) throw new BillingException("PURCHASE_ACCOUNT_CONFLICT", 409);
            userId = previous.UserId;
            account = await repository.Account(userId, cancellation);
        }
        if (userId is null || account?.State != AccountState.Active) return;

        var snapshot = await Gateway.Reconcile(chainId, clock.GetUtcNow().ToUnixTimeSeconds(), cancellation);
        RequireAccountToken(account, snapshot.AppAccountToken);
        await repository.SaveSubscription(account, snapshot, previous, cancellation);
    }

    public async Task Webhook(string signed, CancellationToken cancellation)
    {
        var value = await Gateway.Notification(signed, cancellation);
        await repository.RecordEvent(value.EventId, value.ChainId, clock.GetUtcNow().ToUnixTimeSeconds(), cancellation);
    }

    public async Task ProcessEvent(string id, CancellationToken cancellation)
    {
        var item = await repository.Event(id, cancellation);
        if (item is null || item.State == BillingEventState.Processed) return;
        if (item.Kind == BillingEventKind.AppleIdentity)
        {
            var names = await repository.ApplyIdentityEvent(item, clock.GetUtcNow().ToUnixTimeSeconds(), cancellation);
            if (deleteIdentity is not null)
                foreach (var username in names) await deleteIdentity(username, cancellation);
        }
        else if (!string.IsNullOrEmpty(item.ChainId)) await Reconcile(item.ChainId, cancellation);
        await repository.FinishEvent(id, clock.GetUtcNow().ToUnixTimeSeconds(), cancellation);
    }

    private IAppleBillingGateway Gateway => apple ?? throw new InvalidOperationException("The operation requires an Apple verifier");

    private static void RequireAccountToken(BillingAccount account, string token)
    {
        if (AppleGateway.CanonicalToken(account.AppAccountToken) != token) throw new BillingException("PURCHASE_ACCOUNT_CONFLICT", 409);
    }

    /// <summary>The entitlements without a cloud policy: no features and no allowance.</summary>
    internal static EntitlementView Entitlement(IReadOnlyList<StoredSubscription> subscriptions, long now)
    {
        var available = subscriptions.Select(item => item.Value)
            .Where(item => item.Status.GrantsAccess() && item.AccessExpiresAt > now).ToArray();
        var expiry = available.Where(item => item.VerifiedAt > now - 3600).Select(item => (long?)item.AccessExpiresAt).Max();
        return new EntitlementView
        {
            SubscriptionAccess = expiry.HasValue ? "active" : available.Length > 0 ? "reconciliation_required" : "inactive",
            AccessExpiresAt = expiry,
            Subscriptions = subscriptions.Select(item => new EntitlementSubscription
            {
                ProductId = item.Value.ProductId, Status = item.Value.Status, AccessExpiresAt = item.Value.AccessExpiresAt, VerifiedAt = item.Value.VerifiedAt,
            }).ToArray(),
            Features = new EntitlementFeatures { ContextAnalysis = false, WordExplanation = false, Alignment = false },
            PolicyVersion = "billing-foundation-v1",
        };
    }
}
