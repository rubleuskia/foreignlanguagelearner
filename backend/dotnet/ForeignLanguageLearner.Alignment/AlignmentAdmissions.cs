using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Alignment;

internal sealed partial class AlignmentRepository
{
    private const int DailyJobLimit = 20;
    private const int UploadLimit = 20;
    private const int ActiveLimit = 2;
    private const int DailyStartLimit = 10;

    public Task<IdempotencyRecord?> Idempotency(string hash, string key, CancellationToken cancellation) =>
        Read<IdempotencyRecord>(table, IdempotencyKey(hash, key), cancellation);

    /// <summary>Atomically inserts the job, its idempotency record and capability binding, and takes the admission counters plus
    /// any paid reservation.</summary>
    public async Task Create(AlignmentJob job, string key, string digest, long now, IReadOnlyList<TransactWriteItem> reservation, CancellationToken cancellation)
    {
        var hash = job.AccessTokenHash;
        var day = Counters.Jobs(AlignmentRequest.Day(now));
        var actions = new List<TransactWriteItem>
        {
            Insert(Record(job, JobKey(job.JobId))),
            Insert(Record(new IdempotencyRecord { JobId = job.JobId, RequestHash = digest, DeleteAfter = job.DeleteAfter }, IdempotencyKey(hash, key))),
            Insert(Record(new TokenBinding { JobId = job.JobId, IdempotencyKey = key, DeleteAfter = job.DeleteAfter }, TokenKey(hash))),
            Increase(day, DailyJobLimit, job.DeleteAfter), Increase(Counters.Uploads, UploadLimit),
        };
        actions.AddRange(reservation);
        try { await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = actions }, cancellation); }
        catch (TransactionCanceledException error)
        {
            if (await Read<TokenBinding>(table, TokenKey(hash), cancellation) is not null)
                throw AlignmentRequest.Conflict("TOKEN_ALREADY_USED", "A job capability may authorize only one job.");
            if (await Count(day, cancellation) >= DailyJobLimit) throw Rate("DAILY_JOB_LIMIT", "Daily job limit reached.", AlignmentRequest.UntilTomorrow(now));
            if (await Count(Counters.Uploads, cancellation) >= UploadLimit) throw Rate("UPLOAD_CAPACITY", "Upload capacity is full.", 60);
            if (error.CancellationReasons?.Skip(5).Any(reason => reason.Code == "ConditionalCheckFailed") == true)
                throw new CloudException("ADMISSION_LIMIT", 429);
            throw AlignmentRequest.Conflict("CREATE_CONFLICT", "Job creation conflicted with another request.");
        }
    }

    public async Task<AlignmentJob> CompleteUploads(AlignmentJob job, string audio, string text, IReadOnlyList<UploadedPart> parts, long now,
        CancellationToken cancellation)
    {
        var update = RevisionUpdate(job,
        [
            ("audio_version_id", S(audio)), ("text_version_id", S(text)), ("completed_parts", Value(parts)), ("upload_complete", B(true)),
            ("updated_at", N(now)), ("revision", N(job.Revision + 1)),
        ], " AND attribute_not_exists(audio_version_id)");
        try
        {
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = update.Key, UpdateExpression = update.UpdateExpression, ConditionExpression = update.ConditionExpression,
                ExpressionAttributeNames = update.ExpressionAttributeNames, ExpressionAttributeValues = update.ExpressionAttributeValues,
            }, cancellation);
        }
        catch (ConditionalCheckFailedException)
        {
            var replay = await Get(job.JobId, cancellation);
            if (replay?.UploadComplete == true) return replay;
            throw AlignmentRequest.Conflict("INVALID_STATE", "Upload cannot be completed in the current state.");
        }
        return await Get(job.JobId, cancellation) ?? throw new InvalidDataException("Missing alignment job");
    }

    /// <summary>Moves an uploaded job to <c>starting</c>, recording the execution input and taking the active and daily start slots.</summary>
    public async Task<AlignmentJob> Start(AlignmentJob job, string canonical, string workflow, long now,
        IReadOnlyList<TransactWriteItem> access, CancellationToken cancellation)
    {
        var day = AlignmentRequest.Day(now);
        var count = Counters.Starts(day);
        var actions = new List<TransactWriteItem>
        {
            new() { Update = RevisionUpdate(job,
            [
                ("status", Status(JobStatus.Starting)), ("revision", N(job.Revision + 1)), ("updated_at", N(now)), ("start_requested_at", N(now)),
                ("execution_name", S(job.ExecutionName)), ("canonical_execution_input", S(canonical)), ("state_machine_version_arn", S(workflow)),
                ("admission_day", S(day)), ("upload_slot_released", B(true)), ("admission_released", B(false)),
            ], " AND upload_complete=:complete", [(":complete", B(true))]) },
            Increase(Counters.Active, ActiveLimit), Increase(count, DailyStartLimit, job.DeleteAfter),
            Release(table, CounterKey(Counters.Uploads), "count"),
        };
        actions.AddRange(access);
        try { return await Commit(job, actions, cancellation); }
        catch (TransactionCanceledException)
        {
            var current = await Get(job.JobId, cancellation);
            if (current is not null && current.Status != JobStatus.AwaitingUpload) return current;
            if (await Count(Counters.Active, cancellation) >= ActiveLimit) throw Rate("ACTIVE_CAPACITY", "Processing capacity is full.", 60);
            if (await Count(count, cancellation) >= DailyStartLimit) throw Rate("DAILY_START_LIMIT", "Daily start limit reached.", AlignmentRequest.UntilTomorrow(now));
            throw AlignmentRequest.Conflict("INVALID_STATE", "Job cannot start from its current state.");
        }
    }

    private TransactWriteItem Insert(DynamoItem item) => new()
    {
        Put = new Put { TableName = table, Item = item, ConditionExpression = "attribute_not_exists(pk)" },
    };

    private TransactWriteItem Increase(string counter, int maximum, long? expire = null)
    {
        var values = new DynamoItem { [":one"] = N(1), [":limit"] = N(maximum) };
        if (expire is { } ttl) values[":ttl"] = N(ttl);
        return new TransactWriteItem
        {
            Update = new Update
            {
                TableName = table, Key = CounterKey(counter), UpdateExpression = "ADD #count :one" + (expire is null ? "" : " SET delete_after=:ttl"),
                ConditionExpression = "attribute_not_exists(#count) OR #count < :limit", ExpressionAttributeNames = new() { ["#count"] = "count" },
                ExpressionAttributeValues = values,
            },
        };
    }

    private async Task<long> Count(string counter, CancellationToken cancellation) =>
        (await Read<AdmissionCounter>(table, CounterKey(counter), cancellation))?.Count ?? 0;

    private static AlignmentError Rate(string code, string message, int retry) => new(code, message, 429, retry);
}

