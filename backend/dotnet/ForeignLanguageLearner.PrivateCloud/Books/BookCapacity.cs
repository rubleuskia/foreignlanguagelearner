using System.Text.Json.Nodes;
using Amazon.CloudWatch;
using Amazon.CloudWatch.Model;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.ECS;
using Amazon.ECS.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>Durable work the book worker still owes: jobs it may claim now and jobs it holds under a live lease.</summary>
internal sealed record CapacityDemand(int Runnable, int Leased);

/// <summary>Live ECS state of the worker cluster. Foreign tasks are one-shot alignment tasks that share the single-worker limit.</summary>
internal sealed record CapacityFleet(int Desired, int Running, int Pending, int Foreign)
{
    public int Tasks => Running + Pending + Foreign;
}

/// <summary>Persistent controller state. It lives in the jobs table under the control owner so every decision survives cold starts.</summary>
internal sealed record CapacityControl(bool Paused, long IdleSince, int IdleChecks, long StarvedSince, int FailedLaunches, long Revision)
{
    public static readonly CapacityControl Initial = new(false, 0, 0, 0, 0, 0);
}

internal sealed record CapacityDecision(int Target, CapacityControl Control, string Reason, bool IdleCompute, bool Starved);

/// <summary>
/// Scale-to-zero policy for the book worker. The worker service only ever runs zero or one task: one while durable work exists,
/// zero after two consecutive idle reconciliations. A live lease always keeps the task, whatever else is true.
/// </summary>
internal static class BookCapacity
{
    public const int IdleChecks = 2;
    public const long IdleSeconds = 60;
    public const long StartupGraceSeconds = 900;
    public const int MaxFailedLaunches = 3;

    public static CapacityDecision Decide(CapacityDemand demand, CapacityFleet fleet, CapacityControl control, long now)
    {
        if (demand.Leased > 0)
            return new(1, control with { IdleSince = 0, IdleChecks = 0, StarvedSince = 0, FailedLaunches = 0 }, "active_lease", false, false);

        var admissible = demand.Runnable > 0 && !control.Paused;
        if (admissible && control.FailedLaunches >= MaxFailedLaunches)
            return Idle(control, fleet, now, "launch_blocked", starved: true);
        if (admissible && fleet.Foreign > 0)
            return Idle(control, fleet, now, "shared_limit", starved: false);
        if (admissible)
        {
            var since = control.StarvedSince == 0 ? now : control.StarvedSince;
            if (now - since >= StartupGraceSeconds)
                return new(0, control with { IdleSince = 0, IdleChecks = 0, StarvedSince = 0, FailedLaunches = control.FailedLaunches + 1 },
                    "launch_without_progress", fleet.Tasks > 0, true);
            return new(1, control with { IdleSince = 0, IdleChecks = 0, StarvedSince = since }, "runnable", false, now - since >= 60);
        }
        var reset = demand.Runnable == 0 ? control with { FailedLaunches = 0 } : control;
        return Idle(reset, fleet, now, control.Paused ? "paused" : "idle", starved: false);
    }

    private static CapacityDecision Idle(CapacityControl control, CapacityFleet fleet, long now, string reason, bool starved)
    {
        var since = control.IdleSince == 0 ? now : control.IdleSince;
        var checks = control.IdleChecks + 1;
        var next = control with { IdleSince = since, IdleChecks = checks, StarvedSince = 0 };
        var settled = checks >= IdleChecks && now - since >= IdleSeconds;
        var target = fleet.Desired == 0 || settled ? 0 : 1;
        return new(target, next, reason, fleet.Tasks > 0, starved);
    }
}

