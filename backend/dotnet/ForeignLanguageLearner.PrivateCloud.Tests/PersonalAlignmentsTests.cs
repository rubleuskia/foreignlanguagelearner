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
        public Task Premium(string person) => Allowances.Premium.Apply(person,
            new PremiumPeriod { Source = EntitlementSource.Grant, Id = "gift", ExpiresAt = Clock.Now.AddYears(1).ToUnixTimeSeconds(), VerifiedAtMs = 0 }, default);
        public async Task<int> Used(string person) => (await Allowances.Status(person, BookShelf.Personal, default)).Used;
        public async Task<BookJob> Start(PersonalAlignments alignments, string? key = null) =>
            await alignments.Start(await Jobs.MarkUploaded(await alignments.Create(key ?? Guid.NewGuid().ToString("D"), Input, default), "v", default), default);
        public Task Finish(BookJob job, long seconds) => Jobs.Succeed(job, new BookArtifact(), false, seconds, default);
    }

    private static async Task<Setup> Create(LocalDynamo local)
    {
        var clock = new Clock();
        return new Setup(new BookRepository(local.Client, await local.Create("books", "owner", "job_id"), clock),
            new BookAllowances(local.Client, await local.Create("account", "id"), new BookLimits(3, 3), clock), clock);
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
        var job = await setup.For("anna").Create(key, Input, default);
        Assert.Equal("books/user-anna/" + job.JobId + "/input.zip", BookRepository.InputKey(job));
        Assert.Null(await setup.For("jan").Find(job.JobId, default));
        Assert.Null(await setup.For("op", isOperator: true).Find(job.JobId, default));
        Assert.Empty((await setup.For("jan").Page(null, default)).Jobs);
        Assert.Equal(key, Assert.Single((await setup.For("anna").Page(null, default)).Jobs).PersonalBookId);
        Assert.NotEqual(job.JobId, (await setup.For("jan").Create(key, Input, default)).JobId);
    }

    [LocalDynamoFact]
    public async Task ThreeFreeAlignmentsShareThePlacesOfOwnBooks()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna");
        var key = Guid.NewGuid().ToString("D");
        var first = await setup.Start(anna, key);
        Assert.Equal((BookJobStatus.Queued, true), (first.Status, first.FreePlace));
        await Refused("ALIGNMENT_IN_PROGRESS", 409, () => setup.Start(anna));
        await setup.Finish(first, 60);
        // Importing the finished book repeats the same id and costs nothing more.
        await setup.Allowances.Claim("anna", BookShelf.Personal, key, default);
        Assert.Equal(1, await setup.Used("anna"));
        await setup.Allowances.Claim("anna", BookShelf.Personal, "an imported text", default);
        await setup.Finish(await setup.Start(anna), 60);
        await Refused("PERSONAL_BOOK_LIMIT", 403, () => setup.Start(anna));
    }

    [LocalDynamoFact]
    public async Task AFailedAlignmentGivesThePlaceBack()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna");
        var kept = await setup.Start(anna);
        await setup.Finish(kept, 60);
        var one = await setup.Start(anna);
        await setup.Jobs.Fail(one, "ALIGNMENT_FAILED", default);
        await anna.Find(one.JobId, default);
        Assert.Equal(1, await setup.Used("anna"));
        await setup.Jobs.Fail(await setup.Start(anna), "INVALID_AUDIO", default);
        await anna.Page(null, default);
        Assert.Equal(1, await setup.Used("anna"));
    }

    [LocalDynamoFact]
    public async Task PremiumHasMonthlyHoursAndTakesNoPlaces()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna");
        await setup.Finish(await setup.Start(anna), 50 * 3600); // on a free place, so outside the Premium hours
        await setup.Premium("anna");
        await setup.Finish(await setup.Start(anna), 20 * 3600 - 1);
        await setup.Jobs.Fail(await setup.Start(anna), "ALIGNMENT_FAILED", default);
        await setup.Finish(await setup.Start(anna), 3600);
        await Refused("ALIGNMENT_HOURS_LIMIT", 403, () => setup.Start(anna));
        Assert.Equal(1, await setup.Used("anna"));
        setup.Clock.Now = new(2027, 2, 1, 0, 0, 0, TimeSpan.Zero);
        Assert.Equal(BookJobStatus.Queued, (await setup.Start(anna)).Status);
    }

    [LocalDynamoFact]
    public async Task DailyRequestsAreCappedButRetriesAndTheOperatorAreNot()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var anna = setup.For("anna", daily: 2);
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
