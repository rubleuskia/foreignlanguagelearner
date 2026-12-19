using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Alignment;

/// <summary>
/// Single-table store of alignment jobs. Record kinds: <see cref="AlignmentJob"/> (<c>JOB#{id}</c>/<c>METADATA</c>),
/// <see cref="IdempotencyRecord"/> (<c>IDEMP#{hash}</c>/<c>{key}</c>), <see cref="TokenBinding"/> (<c>TOKEN#{hash}</c>/<c>BINDING</c>),
/// <see cref="AdmissionCounter"/> (<c>COUNTER#{name}</c>/<c>VALUE</c>) and the paid reconcile cursor (<c>MAINTENANCE#PAID</c>/<c>CURSOR</c>).
/// Keys, attribute names and update expressions never leave this class.
/// </summary>
internal sealed partial class AlignmentRepository(IAmazonDynamoDB dynamo, string table, string? accounts, string? usage)
{
    private const long ResultLifetime = 86400;
    private const long RecordLifetime = 604800;

    public bool IsPaid => !string.IsNullOrEmpty(usage) && !string.IsNullOrEmpty(accounts);

    public Task<AlignmentJob?> Get(string id, CancellationToken cancellation) => Read<AlignmentJob>(table, JobKey(id), cancellation);

    public async Task<bool> IsOwnerDeleted(AlignmentJob job, CancellationToken cancellation) =>
        IsPaid && job.OwnerUserId is { Length: > 0 } owner &&
        (await Read<PaidAccount>(accounts!, AccountKey(owner), cancellation))?.IsActive != true;

    public async Task<AlignmentJob> Finalize(AlignmentJob job, JobStatus status, long now, string? error, JobResult? result, CancellationToken cancellation)
    {
        if (!job.Status.IsActive()) return job;
        if (await IsOwnerDeleted(job, cancellation))
        {
            status = JobStatus.Cancelled;
            result = null;
        }
        var released = job.AdmissionReleased ?? true;
        var fields = result is null ? new List<(string, AttributeValue)>() : Fields(result);
        fields.AddRange(
        [
            ("status", Status(status)), ("revision", N(job.Revision + 1)), ("updated_at", N(now)), ("completed_at", N(now)),
            ("result_expires_at", N(now + ResultLifetime)), ("delete_after", N(now + RecordLifetime)), ("admission_released", B(true)),
            ("cleanup_pending", B(true)),
        ]);
        if (error is not null) fields.Add(("error_code", S(error)));
        var update = RevisionUpdate(job, fields, " AND admission_released=:released", [(":released", B(released))]);
        var transactions = new List<TransactWriteItem> { new() { Update = update } };
        if (!released) transactions.Add(Release(table, CounterKey(Counters.Active), "count"));
        AddSettlement(job, transactions, update, status.IsSuccess());
        return await Commit(job, transactions, cancellation);
    }

    public async Task<AlignmentJob> Expire(AlignmentJob job, long now, CancellationToken cancellation)
    {
        if (job.Status != JobStatus.AwaitingUpload) return job;
        var change = RevisionUpdate(job,
        [
            ("status", Status(JobStatus.Expired)), ("updated_at", N(now)), ("completed_at", N(now)), ("upload_slot_released", B(true)),
            ("cleanup_pending", B(true)), ("revision", N(job.Revision + 1)),
        ], " AND upload_slot_released=:not_released", [(":not_released", B(false))]);
        var actions = new List<TransactWriteItem> { new() { Update = change }, Release(table, CounterKey(Counters.Uploads), "count") };
        AddSettlement(job, actions, change, charge: false);
        return await Commit(job, actions, cancellation);
    }

    public async Task<AlignmentJob> RequestCancel(AlignmentJob job, long now, CancellationToken cancellation)
    {
        var current = job.Status;
        if (current.IsTerminal() || current == JobStatus.Cancelling) return job;
        if (current is not (JobStatus.AwaitingUpload or JobStatus.Starting or JobStatus.Running)) throw new CloudException("INVALID_STATE", 409);
        var fields = new List<(string, AttributeValue)>
        {
            ("status", Status(JobStatus.Cancelling)), ("cancel_requested_at", N(now)), ("updated_at", N(now)), ("revision", N(job.Revision + 1)),
        };
        var actions = new List<TransactWriteItem>();
        if (current == JobStatus.AwaitingUpload && job.UploadSlotReleased != true)
        {
            fields.Add(("upload_slot_released", B(true)));
            actions.Add(Release(table, CounterKey(Counters.Uploads), "count"));
        }
        actions.Insert(0, new TransactWriteItem { Update = RevisionUpdate(job, fields) });
        return await Commit(job, actions, cancellation);
    }

