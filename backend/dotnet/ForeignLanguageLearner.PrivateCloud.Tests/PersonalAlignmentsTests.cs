using System.Text.Json;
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

    private sealed record Setup(BookRepository Jobs, BookAllowances Allowances, Clock Clock)
    {
        public PersonalAlignments For(string person, bool isOperator = false, int daily = 100) =>
            new(Jobs, Allowances, new AccountAccess(person, isOperator, person), new AlignmentLimits(20, daily));
        public Task Premium(string person, bool expired = false) => Allowances.Premium.Apply(person, new PremiumPeriod
        {
            Source = EntitlementSource.Grant, Id = "gift", ExpiresAt = Clock.Now.AddYears(expired ? -1 : 1).ToUnixTimeSeconds(), VerifiedAtMs = 0,
        }, default);
        public async Task<int> Used(string person) => (await Allowances.Status(person, BookShelf.Personal, default)).Used;
        public async Task<BookJob> Start(PersonalAlignments alignments, string? key = null) =>
            await alignments.Start(await Jobs.MarkUploaded(await alignments.Create(key ?? Guid.NewGuid().ToString("D"), Input, default), "v", default), default);
        public Task Finish(BookJob job, long seconds) => Jobs.Succeed(job, new BookArtifact(), false, seconds, default);
    }

    private static async Task<Setup> Create(LocalDynamo local)
    {
        var clock = new Clock();
        return new Setup(new BookRepository(local.Client, await local.Create("books", "owner", "job_id"), clock),
            new BookAllowances(local.Client, await local.Create("account", "id"), new BookLimits(3, 3, 1000), clock), clock);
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
        // A draft made with Premium is not started once Premium has ended, and takes no free place of own books.
        await setup.Premium("anna");
        var draft = await setup.Jobs.MarkUploaded(await anna.Create(Guid.NewGuid().ToString("D"), Input, default), "v", default);
        await setup.Premium("anna", expired: true);
        await Refused("PREMIUM_REQUIRED", 403, () => anna.Start(draft, default));
        Assert.Equal(0, await setup.Used("anna"));
    }

    [LocalDynamoFact]
    public async Task PremiumHasMonthlyHoursAndTakesNoPlaces()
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
        Assert.Equal(0, await setup.Used("anna"));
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
}
