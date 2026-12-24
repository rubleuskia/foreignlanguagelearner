using System.Text.Json;
using Amazon;
using Amazon.Runtime;
using Amazon.SQS;
using Amazon.SQS.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class BookCapacityTests
{
    private const long Now = 1_800_000_000;
    private static readonly CapacityFleet Zero = new(0, 0, 0, 0);
    private static readonly CapacityFleet One = new(1, 1, 0, 0);
    private static readonly CapacityControl Initial = CapacityControl.Initial;

    [Fact]
    public void EmptyQueueStaysAtZero()
    {
        var decision = BookCapacity.Decide(new(0, 0), Zero, Initial, Now, 1);
        Assert.Equal(0, decision.Target);
        Assert.False(decision.IdleCompute);
        Assert.False(decision.Starved);
    }

    [Fact]
    public void FirstRunnableJobWakesExactlyOneWorker()
    {
        var decision = BookCapacity.Decide(new(3, 0), Zero, Initial, Now, 1);
        Assert.Equal(1, decision.Target);
        Assert.Equal("runnable", decision.Reason);
    }

    [Fact]
    public void LiveLeaseKeepsTheWorkerEvenWhenPausedOrQueueIsEmpty()
    {
        var paused = Initial with { Paused = true, IdleChecks = 5, IdleSince = Now - 600 };
        var decision = BookCapacity.Decide(new(0, 1), One, paused, Now, 1);
        Assert.Equal(1, decision.Target);
        Assert.Equal(0, decision.Control.IdleChecks);
        Assert.False(decision.IdleCompute);
    }

    [Fact]
    public void IdleWorkerStopsOnlyAfterTwoReconciliationsAMinuteApart()
    {
        var first = BookCapacity.Decide(new(0, 0), One, Initial, Now, 1);
        Assert.Equal(1, first.Target);
        Assert.True(first.IdleCompute);
        var early = BookCapacity.Decide(new(0, 0), One, first.Control, Now + 10, 1);
        Assert.Equal(1, early.Target);
        var second = BookCapacity.Decide(new(0, 0), One, early.Control, Now + BookCapacity.IdleSeconds, 1);
        Assert.Equal(0, second.Target);
    }

    [Fact]
    public void NewJobDuringDebounceCancelsScaleIn()
    {
        var idle = BookCapacity.Decide(new(0, 0), One, Initial, Now, 1).Control;
        var busy = BookCapacity.Decide(new(1, 0), One, idle, Now + 30, 1);
        Assert.Equal(1, busy.Target);
        Assert.Equal(0, busy.Control.IdleChecks);
        var idleAgain = BookCapacity.Decide(new(0, 0), One, busy.Control, Now + 61, 1);
        Assert.Equal(1, idleAgain.Target);
    }

    [Fact]
    public void PauseHoldsQueuedWorkAndDrainsToZero()
    {
        var paused = Initial with { Paused = true };
        Assert.Equal(0, BookCapacity.Decide(new(2, 0), Zero, paused, Now, 1).Target);
        var first = BookCapacity.Decide(new(2, 0), One, paused, Now, 1);
        var second = BookCapacity.Decide(new(2, 0), One, first.Control, Now + 60, 1);
        Assert.Equal(0, second.Target);
        Assert.False(second.Starved);
    }

    [Fact]
    public void LaunchWithoutProgressIsBoundedAndThenBlocked()
    {
        var control = Initial;
        var now = Now;
        for (var launch = 1; launch <= BookCapacity.MaxFailedLaunches; launch++)
        {
            var wake = BookCapacity.Decide(new(1, 0), One, control, now, 1);
            Assert.Equal(1, wake.Target);
            var stuck = BookCapacity.Decide(new(1, 0), One, wake.Control, now + BookCapacity.StartupGraceSeconds, 1);
            Assert.Equal(0, stuck.Target);
            Assert.Equal(launch, stuck.Control.FailedLaunches);
            control = stuck.Control;
            now += BookCapacity.StartupGraceSeconds + 60;
        }
        var blocked = BookCapacity.Decide(new(1, 0), Zero, control, now, 1);
        Assert.Equal(0, blocked.Target);
        Assert.Equal("launch_blocked", blocked.Reason);
        Assert.True(blocked.Starved);
        var progress = BookCapacity.Decide(new(1, 1), One, control, now, 1);
        Assert.Equal(0, progress.Control.FailedLaunches);
    }

    [Fact]
    public void ForeignOneShotTaskSharesTheSingleWorkerLimit()
    {
        var decision = BookCapacity.Decide(new(1, 0), new(0, 0, 0, 1), Initial, Now, 1);
        Assert.Equal(0, decision.Target);
        Assert.Equal("shared_limit", decision.Reason);
    }

    [Theory]
    [InlineData(0, 0)]
    [InlineData(5, 0)]
    [InlineData(0, 3)]
    [InlineData(4, 2)]
    [InlineData(9, 7)]
    public void TargetIsNeverAboveTheLimit(int runnable, int leased)
    {
        var fleets = new[] { Zero, One, new CapacityFleet(1, 0, 1, 0), new CapacityFleet(1, 1, 0, 2), new CapacityFleet(5, 5, 0, 0) };
        foreach (var limit in new[] { 1, 5 })
        foreach (var fleet in fleets)
            Assert.InRange(BookCapacity.Decide(new(runnable, leased), fleet, Initial, Now, limit).Target, 0, limit);
    }

    [Fact]
    public void RunnableJobsWakeOneWorkerEachUpToTheLimit()
    {
        Assert.Equal(2, BookCapacity.Decide(new(2, 0), Zero, Initial, Now, 5).Target);
        Assert.Equal(5, BookCapacity.Decide(new(7, 0), Zero, Initial, Now, 5).Target);
        // Leased jobs keep their tasks and waiting work fills the free slots.
        Assert.Equal(3, BookCapacity.Decide(new(1, 2), new(2, 2, 0, 0), Initial, Now, 5).Target);
        Assert.Equal(5, BookCapacity.Decide(new(3, 2), new(2, 2, 0, 0), Initial, Now, 5).Target);
    }

    [Fact]
    public void AllSlotsBusyKeepsTheLeasesWithoutCountingStarvation()
    {
        var waiting = Initial with { StarvedSince = Now - 600, FailedLaunches = 2 };
        var decision = BookCapacity.Decide(new(4, 5, Now - 3000), new(5, 5, 0, 0), waiting, Now, 5);
        Assert.Equal(5, decision.Target);
        Assert.Equal("all_busy", decision.Reason);
        Assert.False(decision.Starved);
        Assert.Equal((0L, 0), (decision.Control.StarvedSince, decision.Control.FailedLaunches));
    }

    [Fact]
    public void FinishedJobsScaleInToTheLeasesAtOnce()
    {
        var decision = BookCapacity.Decide(new(0, 2), new(5, 5, 0, 0), Initial, Now, 5);
        Assert.Equal(2, decision.Target);
        Assert.Equal("active_lease", decision.Reason);
    }

    [Fact]
    public void ForeignTasksTakeSlotsOfTheLimit()
    {
        Assert.Equal(3, BookCapacity.Decide(new(5, 0), new(0, 0, 0, 2), Initial, Now, 5).Target);
        Assert.Equal("shared_limit", BookCapacity.Decide(new(5, 0), new(0, 0, 0, 5), Initial, Now, 5).Reason);
    }

    [Fact]
    public void ExtraLaunchesThatTakeNoWorkFailWhileOtherJobsRun()
    {
        // One job runs, claimed long ago; two more wait for tasks that never take them.
        var wake = BookCapacity.Decide(new(2, 1, Now - 5000), One, Initial, Now, 5);
        Assert.Equal((3, "runnable"), (wake.Target, wake.Reason));
        var stuck = BookCapacity.Decide(new(2, 1, Now - 5000), new(3, 1, 2, 0), wake.Control, Now + BookCapacity.StartupGraceSeconds, 5);
        Assert.Equal((1, "launch_without_progress", 1), (stuck.Target, stuck.Reason, stuck.Control.FailedLaunches));
        // A claim since the window opened is progress: the count resets and the free slots are filled again.
        var claimed = BookCapacity.Decide(new(1, 2, Now + BookCapacity.StartupGraceSeconds + 30), new(1, 1, 0, 0), stuck.Control,
            Now + BookCapacity.StartupGraceSeconds + 60, 5);
        Assert.Equal((3, "runnable", 0), (claimed.Target, claimed.Reason, claimed.Control.FailedLaunches));
    }

    [Fact]
    public void BlockedLaunchesKeepRunningLeasesUntilAWorkerClaimsAgain()
    {
        var blocked = Initial with { FailedLaunches = BookCapacity.MaxFailedLaunches, StarvedSince = Now - 100 };
        var held = BookCapacity.Decide(new(2, 1, Now - 5000), One, blocked, Now, 5);
        Assert.Equal((1, "launch_blocked", true), (held.Target, held.Reason, held.Starved));
        var resumed = BookCapacity.Decide(new(2, 1, Now - 10), One, held.Control, Now + 60, 5);
        Assert.Equal((3, "runnable", 0), (resumed.Target, resumed.Reason, resumed.Control.FailedLaunches));
    }

    [Fact]
    public void MetricsCarryTasksIdleAndStarvationEveryReconciliation()
    {
        var decision = BookCapacity.Decide(new(0, 0), One, Initial, Now, 1);
        var data = BookCapacityController.Data(One, decision).ToDictionary(datum => datum.MetricName, datum => datum.Value);
        Assert.Equal(new Dictionary<string, double?> { ["WorkerTasks"] = 1, ["IdleCompute"] = 1, ["StarvedDemand"] = 0 }, data);
    }

    [Fact]
    public void QueueIsSweptOnlyWhileNoWorkerExistsAndNoJobIsOwedCompute()
    {
        var idle = BookCapacity.Decide(new(0, 0), Zero, Initial, Now, 1);
        Assert.True(BookQueueSweep.Due(new(0, 0), Zero, idle));
        // A paused controller with queued work keeps the pointers for the worker that resumes them.
        var paused = BookCapacity.Decide(new(1, 0), Zero, Initial with { Paused = true }, Now, 1);
        Assert.False(BookQueueSweep.Due(new(1, 0), Zero, paused));
        Assert.False(BookQueueSweep.Due(new(1, 0), Zero, BookCapacity.Decide(new(1, 0), Zero, Initial, Now, 1)));
        // A task that is still stopping may be polling: it drains terminal pointers itself.
        var stopping = new CapacityFleet(0, 1, 0, 0);
        Assert.False(BookQueueSweep.Due(new(0, 0), stopping, BookCapacity.Decide(new(0, 0), stopping, Initial, Now, 1)));
        var foreign = new CapacityFleet(0, 0, 0, 1);
        Assert.False(BookQueueSweep.Due(new(0, 0), foreign, BookCapacity.Decide(new(0, 0), foreign, Initial, Now, 1)));
    }

    [LocalDynamoFact]
    public async Task IdleSweepDeletesPointersToTerminalJobsAndReleasesEveryOtherMessage()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("books", "owner", "job_id", recovery: true);
        var repository = new BookRepository(local.Client, table, TimeProvider.System);
        var input = JsonSerializer.SerializeToElement(new { title = "Book", language = "pl", size_bytes = 1, sha256 = new string('a', 64) });
        async Task<BookJob> Queued(string key)
        {
            var row = await repository.Create(BookRepository.Owner, key, input, null, default);
            return await repository.Queue(await repository.MarkUploaded(row, "v", default), false, default);
        }
        var claimed = await repository.Claim(await Queued("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0b01"), default);
        var done = await repository.Succeed(claimed!, new BookArtifact(), review: true, 60, default);
        var failed = await repository.Fail((await repository.Claim(await Queued("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0b02"), default))!, "INVALID_TEXT", default);
        var waiting = await Queued("6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0b03");
        var queue = new Messages(
            Pointer(done.JobId), Pointer(failed.JobId), Pointer(waiting.JobId), Pointer(new string('f', 64)), "not json",
            """{"owner":"someone","job_id":"x"}""", Pointer(new string('f', 64)).Replace("\"system\"", "\"user-deleted\"", StringComparison.Ordinal));

        var drained = await BookQueueSweep.Drain(queue, "queue", repository, default);

        // The last pointer is to a job of a deleted account.
        Assert.Equal(3, drained);
        Assert.Equal(["m0", "m1", "m6"], queue.Deleted);
        Assert.Equal(["m2", "m3", "m4", "m5"], queue.Released);
        Assert.Equal(BookQueueSweep.Batch, queue.Requested?.MaxNumberOfMessages);
        Assert.Equal(0, queue.Requested?.WaitTimeSeconds);
    }

    private static string Pointer(string id) => BookJson.Serialize(new BookQueueMessage
    {
        Owner = BookRepository.Owner, JobId = id, Bucket = "bucket", Key = BookRepository.InputKey(BookRepository.Owner, id), Kind = "upload",
    });

    private sealed class Messages(params string[] bodies) : AmazonSQSClient(new BasicAWSCredentials("test", "test"), RegionEndpoint.EUNorth1)
    {
        public ReceiveMessageRequest? Requested { get; private set; }
        public List<string> Deleted { get; } = [];
        public List<string> Released { get; } = [];

        public override Task<ReceiveMessageResponse> ReceiveMessageAsync(ReceiveMessageRequest request, CancellationToken cancellationToken = default)
        {
            Requested = request;
            return Task.FromResult(new ReceiveMessageResponse
            {
                Messages = bodies.Select((body, index) => new Message { Body = body, ReceiptHandle = $"m{index}" }).ToList(),
            });
        }

        public override Task<DeleteMessageResponse> DeleteMessageAsync(string queueUrl, string receiptHandle, CancellationToken cancellationToken = default)
        {
            Deleted.Add(receiptHandle);
            return Task.FromResult(new DeleteMessageResponse());
        }

        public override Task<ChangeMessageVisibilityResponse> ChangeMessageVisibilityAsync(ChangeMessageVisibilityRequest request,
            CancellationToken cancellationToken = default)
        {
            Assert.Equal(0, request.VisibilityTimeout);
            Released.Add(request.ReceiptHandle);
            return Task.FromResult(new ChangeMessageVisibilityResponse());
        }
    }
}
