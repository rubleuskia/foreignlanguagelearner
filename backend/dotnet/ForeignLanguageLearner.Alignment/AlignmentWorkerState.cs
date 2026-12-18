using System.Text.Json.Nodes;
using Amazon.DynamoDBv2.Model;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment;

internal sealed partial class AlignmentRepository
{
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
                ExpressionAttributeValues = Attributes(new JsonObject
                {
                    [":running"] = "running", [":starting"] = "starting", [":task"] = task, [":now"] = now, [":one"] = 1,
                }),
            }, cancellation);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    public Task Stage(string id, string stage, long now, CancellationToken cancellation) =>
        WorkerUpdate(id, "SET result_stage=:stage, updated_at=:now",
            new JsonObject { [":stage"] = stage, [":now"] = now }, cancellation);

    public Task RecordOutput(string id, string key, string version, bool success, long now, CancellationToken cancellation)
    {
        var name = success ? "manifest" : "worker_outcome";
        return WorkerUpdate(id, $"SET {name}_key=:key, {name}_version_id=:version, updated_at=:now",
            new JsonObject { [":key"] = key, [":version"] = version, [":now"] = now }, cancellation);
    }

    private Task WorkerUpdate(string id, string update, JsonObject values, CancellationToken cancellation)
    {
        values[":running"] = "running";
        return dynamo.UpdateItemAsync(new UpdateItemRequest
        {
            TableName = table, Key = JobKey(id), UpdateExpression = update, ConditionExpression = "#s=:running",
            ExpressionAttributeNames = new() { ["#s"] = "status" }, ExpressionAttributeValues = Attributes(values),
        }, cancellation);
    }
}
