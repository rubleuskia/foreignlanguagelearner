using Amazon.DynamoDBv2.Model;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Alignment;

internal sealed partial class AlignmentRepository
{
    /// <summary>Claims a <c>starting</c> job for exactly one worker task; returns false when another task already claimed it.</summary>
    public async Task<bool> ClaimWorker(string id, string task, long now, CancellationToken cancellation)
    {
        try
        {
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = JobKey(id),
                UpdateExpression = "SET #s=:running, task_arn=:task, worker_claimed_at=:now, updated_at=:now ADD revision :one",
                ConditionExpression = "#s=:starting AND attribute_not_exists(worker_claimed_at)",
                ExpressionAttributeNames = new() { ["#s"] = "status" },
                ExpressionAttributeValues = new()
                {
                    [":running"] = Status(JobStatus.Running), [":starting"] = Status(JobStatus.Starting), [":task"] = S(task), [":now"] = N(now),
                    [":one"] = N(1),
                },
            }, cancellation);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    public Task Stage(string id, WorkerStage stage, long now, CancellationToken cancellation) =>
        WorkerUpdate(id, "SET result_stage=:stage, updated_at=:now", new() { [":stage"] = Value(stage), [":now"] = N(now) }, cancellation);

    /// <summary>Records the worker's manifest (success) or outcome document (failure) pointer.</summary>
    public Task RecordOutput(string id, string key, string version, bool success, long now, CancellationToken cancellation)
    {
        var name = success ? "manifest" : "worker_outcome";
        return WorkerUpdate(id, $"SET {name}_key=:key, {name}_version_id=:version, updated_at=:now",
            new() { [":key"] = S(key), [":version"] = S(version), [":now"] = N(now) }, cancellation);
    }

    private Task WorkerUpdate(string id, string update, DynamoItem values, CancellationToken cancellation)
    {
        values[":running"] = Status(JobStatus.Running);
        return dynamo.UpdateItemAsync(new UpdateItemRequest
        {
            TableName = table, Key = JobKey(id), UpdateExpression = update, ConditionExpression = "#s=:running",
            ExpressionAttributeNames = new() { ["#s"] = "status" }, ExpressionAttributeValues = values,
        }, cancellation);
    }
}
