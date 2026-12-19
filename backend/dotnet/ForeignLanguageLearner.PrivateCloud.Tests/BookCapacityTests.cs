using ForeignLanguageLearner.Books;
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
}
