using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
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

    /// <summary>Atomically inserts the job, its idempotency record and capability binding, and takes the admission counters.</summary>
    public async Task Create(AlignmentJob job, string key, string digest, long now, CancellationToken cancellation)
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
        try { await dynamo.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = actions }, cancellation); }
        catch (TransactionCanceledException)
        {
            if (await Read<TokenBinding>(table, TokenKey(hash), cancellation) is not null)
                throw AlignmentRequest.Conflict("TOKEN_ALREADY_USED", "A job capability may authorize only one job.");
            if (await Count(day, cancellation) >= DailyJobLimit) throw Rate("DAILY_JOB_LIMIT", "Daily job limit reached.", AlignmentRequest.UntilTomorrow(now));
            if (await Count(Counters.Uploads, cancellation) >= UploadLimit) throw Rate("UPLOAD_CAPACITY", "Upload capacity is full.", 60);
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
    public async Task<AlignmentJob> Start(AlignmentJob job, string canonical, string workflow, long now, CancellationToken cancellation)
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
