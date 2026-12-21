using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Alignment;

/// <summary>
/// Single-table store of alignment jobs. Record kinds: <see cref="AlignmentJob"/> (<c>JOB#{id}</c>/<c>METADATA</c>),
/// <see cref="IdempotencyRecord"/> (<c>IDEMP#{hash}</c>/<c>{key}</c>), <see cref="TokenBinding"/> (<c>TOKEN#{hash}</c>/<c>BINDING</c>),
/// and <see cref="AdmissionCounter"/> (<c>COUNTER#{name}</c>/<c>VALUE</c>).
/// Keys, attribute names and update expressions never leave this class.
/// </summary>
internal sealed partial class AlignmentRepository(IAmazonDynamoDB dynamo, string table)
{
    private const long ResultLifetime = 86400;
    private const long RecordLifetime = 604800;

    public Task<AlignmentJob?> Get(string id, CancellationToken cancellation) => Read<AlignmentJob>(table, JobKey(id), cancellation);

    public async Task<AlignmentJob> Finalize(AlignmentJob job, JobStatus status, long now, string? error, JobResult? result, CancellationToken cancellation)
    {
        if (!job.Status.IsActive()) return job;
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

    /// <summary>Returns up to <paramref name="limit"/> jobs that may need repair, filtered server-side.</summary>
    public async Task<IReadOnlyList<AlignmentJob>> ReconcilePage(long now, int limit, CancellationToken cancellation)
    {
        var request = new ScanRequest
        {
            TableName = table, Limit = limit,
            FilterExpression = "begins_with(pk,:job) AND (#status IN (:starting,:running,:cancelling) OR cleanup_pending=:yes OR (#status=:awaiting AND upload_expires_at<=:now) OR (result_expires_at<=:now AND (attribute_not_exists(retained_artifacts_deleted) OR retained_artifacts_deleted=:no)))",
            ExpressionAttributeNames = new() { ["#status"] = "status" },
            ExpressionAttributeValues = new()
            {
                [":job"] = S("JOB#"), [":starting"] = Status(JobStatus.Starting), [":running"] = Status(JobStatus.Running),
                [":cancelling"] = Status(JobStatus.Cancelling), [":awaiting"] = Status(JobStatus.AwaitingUpload), [":yes"] = B(true),
                [":no"] = B(false), [":now"] = N(now),
            },
        };
        var result = new List<AlignmentJob>(limit);
        for (var index = 0; index < 10 && result.Count < limit; index++)
        {
            var page = await dynamo.ScanAsync(request, cancellation);
            result.AddRange((page.Items ?? []).Select(Entity<AlignmentJob>));
            request.ExclusiveStartKey = page.LastEvaluatedKey;
            if (page.LastEvaluatedKey is not { Count: > 0 }) break;
        }
        return result.Take(limit).ToArray();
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
    private static DynamoItem Key(string pk, string sk) => new() { ["pk"] = S(pk), ["sk"] = S(sk) };

    private static AttributeValue S(string value) => new() { S = value };
    private static AttributeValue N(long value) => new() { N = value.ToString(System.Globalization.CultureInfo.InvariantCulture) };
    private static AttributeValue B(bool value) => new() { BOOL = value };
    private static AttributeValue Status(JobStatus status) => S(status.Name());
    private static AttributeValue Value<T>(T value) => CloudDynamo.Value(value, AlignmentJson.Storage);
}
