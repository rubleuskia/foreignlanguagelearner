using Amazon.CloudWatch;
using Amazon.CloudWatch.Model;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.ECS;
using Amazon.ECS.Model;
using Amazon.SQS;
using Amazon.SQS.Model;

namespace ForeignLanguageLearner.Books;

/// <summary>
/// Durable work the book workers still owe: jobs they may claim now, jobs held under a live lease, and when the newest of those
/// leases was taken (0 without one), which tells the controller that waiting work is still being picked up.
/// </summary>
internal sealed record CapacityDemand(int Runnable, int Leased, long LastClaim = 0);

/// <summary>Live ECS state of the worker cluster. Foreign tasks are one-shot alignment tasks that take slots of the same worker limit.</summary>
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
/// Scale-to-zero policy for the book workers. The service runs one task per live lease plus one per runnable job, together at most
/// <c>limit</c> tasks (<c>BOOK_WORKER_LIMIT</c>, CDK context <c>bookWorkerLimit</c>) less the foreign tasks in the cluster, and
/// zero after two consecutive idle reconciliations. A live lease keeps its task whatever else is true, up to the limit: after the
/// limit is lowered, leased tasks above it keep scale-in protection and stop only when their jobs end. The task that finished its
/// job is the one ECS stops on scale-in, because every busy task holds scale-in protection.
/// </summary>
internal static class BookCapacity
{
    public const int IdleChecks = 2;
    public const long IdleSeconds = 60;
    public const long StartupGraceSeconds = 900;
    public const int MaxFailedLaunches = 3;

    public static CapacityDecision Decide(CapacityDemand demand, CapacityFleet fleet, CapacityControl control, long now, int limit)
    {
        ArgumentOutOfRangeException.ThrowIfLessThan(limit, 1);
        var decision = Choose(demand, fleet, control, now, limit);
        return decision with { Target = Math.Min(decision.Target, limit) };
    }

    private static CapacityDecision Choose(CapacityDemand demand, CapacityFleet fleet, CapacityControl control, long now, int limit)
    {
        var slots = Math.Max(0, limit - fleet.Foreign);
        // Tasks wanted beyond the leased ones: one per runnable job while admission is open and a slot is free.
        var wanted = control.Paused ? 0 : Math.Min(demand.Runnable, Math.Max(0, slots - demand.Leased));
        if (wanted > 0)
        {
            // A claim since the starvation window opened is progress: waiting work is being picked up, launches are not failing.
            var progressed = control.StarvedSince != 0 && demand.LastClaim >= control.StarvedSince;
            var failed = progressed ? 0 : control.FailedLaunches;
            if (failed >= MaxFailedLaunches)
                return demand.Leased > 0
                    ? new(demand.Leased, control with { IdleSince = 0, IdleChecks = 0 }, "launch_blocked", false, true)
                    : Idle(control, fleet, now, "launch_blocked", starved: true);
            var since = control.StarvedSince == 0 || progressed ? now : control.StarvedSince;
            if (now - since >= StartupGraceSeconds)
                // Drop the tasks that never took work (the next reconciliation launches them again) and open a new window.
                return new(demand.Leased, control with { IdleSince = 0, IdleChecks = 0, StarvedSince = now, FailedLaunches = failed + 1 },
                    "launch_without_progress", fleet.Tasks > demand.Leased, true);
            return new(demand.Leased + wanted, control with { IdleSince = 0, IdleChecks = 0, StarvedSince = since, FailedLaunches = failed },
                "runnable", false, now - since >= 60);
        }
        if (demand.Leased > 0)
            return new(demand.Leased, control with { IdleSince = 0, IdleChecks = 0, StarvedSince = 0, FailedLaunches = 0 },
                demand.Runnable > 0 && !control.Paused ? "all_busy" : "active_lease", false, false);
        var admissible = demand.Runnable > 0 && !control.Paused;
        var reset = demand.Runnable == 0 ? control with { FailedLaunches = 0 } : control;
        return Idle(reset with { StarvedSince = 0 }, fleet, now, admissible ? "shared_limit" : control.Paused ? "paused" : "idle", starved: false);
    }

    /// <summary>No task is needed: keep at most one for the debounce, then stop it. The starvation window is kept for a blocked launch.</summary>
    private static CapacityDecision Idle(CapacityControl control, CapacityFleet fleet, long now, string reason, bool starved)
    {
        var since = control.IdleSince == 0 ? now : control.IdleSince;
        var checks = control.IdleChecks + 1;
        var next = control with { IdleSince = since, IdleChecks = checks };
        var settled = checks >= IdleChecks && now - since >= IdleSeconds;
        var target = fleet.Desired == 0 || settled ? 0 : 1;
        return new(target, next, reason, fleet.Tasks > 0, starved);
    }
}

/// <summary>
/// Stale queue pointers. Dispatch is at least once: a dispatch reservation lets only one of the stream outbox and the recovery replay
/// send a pointer, but recovery sends another once the reservation window passes, and SQS itself may deliver a message twice. So a
/// pointer can outlive its job. A running worker acknowledges a pointer to a terminal job, but a copy it never
/// polls (it finished paused, or scale-in came first) has nobody to read it: terminal jobs are not demand, so nothing wakes the
/// worker. With the worker down and no job owed compute, the controller deletes such pointers itself instead of starting Fargate.
/// </summary>
internal static class BookQueueSweep
{
    public const int Batch = 10;
    public const int VisibilitySeconds = 30;

