using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Alignment;

internal sealed partial class AlignmentRepository(IAmazonDynamoDB dynamo, string table, string? accounts, string? usage)
{
    public bool IsPaid => !string.IsNullOrEmpty(usage) && !string.IsNullOrEmpty(accounts);

    public Task<JsonObject?> Get(string id, CancellationToken cancellation) => GetItem(table, JobKey(id), cancellation);

    public async Task<bool> IsOwnerDeleted(JsonObject job, CancellationToken cancellation) =>
        IsPaid && job["owner_user_id"]?.ToString() is { Length: > 0 } owner &&
        (await GetItem(accounts!, Attributes(new JsonObject { ["user_id"] = owner }), cancellation))?["state"]?.ToString() != "active";

    public async Task<JsonObject> Finalize(JsonObject job, string status, long now, string? error, JsonObject? manifest, CancellationToken cancellation)
    {
        if (!Active(job.Text("status"))) return job;
        if (await IsOwnerDeleted(job, cancellation))
        {
            status = "cancelled";
            manifest = null;
        }
        var released = job["admission_released"]?.GetValue<bool>() ?? true;
        var revision = job.Number("revision");
        var fields = manifest?.DeepClone().AsObject() ?? new JsonObject();
        fields["status"] = status;
        fields["revision"] = revision + 1;
        fields["updated_at"] = now;
        fields["completed_at"] = now;
        fields["result_expires_at"] = now + 86400;
        fields["delete_after"] = now + 604800;
        fields["admission_released"] = true;
        fields["cleanup_pending"] = true;
        if (error is not null) fields["error_code"] = error;
        var values = new JsonObject { [":released"] = released };
        var update = RevisionUpdate(job, fields, " AND admission_released=:released", values);
        var transactions = new List<TransactWriteItem> { new() { Update = update } };
        if (!released) transactions.Add(Counter(table, Key("COUNTER#ACTIVE", "VALUE"), "count"));
        AddSettlement(job, transactions, update, status is "succeeded" or "succeeded_with_review");
        return await Commit(job, transactions, cancellation);
    }

    public async Task<JsonObject> Expire(JsonObject job, long now, CancellationToken cancellation)
    {
        if (job.Text("status") != "awaiting_upload") return job;
        var change = RevisionUpdate(job, new JsonObject
        {
            ["status"] = "expired", ["updated_at"] = now, ["completed_at"] = now, ["upload_slot_released"] = true,
            ["cleanup_pending"] = true, ["revision"] = job.Number("revision") + 1,
        }, " AND upload_slot_released=:not_released", new JsonObject { [":not_released"] = false });
        var actions = new List<TransactWriteItem> { new() { Update = change }, Counter(table, Key("COUNTER#UPLOADS", "VALUE"), "count") };
        AddSettlement(job, actions, change, charge: false);
        return await Commit(job, actions, cancellation);
    }

    public async Task<JsonObject> RequestCancel(JsonObject job, long now, CancellationToken cancellation)
    {
        var current = job.Text("status");
        if (Terminal(current) || current == "cancelling") return job;
        if (current is not ("awaiting_upload" or "starting" or "running")) throw new CloudException("INVALID_STATE", 409);
        var fields = new JsonObject
        {
            ["status"] = "cancelling", ["cancel_requested_at"] = now, ["updated_at"] = now, ["revision"] = job.Number("revision") + 1,
        };
        var actions = new List<TransactWriteItem>();
        if (current == "awaiting_upload" && job["upload_slot_released"]?.GetValue<bool>() != true)
        {
            fields["upload_slot_released"] = true;
            actions.Add(Counter(table, Key("COUNTER#UPLOADS", "VALUE"), "count"));
        }
        actions.Insert(0, new TransactWriteItem { Update = RevisionUpdate(job, fields) });
        return await Commit(job, actions, cancellation);
    }

    public Task SetExecutionArn(JsonObject job, string arn, long now, CancellationToken cancellation) =>
        dynamo.UpdateItemAsync(new UpdateItemRequest
        {
            TableName = table, Key = JobKey(job.Text("job_id")),
            UpdateExpression = "SET execution_arn=if_not_exists(execution_arn,:arn), updated_at=:now",
            ConditionExpression = "#s=:starting AND execution_name=:name",
            ExpressionAttributeNames = new() { ["#s"] = "status" },
            ExpressionAttributeValues = Attributes(new JsonObject
            {
                [":arn"] = arn, [":now"] = now, [":starting"] = "starting", [":name"] = job.Text("execution_name"),
            }),
        }, cancellation);

    public Task MarkClean(JsonObject job, long now, CancellationToken cancellation) => dynamo.UpdateItemAsync(new UpdateItemRequest
    {
        TableName = table, Key = JobKey(job.Text("job_id")), UpdateExpression = "SET cleanup_pending=:no, updated_at=:now",
        ConditionExpression = "cleanup_pending=:yes", ExpressionAttributeValues = Attributes(new JsonObject { [":no"] = false, [":now"] = now, [":yes"] = true }),
    }, cancellation);

    public Task MarkDeleted(JsonObject job, long now, CancellationToken cancellation) => dynamo.UpdateItemAsync(new UpdateItemRequest
    {
        TableName = table, Key = JobKey(job.Text("job_id")), UpdateExpression = "SET retained_artifacts_deleted=:yes, updated_at=:now",
        ExpressionAttributeValues = Attributes(new JsonObject { [":yes"] = true, [":now"] = now }),
    }, cancellation);

