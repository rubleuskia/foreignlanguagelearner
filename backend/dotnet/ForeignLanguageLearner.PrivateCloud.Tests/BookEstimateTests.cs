using System.Text;
using ForeignLanguageLearner.Books;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class BookEstimateTests
{
    private const long Now = 1_800_000_000;

    [Fact]
    public void ProcessingFollowsTheMeasuredFit()
    {
        Assert.Equal(7 + 0.44 * 3600, BookEstimate.Processing(3600), 6);
        Assert.Equal(BookEstimate.Processing(3600), BookEstimate.Total(Job("a") with { AudioSeconds = 3600 }), 6);
    }

    [Fact]
    public void AudioLengthComesFromTheWorkerThenTheCatalogThenTheUploadSize()
    {
        var upload = Job("a") with { SizeBytes = 8_000_000 };
        Assert.Equal(1000, BookEstimate.AudioSeconds(upload));
        Assert.Equal(60, BookEstimate.AudioSeconds(upload with { AudioSeconds = 60 }));
        var catalog = Job("b") with { Kind = BookJobKind.CatalogImport, SourceBook = Book("1:00:00") };
        Assert.Equal(3600, BookEstimate.AudioSeconds(catalog));
        Assert.Equal(BookEstimate.RefreshSeconds, BookEstimate.Total(Job("c") with { Kind = BookJobKind.CatalogRefresh }));
    }

    [Theory]
    [InlineData("3:38:19", 13099)]
    [InlineData("45:12", 2712)]
    [InlineData("90", 90)]
    public void ProviderDurationsAreRead(string value, double seconds) => Assert.Equal(seconds, BookEstimate.Duration(value));

    [Theory]
    [InlineData("")]
    [InlineData("0:00")]
    [InlineData("1:2:3:4")]
    [InlineData("1h")]
    public void UnreadableDurationsAreIgnored(string value) => Assert.Null(BookEstimate.Duration(value));

    [Fact]
    public void AligningConvergesOnTheObservedPace()
    {
        var total = BookEstimate.Processing(10_000);
        var aligning = Running("a", BookJobStatus.Aligning, 60, aligningSince: Now - 1000) with { AudioSeconds = 10_000 };
        // Half the stage done in 1000 s: the observed pace says 1000 s more; the model says 0.9 × total / 2.
        var expected = 0.5 * 1000 + 0.5 * (total * 0.9 * 0.5) + total * 0.05;
        Assert.Equal(expected, BookEstimate.Remaining(aligning, Now), 3);
        // At the very start the model alone is used.
        var started = Running("b", BookJobStatus.Aligning, 35, aligningSince: Now - 5) with { AudioSeconds = 10_000 };
        Assert.Equal(total * 0.95, BookEstimate.Remaining(started, Now), 3);
        var packaging = Running("c", BookJobStatus.Publishing, 95) with { AudioSeconds = 10_000 };
        Assert.Equal(total * 0.05 / 3, BookEstimate.Remaining(packaging, Now), 3);
    }

    [Fact]
    public void PreparationNeverPromisesLessThanTheStagesAhead()
    {
        var total = BookEstimate.Processing(1000);
        var fresh = Running("a", BookJobStatus.Downloading, 10) with { AudioSeconds = 1000, ClaimedAt = Now - 10 };
        Assert.Equal(total - 10, BookEstimate.Remaining(fresh, Now), 3);
        var slow = fresh with { ClaimedAt = Now - 100_000 };
        Assert.Equal(total * 0.95, BookEstimate.Remaining(slow, Now), 3);
    }

    [Fact]
    public void OneWorkerQueuesEveryJobBehindTheRunningOne()
    {
        var running = Running("a", BookJobStatus.Aligning, 35, aligningSince: Now) with { AudioSeconds = 3600 };
        var first = Queued("b", Now - 50, 1800);
        var second = Queued("c", Now - 40, 600);
        var mine = Queued("d", Now - 30, 7200);
        var later = Queued("e", Now - 10, 7200);
        var estimate = BookEstimate.Queue(mine, [running, first, second, mine, later], 1, Now);
        Assert.Equal(3, estimate.Position);
        Assert.True(estimate.AllBusy);
        var expected = BookEstimate.Remaining(running, Now) + BookEstimate.Processing(1800) + BookEstimate.Processing(600) + BookEstimate.Processing(7200);
        Assert.Equal((long)Math.Ceiling(expected), estimate.RemainingSeconds);
    }

    [Fact]
    public void FreeSlotsStartTheJobAfterATaskStart()
    {
        var running = Running("a", BookJobStatus.Aligning, 35, aligningSince: Now) with { AudioSeconds = 3600 };
        var mine = Queued("d", Now - 30, 7200);
        var estimate = BookEstimate.Queue(mine, [running, mine], 5, Now);
        Assert.Equal((1, false), (estimate.Position, estimate.AllBusy));
        Assert.Equal((long)Math.Ceiling(BookEstimate.StartupSeconds + BookEstimate.Processing(7200)), estimate.RemainingSeconds);
        // Long jobs ahead take the four free slots; this one waits for the running book, not for them.
        var ahead = Enumerable.Range(0, 4).Select(index => Queued($"q{index}", Now - 100 + index, 36_000)).ToArray();
        var spread = BookEstimate.Queue(mine, [running, .. ahead, mine], 5, Now);
        Assert.Equal(5, spread.Position);
        Assert.Equal((long)Math.Ceiling(BookEstimate.Remaining(running, Now) + BookEstimate.Processing(7200)), spread.RemainingSeconds);
    }

    [Fact]
    public void RunningAndFinishedJobsHaveNoQueuePlace()
    {
        var running = Running("a", BookJobStatus.Validating, 90) with { AudioSeconds = 100 };
        var estimate = BookEstimate.Queue(running, [running], 5, Now);
        Assert.Equal((null, null), (estimate.Position, estimate.AllBusy));
        Assert.Equal((long)Math.Ceiling(BookEstimate.Remaining(running, Now)), estimate.RemainingSeconds);
        Assert.Same(BookQueueEstimate.None, BookEstimate.Queue(Job("b") with { Status = BookJobStatus.Succeeded }, [], 5, Now));
        Assert.Same(BookQueueEstimate.None, BookEstimate.Queue(Job("c") with { Status = BookJobStatus.Uploaded }, [], 5, Now));
    }

    [Fact]
    public void ViewsPublishTheEstimate()
    {
        var view = BookJobView.From(Job("a"), new BookQueueEstimate(2, true, 125));
        Assert.Equal("""{"job_id":"a","status":"queued","progress":5,"created_at":1,"updated_at":1,"attempts":0,"queue_position":2,"workers_busy":true,"remaining_seconds":125}""",
            BookJson.Serialize(view));
    }

    [Fact]
    public void EngineLogLinesMoveTheAligningStage()
    {
        var log = new AlignmentProgress();
        Assert.Equal(0, log.Done);
        Write(log, "Transcribing to locate matching passages before alignment.\nTranscribed win");
        Write(log, "dow 1/2\n100%|#####| 3/3 [00:01<00:00]\r");
        Assert.Equal(0.25, log.Done, 6);
        Write(log, "Transcribed window 2/2\nAligned passage 3/4\r\n");
        Assert.Equal(0.5 + 0.5 * 0.75, log.Done, 6);
        Write(log, "Aligned passage 1/4\nAligned passage 9/0\n");
        Assert.Equal(0.875, log.Done, 6);
        Assert.Equal(BookEstimate.AligningStart, BookEstimate.AligningProgress(0));
        Assert.Equal(BookEstimate.AligningEnd, BookEstimate.AligningProgress(1));
        Assert.Equal(78, BookEstimate.AligningProgress(0.875));
    }

    private static void Write(Stream stream, string text) => stream.Write(Encoding.UTF8.GetBytes(text));

    private static BookJob Job(string id) => new()
    {
        Owner = "system", JobId = id, Status = BookJobStatus.Queued, Progress = 5, Revision = 1, CreatedAt = 1, UpdatedAt = 1, Attempts = 0,
        History = [],
    };

    private static BookJob Queued(string id, long at, double audio) => Job(id) with
    {
        AudioSeconds = (long)audio, History = [new BookJobEvent(BookJobStatus.Queued, at)], DispatchState = DispatchState.Active,
    };

    private static BookJob Running(string id, BookJobStatus status, int progress, long? aligningSince = null) => Job(id) with
    {
        Status = status, Progress = progress, LeaseUntil = Now + 100, ClaimedAt = Now - 100,
        History = aligningSince is { } at ? [new BookJobEvent(BookJobStatus.Queued, 1), new BookJobEvent(BookJobStatus.Aligning, at)] : [],
    };

    private static CatalogBook Book(string duration) => new()
    {
        Id = "wl-x", Title = "X", Language = "pl", Author = "", Genres = [], Shelves = [], ChapterCount = 1, SourceUrl = "u", Excerpt = "",
        SourceVersion = "v", Duration = duration,
        Source = new CatalogSource { Slug = "x", Text = "t", TextFormat = "epub", Tracks = [], Validators = [] },
    };
}
