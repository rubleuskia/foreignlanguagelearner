using System.Text.Json;
using Amazon;
using Amazon.Runtime;
using Amazon.SQS;
using Amazon.SQS.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class BookDispatchTests
{
    private static readonly JsonElement Input =
        JsonSerializer.SerializeToElement(new { title = "Book", language = "pl", size_bytes = 1, sha256 = new string('a', 64) });

    [LocalDynamoFact]
    public async Task StreamAndRecoverySendOnePointerOnColdStart()
    {
        await using var local = new LocalDynamo();
        var (repository, _) = await Setup(local);
        var job = await Queued(repository, "6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0c01");
        var queue = new Sent();

        Assert.True(await Send(repository, queue, job));
        Assert.False(await Send(repository, queue, job));
        Assert.Empty(await Ready(repository));

        var pointer = BookQueueMessage.Read(Assert.Single(queue.Bodies));
        Assert.Equal(job.JobId, pointer.JobId);
        Assert.Equal("v", pointer.VersionId);
        Assert.Equal("upload", pointer.Kind);
        Assert.Equal(BookRepository.InputKey(job), pointer.Key);
        // The reservation is not a state change: the worker still claims the job it read before the send.
        Assert.NotNull(await repository.Claim(job, default));
    }

    [LocalDynamoFact]
    public async Task RecoveryWaitsOutTheReservationWhileALongImportRunsAhead()
    {
        await using var local = new LocalDynamo();
        var (repository, clock) = await Setup(local);
        var job = await Queued(repository, "6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0c02");
        var queue = new Sent();
        Assert.True(await Send(repository, queue, job));

        // An 80-minute import holds the single worker; recovery runs every minute.
        for (var minute = 1; minute <= 80; minute++)
        {
            clock.Advance(TimeSpan.FromMinutes(1));
            await foreach (var ready in repository.Ready(default))
                await BookFunctions.Dispatch(repository, queue, "queue", "bucket", ready.Owner, ready.JobId, default);
        }

        Assert.Equal(1 + 80 * 60 / BookRepository.RedispatchSeconds, queue.Bodies.Count);
        Assert.All(queue.Bodies, body => Assert.Equal(job.JobId, BookQueueMessage.Read(body).JobId));
    }

    [LocalDynamoFact]
    public async Task FailedSendGivesTheReservationBack()
    {
        await using var local = new LocalDynamo();
        var (repository, _) = await Setup(local);
        var job = await Queued(repository, "6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0c03");
        var queue = new Sent { Failures = 1 };

        await Assert.ThrowsAsync<AmazonSQSException>(() => Send(repository, queue, job));
        Assert.Single(await Ready(repository));
        Assert.True(await Send(repository, queue, job));
        Assert.Single(queue.Bodies);
    }

    [LocalDynamoFact]
    public async Task OnlyUnleasedJobsWithAttemptsLeftAreOwedAPointer()
    {
        await using var local = new LocalDynamo();
        var (repository, clock) = await Setup(local);
        var queue = new Sent();
        var leased = (await repository.Claim(await Queued(repository, "6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0c04"), default))!;
        Assert.False(await Send(repository, queue, leased));

        var spent = await repository.Change(await Queued(repository, "6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0c05"), BookJobStatus.Aligning, 50,
            job => job with { LeaseToken = "old", LeaseUntil = repository.Now - 10, Attempts = BookRepository.MaxAttempts }, default);
        Assert.False(await Send(repository, queue, spent));

        var draft = await repository.Create(BookRepository.Owner, "6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0c06", Input, null, default);
        Assert.False(await Send(repository, queue, draft));
        Assert.Empty(queue.Bodies);

        // A lost worker: once its lease expires the job is owed a pointer again, exactly once.
        clock.Advance(TimeSpan.FromMinutes(4));
        Assert.True(await Send(repository, queue, leased));
        Assert.False(await Send(repository, queue, leased));
        Assert.Single(queue.Bodies);
    }

    [LocalDynamoFact]
    public async Task ReleasedReservationIsDueAtOnceButNotAfterTheJobChanged()
    {
        await using var local = new LocalDynamo();
        var (repository, _) = await Setup(local);
        var job = await Queued(repository, "6d1f6f1e-3c4a-4a51-9c1e-6c1a3b1f0c07");
        var queue = new Sent();
        Assert.True(await Send(repository, queue, job));

        // A paused worker drops the pointer and gives the reservation back.
        await repository.ReleaseDispatch(await repository.Get(job.JobId, default), default);
        Assert.Single(await Ready(repository));
        Assert.True(await Send(repository, queue, job));

        var claimed = (await repository.Claim(await repository.Get(job.JobId, default), default))!;
        await repository.ReleaseDispatch(job, default);
        Assert.Equal(claimed.LeaseUntil, (await repository.Get(job.JobId, default)).ReadyAt);
    }

    private static async Task<(BookRepository, ManualClock)> Setup(LocalDynamo local)
    {
        var clock = new ManualClock();
        var table = await local.Create("books", "owner", "job_id", recovery: true);
        return (new BookRepository(local.Client, table, clock), clock);
    }

    private static async Task<BookJob> Queued(BookRepository repository, string key)
    {
        var row = await repository.Create(BookRepository.Owner, key, Input, null, default);
        return await repository.Queue(await repository.MarkUploaded(row, "v", default), false, default);
    }

    private static Task<bool> Send(BookRepository repository, IAmazonSQS queue, BookJob job) =>
        BookFunctions.Dispatch(repository, queue, "queue", "bucket", job.Owner, job.JobId, default);

    private static async Task<List<BookJob>> Ready(BookRepository repository)
    {
        var rows = new List<BookJob>();
        await foreach (var row in repository.Ready(default)) rows.Add(row);
        return rows;
    }

    private sealed class ManualClock : TimeProvider
    {
        private DateTimeOffset now = DateTimeOffset.FromUnixTimeSeconds(1_800_000_000);
        public override DateTimeOffset GetUtcNow() => now;
        public void Advance(TimeSpan by) => now += by;
    }

    private sealed class Sent() : AmazonSQSClient(new BasicAWSCredentials("test", "test"), RegionEndpoint.EUNorth1)
    {
        public int Failures { get; set; }
        public List<string> Bodies { get; } = [];

        public override Task<SendMessageResponse> SendMessageAsync(SendMessageRequest request, CancellationToken cancellationToken = default)
        {
            if (Failures-- > 0) throw new AmazonSQSException("unavailable");
            Bodies.Add(request.MessageBody);
            return Task.FromResult(new SendMessageResponse());
        }
    }
}