    public Task SetExecutionArn(AlignmentJob job, string arn, long now, CancellationToken cancellation) =>
        dynamo.UpdateItemAsync(new UpdateItemRequest
        {
            TableName = table, Key = JobKey(job.JobId),
            UpdateExpression = "SET execution_arn=if_not_exists(execution_arn,:arn), updated_at=:now",
            ConditionExpression = "#s=:starting AND execution_name=:name",
            ExpressionAttributeNames = new() { ["#s"] = "status" },
            ExpressionAttributeValues = new()
            {
                [":arn"] = S(arn), [":now"] = N(now), [":starting"] = Status(JobStatus.Starting), [":name"] = S(job.ExecutionName),
            },
        }, cancellation);

    public Task MarkClean(AlignmentJob job, long now, CancellationToken cancellation) => dynamo.UpdateItemAsync(new UpdateItemRequest
    {
        TableName = table, Key = JobKey(job.JobId), UpdateExpression = "SET cleanup_pending=:no, updated_at=:now",
        ConditionExpression = "cleanup_pending=:yes", ExpressionAttributeValues = new() { [":no"] = B(false), [":now"] = N(now), [":yes"] = B(true) },
    }, cancellation);

    public Task MarkDeleted(AlignmentJob job, long now, CancellationToken cancellation) => dynamo.UpdateItemAsync(new UpdateItemRequest
    {
        TableName = table, Key = JobKey(job.JobId), UpdateExpression = "SET retained_artifacts_deleted=:yes, updated_at=:now",
        ExpressionAttributeValues = new() { [":yes"] = B(true), [":now"] = N(now) },
    }, cancellation);

    /// <summary>Returns up to <paramref name="limit"/> jobs that may need repair. Public jobs are filtered server-side; paid jobs are
    /// scanned in full, resuming from the stored <c>MAINTENANCE#PAID</c> cursor.</summary>
    public async Task<IReadOnlyList<AlignmentJob>> ReconcilePage(long now, int limit, CancellationToken cancellation)
    {
        var marker = Key("MAINTENANCE#PAID", "CURSOR");
        var cursor = IsPaid ? await ReadCursor(marker, cancellation) : null;
        var request = new ScanRequest
        {
            TableName = table, Limit = limit, FilterExpression = "begins_with(pk,:job)",
            ExpressionAttributeValues = new() { [":job"] = S("JOB#") }, ExclusiveStartKey = cursor,
        };
        if (!IsPaid)
        {
            request.FilterExpression += " AND (#status IN (:starting,:running,:cancelling) OR cleanup_pending=:yes OR (#status=:awaiting AND upload_expires_at<=:now) OR (result_expires_at<=:now AND (attribute_not_exists(retained_artifacts_deleted) OR retained_artifacts_deleted=:no)))";
            request.ExpressionAttributeNames = new() { ["#status"] = "status" };
            request.ExpressionAttributeValues[":starting"] = Status(JobStatus.Starting);
            request.ExpressionAttributeValues[":running"] = Status(JobStatus.Running);
            request.ExpressionAttributeValues[":cancelling"] = Status(JobStatus.Cancelling);
            request.ExpressionAttributeValues[":awaiting"] = Status(JobStatus.AwaitingUpload);
            request.ExpressionAttributeValues[":yes"] = B(true);
            request.ExpressionAttributeValues[":no"] = B(false);
            request.ExpressionAttributeValues[":now"] = N(now);
        }
        var result = new List<AlignmentJob>(limit);
        for (var index = 0; index < 10 && result.Count < limit; index++)
        {
            if (IsPaid) request.Limit = limit - result.Count;
            var page = await dynamo.ScanAsync(request, cancellation);
            result.AddRange((page.Items ?? []).Select(Entity<AlignmentJob>));
            request.ExclusiveStartKey = page.LastEvaluatedKey;
            if (page.LastEvaluatedKey is not { Count: > 0 }) break;
        }
        if (IsPaid)
        {
            // The cursor is an opaque DynamoDB start key; NULL marks a completed pass.
            marker["cursor"] = request.ExclusiveStartKey is { Count: > 0 } next ? new AttributeValue { M = next } : new AttributeValue { NULL = true };
            await dynamo.PutItemAsync(table, marker, cancellation);
        }
        return result.Take(limit).ToArray();
    }