/// <summary>Paid-mode entitlement checks and usage reservations against the billing tables.</summary>
internal sealed class PaidAlignmentAccess(IAmazonDynamoDB dynamo, string accounts, string subscriptions, string usage, string environment, CloudPolicy policy, string owner)
{
    public async Task<PaidAccount> Account(CancellationToken cancellation)
    {
        var account = await Read<PaidAccount>(accounts, new() { ["user_id"] = S(owner) }, cancellation);
        return account?.IsActive == true ? account : throw new CloudException("ACCOUNT_DISABLED", 403);
    }

    public async Task<(PaidSubscription Subscription, int Allowance)> Current(long now, CancellationToken cancellation)
    {
        var account = await Account(cancellation);
        var allowance = 0;
        PaidSubscription? chosen = null;
        foreach (var chain in (account.ChainIds ?? []).Order(StringComparer.Ordinal))
        {
            var subscription = await Read<PaidSubscription>(subscriptions, new() { ["chain_key"] = S($"{environment}#{chain}") }, cancellation);
            if (subscription is null || subscription.UserId != owner || subscription.Status is not ("subscribed" or "grace_period") ||
                subscription.AccessExpiresAt <= now || subscription.VerifiedAt <= now - 3600) continue;
            var limit = policy.Products.GetValueOrDefault(subscription.ProductId)?.Alignments ?? 0;
            if (limit <= allowance) continue;
            allowance = limit;
            chosen = subscription;
        }
        return chosen is null ? throw new CloudException("SUBSCRIPTION_REQUIRED", 403) : (chosen, allowance);
    }