    /// <summary>Sweep only while no worker exists or is wanted and no durable job is runnable or leased: then no task reads the queue.</summary>
    public static bool Due(CapacityDemand demand, CapacityFleet fleet, CapacityDecision decision) =>
        decision.Target == 0 && fleet.Tasks == 0 && demand is { Runnable: 0, Leased: 0 };

    /// <summary>
    /// Deletes pointers to terminal jobs and to jobs of deleted accounts, and releases every other message at once. A pointer to live work is left for the worker,
    /// and a malformed one keeps counting receives until the redrive policy moves it to the dead-letter queue.
    /// </summary>
    public static async Task<int> Drain(IAmazonSQS sqs, string queue, BookRepository repository, CancellationToken cancellation)
    {
        var received = await sqs.ReceiveMessageAsync(new ReceiveMessageRequest
        {
            QueueUrl = queue, MaxNumberOfMessages = Batch, WaitTimeSeconds = 0, VisibilityTimeout = VisibilitySeconds,
        }, cancellation);
        var drained = 0;
        foreach (var message in received.Messages ?? [])
        {
            if (await Terminal(repository, message.Body, cancellation))
            {
                await sqs.DeleteMessageAsync(queue, message.ReceiptHandle, cancellation);
                drained++;
            }
            else
                await sqs.ChangeMessageVisibilityAsync(new ChangeMessageVisibilityRequest
                {
                    QueueUrl = queue, ReceiptHandle = message.ReceiptHandle, VisibilityTimeout = 0,
                }, cancellation);
        }
        return drained;
    }

    private static async Task<bool> Terminal(BookRepository repository, string body, CancellationToken cancellation)
    {
        BookQueueMessage pointer;
        try { pointer = BookQueueMessage.Read(body); }
        catch (System.Text.Json.JsonException) { return false; }
        if (pointer.Owner is not { } owner || !BookRepository.IsOwner(owner) || pointer.JobId is not { } id || !BookRepository.IsHash(id)) return false;
        return BookRepository.IsSettled(owner, await repository.Find(owner, id, cancellation));
    }
}

/// <summary>AWS side of the controller: one serialized reconciliation against DynamoDB and the ECS service.</summary>
internal sealed class BookCapacityController(IAmazonDynamoDB dynamo, IAmazonECS ecs, IAmazonCloudWatch metrics, IAmazonSQS sqs, string table,
    string queue, string cluster, string service, int limit, TimeProvider clock)
{
    public const string MetricNamespace = "FLL/BookWorker";

    public async Task<CapacityReport> Reconcile(CancellationToken cancellation)
    {
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        var repository = new BookRepository(dynamo, table, clock);
        var (control, exists) = await repository.LoadControl(cancellation);
        var demand = await Demand(repository, now, cancellation);
        var fleet = await Fleet(cancellation);
        var decision = BookCapacity.Decide(demand, fleet, control, now, limit);
        if (!await repository.SaveControl(decision, exists, now, cancellation))
        {
            await Publish(fleet, decision, cancellation);
            return Report(demand, fleet, decision, applied: false, "control_changed", drained: 0);
        }
        if (decision.Target != fleet.Desired)
            await ecs.UpdateServiceAsync(new UpdateServiceRequest { Cluster = cluster, Service = service, DesiredCount = decision.Target }, cancellation);
        await Publish(fleet, decision, cancellation);
        var drained = BookQueueSweep.Due(demand, fleet, decision) ? await BookQueueSweep.Drain(sqs, queue, repository, cancellation) : 0;
        return Report(demand, fleet, decision, applied: true, decision.Reason, drained);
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
        long lastClaim = 0;
        await foreach (var indexed in repository.Active(cancellation))
        {
            // The Recovery index is eventually consistent: confirm every candidate with a strongly consistent read.
            var row = await repository.Find(indexed.Owner, indexed.JobId, cancellation);
            if (row is null || row.DispatchState != DispatchState.Active) continue;
            if (row.LeaseUntil > now)
            {
                leased++;
                lastClaim = Math.Max(lastClaim, row.ClaimedAt ?? 0);
            }
            else if (row.Attempts >= BookRepository.MaxAttempts) await repository.Exhaust(row, cancellation);
            else runnable++;
        }
        return new(runnable, leased, lastClaim);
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

    private CapacityReport Report(CapacityDemand demand, CapacityFleet fleet, CapacityDecision decision, bool applied, string reason,
        int drained) => new()
    {
        // One JSON line per reconciliation; CloudWatch metric filters on the controller log group turn these fields into metrics.
        Reason = reason, Applied = applied, Paused = decision.Control.Paused, FailedLaunches = decision.Control.FailedLaunches,
        Limit = limit, Desired = applied ? decision.Target : fleet.Desired, Tasks = fleet.Tasks, Runnable = demand.Runnable, Leased = demand.Leased,
        IdleCompute = decision.IdleCompute ? 1 : 0, Starved = decision.Starved ? 1 : 0, Drained = drained,
    };
}