/// <summary>AWS side of the controller: one serialized reconciliation against DynamoDB and the ECS service.</summary>
internal sealed class BookCapacityController(IAmazonDynamoDB dynamo, IAmazonECS ecs, IAmazonCloudWatch metrics, string table, string cluster,
    string service, TimeProvider clock)
{
    public const string MetricNamespace = "FLL/BookWorker";

    public const string ControlOwner = "control";
    public const string ControlId = "book-worker";

    public async Task<JsonObject> Reconcile(CancellationToken cancellation)
    {
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var repository = new BookRepository(dynamo, table, clock);
        var (control, exists) = await Load(dynamo, table, cancellation);
        var demand = await Demand(repository, now, cancellation);
        var fleet = await Fleet(cancellation);
        var decision = BookCapacity.Decide(demand, fleet, control, now);
        if (!await Save(decision, exists, now, cancellation))
        {
            await Publish(fleet, decision, cancellation);
            return Report(demand, fleet, decision, applied: false, "control_changed");
        }
        if (decision.Target != fleet.Desired)
            await ecs.UpdateServiceAsync(new UpdateServiceRequest { Cluster = cluster, Service = service, DesiredCount = decision.Target }, cancellation);
        await Publish(fleet, decision, cancellation);
        return Report(demand, fleet, decision, applied: true, decision.Reason);
    }

    /// <summary>
    /// Alarm inputs, published directly: Lambda prefixes text log lines with a timestamp and request ID, so JSON metric filters on
    /// the controller's log never match. WorkerTasks also serves as the heartbeat (one sample per reconciliation).
    /// </summary>
    private System.Threading.Tasks.Task Publish(CapacityFleet fleet, CapacityDecision decision, CancellationToken cancellation) =>
        metrics.PutMetricDataAsync(new PutMetricDataRequest { Namespace = MetricNamespace, MetricData = Data(fleet, decision) },
            cancellation);

    internal static List<MetricDatum> Data(CapacityFleet fleet, CapacityDecision decision) =>
    [
        Datum("WorkerTasks", fleet.Tasks), Datum("IdleCompute", decision.IdleCompute ? 1 : 0), Datum("StarvedDemand", decision.Starved ? 1 : 0),
    ];

    private static MetricDatum Datum(string name, double value) => new() { MetricName = name, Value = value, Unit = StandardUnit.Count };

    internal static async Task<CapacityDemand> Demand(BookRepository repository, long now, CancellationToken cancellation)
    {
        int runnable = 0, leased = 0;
        await foreach (var indexed in repository.Active(cancellation))
        {
            // The Recovery index is eventually consistent: confirm every candidate with a strongly consistent read.
            var row = await repository.Find(indexed.Text("job_id"), cancellation);
            if (row is null || row["dispatch_state"]?.ToString() != "active") continue;
            if (row["lease_until"] is not null && row.Number("lease_until") > now) leased++;
            else if (row.Number("attempts") >= BookRepository.MaxAttempts) await repository.Exhaust(row, cancellation);
            else runnable++;
        }
        return new(runnable, leased);
    }

    private async Task<CapacityFleet> Fleet(CancellationToken cancellation)
    {
        var described = await ecs.DescribeServicesAsync(new DescribeServicesRequest { Cluster = cluster, Services = [service] }, cancellation);
        var current = described.Services?.SingleOrDefault() ?? throw new InvalidOperationException("Book worker service is missing");
        var own = await Count(new ListTasksRequest { Cluster = cluster, ServiceName = service, DesiredStatus = DesiredStatus.RUNNING }, cancellation);
        var all = await Count(new ListTasksRequest { Cluster = cluster, DesiredStatus = DesiredStatus.RUNNING }, cancellation);
        var running = current.RunningCount ?? 0;
        var pending = current.PendingCount ?? 0;
        return new(current.DesiredCount ?? 0, running, pending, Math.Max(0, all - Math.Max(own, running + pending)));
    }

    private async Task<int> Count(ListTasksRequest request, CancellationToken cancellation)
    {
        var count = 0;
        do
        {
            var page = await ecs.ListTasksAsync(request, cancellation);
            count += page.TaskArns?.Count ?? 0;
            request.NextToken = page.NextToken;
        } while (!string.IsNullOrEmpty(request.NextToken));
        return count;
    }

    internal static async Task<(CapacityControl Control, bool Exists)> Load(IAmazonDynamoDB dynamo, string table, CancellationToken cancellation)
    {
        var response = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key() }, cancellation);
        if (response.Item is not { Count: > 0 } item) return (CapacityControl.Initial, false);
        var row = Row(item);
        // An operator pause may create the item before the controller's first run, so every controller field is optional.
        long Optional(string field) => row[field] is null ? 0 : row.Number(field);
        return (new CapacityControl(row["paused"]?.GetValue<bool>() == true, Optional("idle_since"), (int)Optional("idle_checks"),
            Optional("starved_since"), (int)Optional("failed_launches"), Optional("revision")), true);
    }

    private async Task<bool> Save(CapacityDecision decision, bool exists, long now, CancellationToken cancellation)
    {
        var next = decision.Control;
        var values = new JsonObject
        {
            [":idle_since"] = next.IdleSince, [":idle_checks"] = next.IdleChecks, [":starved_since"] = next.StarvedSince,
            [":failed"] = next.FailedLaunches, [":target"] = decision.Target, [":reason"] = decision.Reason, [":now"] = now,
            [":next"] = next.Revision + 1, [":paused"] = next.Paused,
        };
        string condition;
        if (exists)
        {
            condition = "revision=:revision";
            values[":revision"] = next.Revision;
        }
        else condition = "attribute_not_exists(job_id)";
        try
        {
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = Key(), ConditionExpression = condition,
                UpdateExpression = "SET idle_since=:idle_since, idle_checks=:idle_checks, starved_since=:starved_since, failed_launches=:failed, " +
                    "target=:target, reason=:reason, decided_at=:now, revision=:next, paused=if_not_exists(paused, :paused)",
                ExpressionAttributeValues = Attributes(values),
            }, cancellation);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    internal static Dictionary<string, AttributeValue> Key() => Attributes(new JsonObject { ["owner"] = ControlOwner, ["job_id"] = ControlId });

    private static JsonObject Report(CapacityDemand demand, CapacityFleet fleet, CapacityDecision decision, bool applied, string reason) => new()
    {
        // One JSON line per reconciliation; CloudWatch metric filters on the controller log group turn these fields into metrics.
        ["event"] = "book_capacity", ["reason"] = reason, ["applied"] = applied, ["paused"] = decision.Control.Paused,
        ["failed_launches"] = decision.Control.FailedLaunches, ["desired"] = applied ? decision.Target : fleet.Desired,
        ["tasks"] = fleet.Tasks, ["runnable"] = demand.Runnable, ["leased"] = demand.Leased,
        ["idle_compute"] = decision.IdleCompute ? 1 : 0, ["starved"] = decision.Starved ? 1 : 0,
    };
}