    private async Task<DynamoItem?> ReadCursor(DynamoItem marker, CancellationToken cancellation)
    {
        var stored = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, Key = marker, ConsistentRead = true }, cancellation);
        return stored.Item?.GetValueOrDefault("cursor") is { M: { } cursor } ? cursor : null;
    }

    private void AddSettlement(AlignmentJob job, List<TransactWriteItem> actions, Update update, bool charge)
    {
        if (!IsPaid || job.PaidReservation is not { } reservation) return;
        update.UpdateExpression += ", paid_settled=:paid_true";
        update.ConditionExpression += " AND paid_settled=:paid_false";
        update.ExpressionAttributeValues[":paid_true"] = B(true);
        update.ExpressionAttributeValues[":paid_false"] = B(false);
        var counters = reservation.ReleaseKeys.AsEnumerable();
        if (!charge) counters = counters.Append(reservation.QuotaKey);
        actions.AddRange(counters.Select(counter => Release(usage!, UsageKey(counter), "value")));
        if (charge) actions.Add(new TransactWriteItem { ConditionCheck = new ConditionCheck
        {
            TableName = accounts!, Key = AccountKey(job.OwnerUserId ?? throw new InvalidDataException("Paid job has no owner")),
            ConditionExpression = "#s=:active", ExpressionAttributeNames = new() { ["#s"] = "state" },
            ExpressionAttributeValues = new() { [":active"] = S("active") },
        } });
    }

    /// <summary>Optimistic update of a job guarded by its current status and revision.</summary>
    private Update RevisionUpdate(AlignmentJob job, IReadOnlyList<(string Name, AttributeValue Value)> writes, string extraCondition = "",
        IReadOnlyList<(string Name, AttributeValue Value)>? conditionValues = null)
    {
        var names = new Dictionary<string, string> { ["#state"] = "status" };
        var values = (conditionValues ?? []).ToDictionary(pair => pair.Name, pair => pair.Value);
        values[":current"] = Status(job.Status);
        values[":revision"] = N(job.Revision);
        var set = new List<string>();
        foreach (var (name, value) in writes)
        {
            names[$"#f{set.Count}"] = name;
            values[$":v{set.Count}"] = value;
            set.Add($"#f{set.Count}=:v{set.Count}");
        }
        return new Update
        {
            TableName = table, Key = JobKey(job.JobId), UpdateExpression = "SET " + string.Join(", ", set),
            ConditionExpression = "#state=:current AND revision=:revision" + extraCondition,
            ExpressionAttributeNames = names, ExpressionAttributeValues = values,
        };
    }

    private async Task<AlignmentJob> Commit(AlignmentJob job, List<TransactWriteItem> actions, CancellationToken cancellation)
    {
        await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = actions }, cancellation);
        return await Get(job.JobId, cancellation) ?? throw new InvalidDataException("Missing alignment job");
    }

    private async Task<T?> Read<T>(string name, DynamoItem key, CancellationToken cancellation) where T : class
    {
        var result = await dynamo.GetItemAsync(new GetItemRequest { TableName = name, Key = key, ConsistentRead = true }, cancellation);
        return result.Item is { Count: > 0 } item ? Entity<T>(item) : null;
    }

    private static T Entity<T>(DynamoItem item) => CloudDynamo.Item<T>(item, AlignmentJson.Storage);

    /// <summary>Encodes an entity for a conditional insert under the given key.</summary>
    private static DynamoItem Record<T>(T entity, DynamoItem key)
    {
        var item = CloudDynamo.Item(entity, AlignmentJson.Storage);
        foreach (var (name, value) in key) item[name] = value;
        return item;
    }

    /// <summary>The non-null fields of a typed partial record, in declaration order.</summary>
    private static List<(string, AttributeValue)> Fields<T>(T value) =>
        CloudDynamo.Item(value, AlignmentJson.Storage).Select(pair => (pair.Key, pair.Value)).ToList();

    private static TransactWriteItem Release(string table, DynamoItem key, string field) => new()
    {
        Update = new Update
        {
            TableName = table, Key = key, UpdateExpression = "ADD #counter :minus", ConditionExpression = "#counter>:zero",
            ExpressionAttributeNames = new() { ["#counter"] = field },
            ExpressionAttributeValues = new() { [":minus"] = N(-1), [":zero"] = N(0) },
        },
    };

    private static DynamoItem JobKey(string id) => Key($"JOB#{id}", "METADATA");
    private static DynamoItem IdempotencyKey(string hash, string key) => Key($"IDEMP#{hash}", key);
    private static DynamoItem TokenKey(string hash) => Key($"TOKEN#{hash}", "BINDING");
    private static DynamoItem CounterKey(string name) => Key($"COUNTER#{name}", "VALUE");
    private static DynamoItem AccountKey(string owner) => new() { ["user_id"] = S(owner) };
    private static DynamoItem UsageKey(string counter) => new() { ["counter_id"] = S(counter) };
    private static DynamoItem Key(string pk, string sk) => new() { ["pk"] = S(pk), ["sk"] = S(sk) };

    private static AttributeValue S(string value) => new() { S = value };
    private static AttributeValue N(long value) => new() { N = value.ToString(System.Globalization.CultureInfo.InvariantCulture) };
    private static AttributeValue B(bool value) => new() { BOOL = value };
    private static AttributeValue Status(JobStatus status) => S(status.Name());
    private static AttributeValue Value<T>(T value) => CloudDynamo.Value(value, AlignmentJson.Storage);
}
