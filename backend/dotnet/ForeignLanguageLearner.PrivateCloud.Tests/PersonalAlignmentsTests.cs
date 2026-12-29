using System.Text.Json;
using Amazon;
using Amazon.Runtime;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class PersonalAlignmentsTests
{
    private static readonly JsonElement Input =
        JsonSerializer.SerializeToElement(new { title = "Book", language = "pl", size_bytes = 1, sha256 = new string('a', 64) });

    private sealed class Clock : TimeProvider
    {
        public DateTimeOffset Now { get; set; } = new(2027, 1, 30, 12, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
    }

    private sealed record Setup(BookRepository Jobs, BookAllowances Allowances, Clock Clock, StoredFiles Files)
    {
        public PersonalAlignments For(string person, bool isOperator = false, int daily = 100, long storage = 1000) =>
            new(Jobs, Allowances, new AccountAccess(person, isOperator, person), new AlignmentLimits(20, daily, storage), new BookFiles(Files, "bucket"), Clock);
        public Task Premium(string person, bool expired = false) => Allowances.Premium.Apply(person, new PremiumPeriod
        {
            Source = EntitlementSource.Grant, Id = "gift", ExpiresAt = Clock.Now.AddYears(expired ? -1 : 1).ToUnixTimeSeconds(), VerifiedAtMs = 0,
        }, default);
        public async Task<BookJob> Start(PersonalAlignments alignments, string? key = null, long bytes = 1) =>
            await alignments.Start(await Jobs.MarkUploaded(await alignments.Create(key ?? Guid.NewGuid().ToString("D"), Upload(bytes), default), "v", default), default);
        public Task<BookJob> Finish(BookJob job, long seconds, long bytes = 0) =>
            Jobs.Succeed(job, new BookArtifact { Key = "k", VersionId = "v", Bytes = bytes }, false, seconds, default);
    }

    private static JsonElement Upload(long bytes) =>
        JsonSerializer.SerializeToElement(new { title = "Book", language = "pl", size_bytes = bytes, sha256 = new string('a', 64) });

    private static async Task<Setup> Create(LocalDynamo local)
    {
        var clock = new Clock();
        return new Setup(new BookRepository(local.Client, await local.Create("books", "owner", "job_id"), clock),
            new BookAllowances(local.Client, await local.Create("account", "id"), new BookLimits(new HashSet<string>(), 1000), clock), clock, new StoredFiles());
    }

    /// <summary>A versioned bucket that remembers which prefixes were emptied.</summary>
    private sealed class StoredFiles() : AmazonS3Client(new BasicAWSCredentials("test", "test"), RegionEndpoint.EUNorth1)
    {
        public List<string> Emptied { get; } = [];
        public Exception? Failure { get; set; }

        public override Task<ListVersionsResponse> ListVersionsAsync(ListVersionsRequest request, CancellationToken cancellationToken = default)
        {
            if (Failure is { } failure) throw failure;
            Emptied.Add(request.Prefix);
            return Task.FromResult(new ListVersionsResponse { Versions = [], IsTruncated = false });
        }
    }

    private static async Task Refused(string code, int status, Func<Task> action)
    {
        var error = await Assert.ThrowsAsync<CloudException>(action);
        Assert.Equal((code, status), (error.Code, error.Status));
    }

    [LocalDynamoFact]
    public async Task PeopleNeverSeeEachOthersJobs()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        const string key = "34964dea-8646-463f-abc1-94d3431ebcb0";
        await setup.Premium("anna");
        await setup.Premium("jan");
        var job = await setup.For("anna").Create(key, Input, default);
        Assert.Equal("books/user-anna/" + job.JobId + "/input.zip", BookRepository.InputKey(job));
        Assert.Null(await setup.For("jan").Find(job.JobId, default));
        Assert.Null(await setup.For("op", isOperator: true).Find(job.JobId, default));
        Assert.Empty((await setup.For("jan").Page(null, default)).Jobs);
        Assert.Equal(key, Assert.Single((await setup.For("anna").Page(null, default)).Jobs).PersonalBookId);
        Assert.NotEqual(job.JobId, (await setup.For("jan").Create(key, Input, default)).JobId);
    }

    [LocalDynamoFact]
    public async Task WithoutPremiumNothingIsUploadedOrAligned()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna");
        await Refused("PREMIUM_REQUIRED", 403, () => anna.Create(Guid.NewGuid().ToString("D"), Input, default));
        Assert.Empty((await anna.Page(null, default)).Jobs);
        // A draft made with Premium is not started once Premium has ended.
        await setup.Premium("anna");
        var draft = await setup.Jobs.MarkUploaded(await anna.Create(Guid.NewGuid().ToString("D"), Input, default), "v", default);
        await setup.Premium("anna", expired: true);
        await Refused("PREMIUM_REQUIRED", 403, () => anna.Start(draft, default));
    }

    [LocalDynamoFact]
    public async Task PremiumHasMonthlyHours()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna");
        await setup.Premium("anna");
        var first = await setup.Start(anna);
        Assert.Equal((BookJobStatus.Queued, 20 * 3600L), (first.Status, first.AudioSecondsLimit));
        await Refused("ALIGNMENT_IN_PROGRESS", 409, () => setup.Start(anna));
        await setup.Finish(first, 19 * 3600);
        await setup.Jobs.Fail(await setup.Start(anna), "ALIGNMENT_FAILED", default);
        // A failed book used no hours; the next one is queued with the hour that is left.
        var second = await setup.Start(anna);
        Assert.Equal(3600, second.AudioSecondsLimit);
        await setup.Finish(second, 3600);
        await Refused("ALIGNMENT_HOURS_LIMIT", 403, () => anna.Create(Guid.NewGuid().ToString("D"), Input, default));
        setup.Clock.Now = new(2027, 2, 1, 0, 0, 0, TimeSpan.Zero);
        Assert.Equal(20 * 3600L, (await setup.Start(anna)).AudioSecondsLimit);
    }

    [LocalDynamoFact]
    public async Task ABookLongerThanTheHoursLeftIsKnownOnceItsAudioIsMeasured()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna");
        await setup.Premium("anna");
        await setup.Finish(await setup.Start(anna), 19 * 3600);
        var job = await setup.Start(anna);
        job = await setup.Jobs.Measure(job, 3600, default);
        Assert.False(job.OverAudioLimit);
        Assert.True((await setup.Jobs.Measure(job, 3600.5, default)).OverAudioLimit);
        // The operator's jobs carry no limit.
        var shared = await setup.Start(setup.For("op", isOperator: true));
        Assert.Null(shared.AudioSecondsLimit);
        Assert.False((await setup.Jobs.Measure(shared, 100 * 3600, default)).OverAudioLimit);
    }

    [LocalDynamoFact]
    public async Task DailyRequestsAreCappedButRetriesAndTheOperatorAreNot()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna", daily: 2);
        await setup.Premium("anna");
        var key = Guid.NewGuid().ToString("D");
        await anna.Create(key, Input, default);
        await anna.Create(Guid.NewGuid().ToString("D"), Input, default);
        await Refused("ALIGNMENT_DAILY_LIMIT", 429, () => anna.Create(Guid.NewGuid().ToString("D"), Input, default));
        await anna.Create(key, Input, default);
        setup.Clock.Now = setup.Clock.Now.AddDays(1);
        await anna.Create(Guid.NewGuid().ToString("D"), Input, default);
        var op = setup.For("op", isOperator: true, daily: 1);
        await setup.Start(op);
        Assert.Equal(BookRepository.Owner, (await setup.Start(op)).Owner);
    }

    [LocalDynamoFact]
    public async Task CloudStorageIsLimitedAndDeletingABookFreesIt()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna", storage: 1000);
        await setup.Premium("anna");
        // An upload and its result are both kept, and both count.
        var first = await setup.Finish(await setup.Start(anna, bytes: 300), 3600, bytes: 250);
        var draft = await anna.Create(Guid.NewGuid().ToString("D"), Upload(400), default);
        Assert.Equal(new UsedOfLimit(1000, 950), (await anna.View(default)).StorageBytes);
        Assert.Equal((550L, 400L), (BookJobView.From(first).StoredBytes!.Value, BookJobView.From(draft).StoredBytes!.Value));
        // A declared upload holds its room before the file arrives; one that fits exactly is taken, a larger one is not.
        await Refused("STORAGE_LIMIT_REACHED", 403, () => anna.Create(Guid.NewGuid().ToString("D"), Upload(51), default));
        var last = await anna.Create(Guid.NewGuid().ToString("D"), Upload(50), default);
        // Repeating a declaration that was admitted is not a new upload.
        Assert.Equal(draft.JobId, (await anna.Create(draft.PersonalBookId, Upload(400), default)).JobId);
        // Another person has their own storage.
        await setup.Premium("jan");
        await setup.For("jan").Create(Guid.NewGuid().ToString("D"), Upload(900), default);

        await anna.Delete(first.JobId, default);
        Assert.Null(await anna.Find(first.JobId, default));
        Assert.Equal([$"books/user-anna/{first.JobId}/"], setup.Files.Emptied);
        var usage = await anna.View(default);
        // The storage is free again; the hour of the deleted book and its place among the jobs of the day are not.
        Assert.Equal((new UsedOfLimit(1000, 450), new UsedOfLimit(20 * 3600, 3600), new UsedOfLimit(100, 3)), (usage.StorageBytes, usage.AudioSeconds, usage.JobsToday));
        Assert.Equal(new DateTimeOffset(2027, 2, 1, 0, 0, 0, TimeSpan.Zero).ToUnixTimeSeconds(), usage.HoursResetAt);
        await anna.Create(Guid.NewGuid().ToString("D"), Upload(550), default);
        Assert.Equal(19 * 3600L, (await setup.Start(anna, last.PersonalBookId, 50)).AudioSecondsLimit);
    }

    [LocalDynamoFact]
    public async Task DeletingIsRefusedWhileABookIsAlignedAndWorksWithoutPremium()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna", daily: 2);
        await setup.Premium("anna");
        var running = await setup.Start(anna);
        await Refused("ALIGNMENT_IN_PROGRESS", 409, () => anna.Delete(running.JobId, default));
        Assert.Empty(setup.Files.Emptied);
        var done = await setup.Finish(running, 60);
        // Nobody deletes another person's book: the request removes nothing of it.
        await setup.For("jan").Delete(done.JobId, default);
        Assert.NotNull(await anna.Find(done.JobId, default));
        Assert.Equal([$"books/user-jan/{done.JobId}/"], setup.Files.Emptied);
        // The files of a book stay after Premium has ended, so the person can still remove them.
        await setup.Premium("anna", expired: true);
        setup.Files.Failure = new AmazonS3Exception("down");
        await Assert.ThrowsAsync<AmazonS3Exception>(() => anna.Delete(done.JobId, default));
        setup.Files.Failure = null;
        // The record is gone, and the repeated request removes the files that were left.
        Assert.Null(await anna.Find(done.JobId, default));
        await anna.Delete(done.JobId, default);
        Assert.Equal($"books/user-anna/{done.JobId}/", setup.Files.Emptied[^1]);
        Assert.Equal(new UsedOfLimit(20 * 3600, 60), (await anna.View(default)).AudioSeconds);
        // Deleting does not give back a job of the day.
        await setup.Premium("anna");
        await anna.Create(Guid.NewGuid().ToString("D"), Input, default);
        await Refused("ALIGNMENT_DAILY_LIMIT", 429, () => anna.Create(Guid.NewGuid().ToString("D"), Input, default));
        // The operator's shared jobs are not deleted here, and have no usage.
        var op = setup.For("op", isOperator: true);
        await Refused("OPERATOR_ACCOUNT", 409, () => op.Delete(done.JobId, default));
        await Refused("NOT_FOUND", 404, () => op.View(default));
    }
}
