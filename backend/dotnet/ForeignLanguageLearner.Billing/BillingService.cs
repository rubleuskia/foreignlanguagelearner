using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Billing;

public sealed record BillingAccount(string UserId, string State, string? AppAccountToken, IReadOnlyList<string> ChainIds,
    string? CognitoUsername, long? ValidAfter, long LastAuthTime);
public sealed record BillingIdentity(string UserId, string Username, string? AppleSubject, long AuthTime);
public sealed record StoredSubscription(Subscription Value, string UserId, long Revision);
public sealed record StoredBillingEvent(string EventId, string? ChainId, string State, string? Kind, long ReceivedAt,
    string? IdentitySubject, string? IdentityType, long OccurredAt);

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
    Func<JsonObject, BillingAccount, IReadOnlyList<StoredSubscription>, long, CancellationToken, Task>? projectAllowances = null,
    Func<string, CancellationToken, Task>? deleteIdentity = null)
{
    public async Task<BillingAccount> Account(string userId, CancellationToken cancellation)
    {
        var account = await repository.Account(userId, cancellation);
        if (account.State != "active") throw new BillingException("ACCOUNT_DISABLED", 403);
        return account;
    }

    public async Task<JsonObject> Status(string userId, CancellationToken cancellation)
    {
        var account = await Account(userId, cancellation);
        var subscriptions = await repository.Subscriptions(account, cancellation);
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var view = Entitlement(subscriptions, now);
        if (projectAllowances is not null) await projectAllowances(view, account, subscriptions, now, cancellation);
        return view;
    }

    public async Task<JsonObject> Sync(string userId, string signed, CancellationToken cancellation)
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
        if (userId is null || account?.State != "active") return;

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
        if (item is null || item.State == "processed") return;
        if (item.Kind == "apple_identity")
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

    internal static JsonObject Entitlement(IReadOnlyList<StoredSubscription> subscriptions, long now)
    {
        var available = subscriptions.Select(item => item.Value)
            .Where(item => item.Status is "subscribed" or "grace_period" && item.AccessExpiresAt > now).ToArray();
        var expiry = available.Where(item => item.VerifiedAt > now - 3600).Select(item => (long?)item.AccessExpiresAt).Max();
        return new JsonObject
        {
            ["schema_version"] = 1,
            ["subscription_access"] = expiry.HasValue ? "active" : available.Length > 0 ? "reconciliation_required" : "inactive",
            ["access_expires_at"] = expiry,
            ["subscriptions"] = new JsonArray(subscriptions.Select(item => (JsonNode)new JsonObject
            {
                ["product_id"] = item.Value.ProductId, ["status"] = item.Value.Status,
                ["access_expires_at"] = item.Value.AccessExpiresAt, ["verified_at"] = item.Value.VerifiedAt,
            }).ToArray()),
            ["features"] = new JsonObject { ["context_analysis"] = false, ["word_explanation"] = false, ["alignment"] = false },
            ["allowance"] = null,
            ["policy_version"] = "billing-foundation-v1",
        };
    }
}