    /// <summary>Initializes the usage counters and returns the reservation to store on the job with the transaction items that take it.</summary>
    public async Task<(PaidReservation Reservation, IReadOnlyList<TransactWriteItem> Actions)> Reserve(long now, CancellationToken cancellation)
    {
        var (subscription, allowance) = await Current(now, cancellation);
        var (period, reset) = CloudPolicy.Period(now);
        var quota = $"quota:{owner}:alignments:{period}";
        string[] active = ["active:global", $"active:{owner}"];
        var reservation = new PaidReservation
        {
            UserId = owner, Feature = "alignments", PeriodId = period, ResetAt = reset, PolicyVersion = policy.Version,
            QuotaKey = quota, ReleaseKeys = active, Settled = false,
        };
        (string Key, int Limit)[] counters =
        [
            (quota, allowance), (active[0], policy.ConcurrentLimit), (active[1], policy.PerUserConcurrent),
            ($"minute:{owner}:{now / 60}", policy.PerUserMinute), ($"day:global:{now / 86400}", policy.DailyLimit),
        ];
        var result = Checks(subscription, now).ToList();
        foreach (var (key, limit) in counters)
        {
            var temporary = !key.StartsWith("active:", StringComparison.Ordinal);
            var values = new DynamoItem { [":zero"] = N(0) };
            if (temporary) values[":expiry"] = N(now + 90 * 86400);
            var row = new DynamoItem { ["counter_id"] = S(key) };
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = usage, Key = row, UpdateExpression = "SET #v=if_not_exists(#v,:zero)" + (temporary ? ", delete_after=:expiry" : ""),
                ExpressionAttributeNames = new() { ["#v"] = "value" }, ExpressionAttributeValues = values,
            }, cancellation);
            result.Add(new TransactWriteItem { Update = new Update
            {
                TableName = usage, Key = row, UpdateExpression = "ADD #v :one", ConditionExpression = "#v < :limit",
                ExpressionAttributeNames = new() { ["#v"] = "value" }, ExpressionAttributeValues = new() { [":one"] = N(1), [":limit"] = N(limit) },
            } });
        }
        return (reservation, result);
    }

    public IReadOnlyList<TransactWriteItem> Checks(PaidSubscription subscription, long now) =>
    [
        new() { ConditionCheck = new ConditionCheck
        {
            TableName = accounts, Key = new() { ["user_id"] = S(owner) }, ConditionExpression = "#s=:active",
            ExpressionAttributeNames = new() { ["#s"] = "state" }, ExpressionAttributeValues = new() { [":active"] = S("active") },
        } },
        new() { ConditionCheck = new ConditionCheck
        {
            TableName = subscriptions, Key = new() { ["chain_key"] = S(subscription.ChainKey) },
            ConditionExpression = "revision=:revision AND user_id=:owner AND access_expires_at>:now AND verified_at>:fresh",
            ExpressionAttributeValues = new()
            {
                [":revision"] = N(subscription.Revision), [":owner"] = S(owner),
                [":now"] = N(now), [":fresh"] = N(now - 3600),
            },
        } },
    ];

    private async Task<T?> Read<T>(string table, DynamoItem key, CancellationToken cancellation) where T : class
    {
        var item = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, Key = key, ConsistentRead = true }, cancellation);
        return item.Item is { Count: > 0 } value ? CloudDynamo.Item<T>(value, AlignmentJson.Storage) : null;
    }

    private static AttributeValue S(string value) => new() { S = value };
    private static AttributeValue N(long value) => new() { N = value.ToString(System.Globalization.CultureInfo.InvariantCulture) };
}
