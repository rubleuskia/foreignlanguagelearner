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
        var decision = BookCapacity.Decide(new(0, 0), Zero, Initial, Now);
        Assert.Equal(0, decision.Target);
        Assert.False(decision.IdleCompute);
        Assert.False(decision.Starved);
    }

    [Fact]
    public void FirstRunnableJobWakesExactlyOneWorker()
    {
        var decision = BookCapacity.Decide(new(3, 0), Zero, Initial, Now);
        Assert.Equal(1, decision.Target);
        Assert.Equal("runnable", decision.Reason);
    }

    [Fact]
    public void LiveLeaseKeepsTheWorkerEvenWhenPausedOrQueueIsEmpty()
    {
        var paused = Initial with { Paused = true, IdleChecks = 5, IdleSince = Now - 600 };
        var decision = BookCapacity.Decide(new(0, 1), One, paused, Now);
        Assert.Equal(1, decision.Target);
        Assert.Equal(0, decision.Control.IdleChecks);
        Assert.False(decision.IdleCompute);
    }

    [Fact]
    public void IdleWorkerStopsOnlyAfterTwoReconciliationsAMinuteApart()
    {
        var first = BookCapacity.Decide(new(0, 0), One, Initial, Now);
        Assert.Equal(1, first.Target);
        Assert.True(first.IdleCompute);
        var early = BookCapacity.Decide(new(0, 0), One, first.Control, Now + 10);
        Assert.Equal(1, early.Target);
        var second = BookCapacity.Decide(new(0, 0), One, early.Control, Now + BookCapacity.IdleSeconds);
        Assert.Equal(0, second.Target);
    }

    [Fact]
    public void NewJobDuringDebounceCancelsScaleIn()
    {
        var idle = BookCapacity.Decide(new(0, 0), One, Initial, Now).Control;
        var busy = BookCapacity.Decide(new(1, 0), One, idle, Now + 30);
        Assert.Equal(1, busy.Target);
        Assert.Equal(0, busy.Control.IdleChecks);
        var idleAgain = BookCapacity.Decide(new(0, 0), One, busy.Control, Now + 61);
        Assert.Equal(1, idleAgain.Target);
    }

    [Fact]
    public void PauseHoldsQueuedWorkAndDrainsToZero()
    {
        var paused = Initial with { Paused = true };
        Assert.Equal(0, BookCapacity.Decide(new(2, 0), Zero, paused, Now).Target);
        var first = BookCapacity.Decide(new(2, 0), One, paused, Now);
        var second = BookCapacity.Decide(new(2, 0), One, first.Control, Now + 60);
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
            var wake = BookCapacity.Decide(new(1, 0), One, control, now);
            Assert.Equal(1, wake.Target);
            var stuck = BookCapacity.Decide(new(1, 0), One, wake.Control, now + BookCapacity.StartupGraceSeconds);
            Assert.Equal(0, stuck.Target);
            Assert.Equal(launch, stuck.Control.FailedLaunches);
            control = stuck.Control;
            now += BookCapacity.StartupGraceSeconds + 60;
        }
        var blocked = BookCapacity.Decide(new(1, 0), Zero, control, now);
        Assert.Equal(0, blocked.Target);
        Assert.Equal("launch_blocked", blocked.Reason);
        Assert.True(blocked.Starved);
        var progress = BookCapacity.Decide(new(1, 1), One, control, now);
        Assert.Equal(0, progress.Control.FailedLaunches);
    }

    [Fact]
    public void ForeignOneShotTaskSharesTheSingleWorkerLimit()
    {
        var decision = BookCapacity.Decide(new(1, 0), new(0, 0, 0, 1), Initial, Now);
        Assert.Equal(0, decision.Target);
        Assert.Equal("shared_limit", decision.Reason);
    }

    [Theory]
    [InlineData(0, 0)]
    [InlineData(5, 0)]
    [InlineData(0, 3)]
    [InlineData(4, 2)]
    public void TargetIsNeverAboveOne(int runnable, int leased)
    {
        var fleets = new[] { Zero, One, new CapacityFleet(1, 0, 1, 0), new CapacityFleet(1, 1, 0, 2) };
        foreach (var fleet in fleets)
            Assert.InRange(BookCapacity.Decide(new(runnable, leased), fleet, Initial, Now).Target, 0, 1);
    }

    [Fact]
    public void MetricsCarryTasksIdleAndStarvationEveryReconciliation()
    {
        var decision = BookCapacity.Decide(new(0, 0), One, Initial, Now);
        var data = BookCapacityController.Data(One, decision).ToDictionary(datum => datum.MetricName, datum => datum.Value);
        Assert.Equal(new Dictionary<string, double?> { ["WorkerTasks"] = 1, ["IdleCompute"] = 1, ["StarvedDemand"] = 0 }, data);
    }

    [Fact]
    public void QueueIsSweptOnlyWhileNoWorkerExistsAndNoJobIsOwedCompute()
    {
        var idle = BookCapacity.Decide(new(0, 0), Zero, Initial, Now);
        Assert.True(BookQueueSweep.Due(new(0, 0), Zero, idle));
        // A paused controller with queued work keeps the pointers for the worker that resumes them.
        var paused = BookCapacity.Decide(new(1, 0), Zero, Initial with { Paused = true }, Now);
        Assert.False(BookQueueSweep.Due(new(1, 0), Zero, paused));
        Assert.False(BookQueueSweep.Due(new(1, 0), Zero, BookCapacity.Decide(new(1, 0), Zero, Initial, Now)));
        // A task that is still stopping may be polling: it drains terminal pointers itself.
        var stopping = new CapacityFleet(0, 1, 0, 0);
        Assert.False(BookQueueSweep.Due(new(0, 0), stopping, BookCapacity.Decide(new(0, 0), stopping, Initial, Now)));
        var foreign = new CapacityFleet(0, 0, 0, 1);
        Assert.False(BookQueueSweep.Due(new(0, 0), foreign, BookCapacity.Decide(new(0, 0), foreign, Initial, Now)));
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
            """{"owner":"someone","job_id":"x"}""");

        var drained = await BookQueueSweep.Drain(queue, "queue", repository, default);

        Assert.Equal(2, drained);
        Assert.Equal(["m0", "m1"], queue.Deleted);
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