    public async Task<IReadOnlyList<JsonObject>> ReconcilePage(long now, int limit, CancellationToken cancellation)
    {
        var marker = Key("MAINTENANCE#PAID", "CURSOR");
        var current = IsPaid ? await GetItem(table, marker, cancellation) : null;
        var request = new ScanRequest
        {
            TableName = table, Limit = limit, FilterExpression = "begins_with(pk,:job)",
            ExpressionAttributeValues = Attributes(new JsonObject { [":job"] = "JOB#" }),
            ExclusiveStartKey = current?["cursor"] is JsonObject cursor ? Attributes(cursor) : null,
        };
        if (!IsPaid)
        {
            request.FilterExpression += " AND (#status IN (:starting,:running,:cancelling) OR cleanup_pending=:yes OR (#status=:awaiting AND upload_expires_at<=:now) OR (result_expires_at<=:now AND (attribute_not_exists(retained_artifacts_deleted) OR retained_artifacts_deleted=:no)))";
            request.ExpressionAttributeNames = new() { ["#status"] = "status" };
            foreach (var (key, value) in Attributes(new JsonObject
            {
                [":starting"] = "starting", [":running"] = "running", [":cancelling"] = "cancelling",
                [":awaiting"] = "awaiting_upload", [":yes"] = true, [":no"] = false, [":now"] = now,
            })) request.ExpressionAttributeValues[key] = value;
        }
        var result = new List<JsonObject>(limit);
        for (var index = 0; index < 10 && result.Count < limit; index++)
        {
            if (IsPaid) request.Limit = limit - result.Count;
            var page = await dynamo.ScanAsync(request, cancellation);
            result.AddRange((page.Items ?? []).Select(Row));
            request.ExclusiveStartKey = page.LastEvaluatedKey;
            if (page.LastEvaluatedKey is not { Count: > 0 }) break;
        }
        if (IsPaid)
        {
            marker["cursor"] = request.ExclusiveStartKey is { Count: > 0 } next ? new AttributeValue { M = next } : new AttributeValue { NULL = true };
            await dynamo.PutItemAsync(table, marker, cancellation);
        }
        return result.Take(limit).ToArray();
    }

    public static bool Active(string value) => value is "starting" or "running" or "cancelling";
    public static bool Terminal(string value) => value is "succeeded" or "succeeded_with_review" or "failed" or "cancelled" or "expired";

    private void AddSettlement(JsonObject job, List<TransactWriteItem> actions, Update update, bool charge)
    {
        if (!IsPaid || job["paid_reservation"] is not JsonObject reservation) return;
        update.UpdateExpression += ", paid_settled=:paid_true";
        update.ConditionExpression += " AND paid_settled=:paid_false";
        update.ExpressionAttributeValues[":paid_true"] = new AttributeValue { BOOL = true };
        update.ExpressionAttributeValues[":paid_false"] = new AttributeValue { BOOL = false };
        var counters = reservation["release_keys"]!.AsArray().Select(value => value!.GetValue<string>());
        if (!charge) counters = counters.Append(reservation.Text("quota_key"));
        actions.AddRange(counters.Select(counter => Counter(usage!, Attributes(new JsonObject { ["counter_id"] = counter }), "value")));
        if (charge) actions.Add(new TransactWriteItem { ConditionCheck = new ConditionCheck
        {
            TableName = accounts!, Key = Attributes(new JsonObject { ["user_id"] = job.Text("owner_user_id") }),
            ConditionExpression = "#s=:active", ExpressionAttributeNames = new() { ["#s"] = "state" },
            ExpressionAttributeValues = Attributes(new JsonObject { [":active"] = "active" }),
        } });
    }

    private Update RevisionUpdate(JsonObject job, JsonObject writes, string extraCondition = "", JsonObject? conditionValues = null)
    {
        var names = new Dictionary<string, string> { ["#state"] = "status" };
        var values = conditionValues ?? new JsonObject();
        values[":current"] = job.Text("status");
        values[":revision"] = job.Number("revision");
        var set = new List<string>();
        foreach (var (name, value) in writes)
        {
            names[$"#f{set.Count}"] = name;
            values[$":v{set.Count}"] = value?.DeepClone();
            set.Add($"#f{set.Count}=:v{set.Count}");
        }
        return new Update
        {
            TableName = table, Key = JobKey(job.Text("job_id")), UpdateExpression = "SET " + string.Join(", ", set),
            ConditionExpression = "#state=:current AND revision=:revision" + extraCondition,
            ExpressionAttributeNames = names, ExpressionAttributeValues = Attributes(values),
        };
    }

    private async Task<JsonObject> Commit(JsonObject job, List<TransactWriteItem> actions, CancellationToken cancellation)
    {
        await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = actions }, cancellation);
        return await Get(job.Text("job_id"), cancellation) ?? throw new InvalidDataException("Missing alignment job");
    }

    private async Task<JsonObject?> GetItem(string name, DynamoItem key, CancellationToken cancellation)
    {
        var result = await dynamo.GetItemAsync(new GetItemRequest { TableName = name, Key = key, ConsistentRead = true }, cancellation);
        return result.Item is { Count: > 0 } item ? Row(item) : null;
    }

    private static TransactWriteItem Counter(string table, DynamoItem key, string field) => new()
    {
        Update = new Update
        {
            TableName = table, Key = key, UpdateExpression = "ADD #counter :minus", ConditionExpression = "#counter>:zero",
            ExpressionAttributeNames = new() { ["#counter"] = field },
            ExpressionAttributeValues = Attributes(new JsonObject { [":minus"] = -1, [":zero"] = 0 }),
        },
    };

    private static DynamoItem JobKey(string id) => Key($"JOB#{id}", "METADATA");
    private static DynamoItem Key(string pk, string sk) => Attributes(new JsonObject { ["pk"] = pk, ["sk"] = sk });
}
