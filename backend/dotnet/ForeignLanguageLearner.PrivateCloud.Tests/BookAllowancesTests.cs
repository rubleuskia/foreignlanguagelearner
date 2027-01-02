using System.Net;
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

public sealed class BookAllowancesTests
{
    private static readonly BookLimits Limits = new(3, 15, 1000);
    private static BookAllowances Create(LocalDynamo local, string table) => new(local.Client, table, Limits, TimeProvider.System);
    private static PremiumPeriod Grant(long expiresAt) => new() { Source = EntitlementSource.Grant, Id = "gift", ExpiresAt = expiresAt, VerifiedAtMs = 0 };
    private static async Task<string> Refusal(Func<Task> action)
    {
        var error = await Assert.ThrowsAsync<CloudException>(action);
        Assert.Equal(403, error.Status);
        return error.Code;
    }

    private static BookAllowances Create(LocalDynamo local, string table, TimeProvider clock, int free = 3) =>
        new(local.Client, table, Limits with { CatalogBooks = free }, clock);
    private static async Task Add(BookAllowances allowances, string person, params string[] books)
    {
        foreach (var book in books) Assert.NotNull(await allowances.Claim(person, book, true, default));
    }
    private static string[] Books(string prefix, int count) => [.. Enumerable.Range(1, count).Select(index => $"{prefix}{index}")];

    [LocalDynamoFact]
    public async Task APersonChoosesThreeBooksForGood()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("account", "id");
        var allowances = Create(local, table);
        Assert.Equal(new CatalogClaim(CatalogBookGrounds.Place, 1), await allowances.Claim("person", "a", true, default));
        Assert.Equal(new CatalogClaim(CatalogBookGrounds.Place, 2), await allowances.Claim("person", "b", true, default));
        // Repeating a request takes nothing.
        Assert.Null(await allowances.Claim("person", "a", true, default));
        Assert.Equal(new CatalogClaim(CatalogBookGrounds.Place, 3), await allowances.Claim("person", "c", true, default));
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => allowances.Claim("person", "d", true, default)));
        Assert.Null(await allowances.Claim("person", "b", true, default));
        // A refusal leaves no trace.
        var library = await allowances.CatalogLibrary("person", default);
        Assert.Equal(["a", "b", "c"], library.Added);
        Assert.Equal((3, 0), (library.Places, library.ThisMonth));
        // A short work is added without a place, and someone else has places of their own.
        Assert.Equal(new CatalogClaim(CatalogBookGrounds.Short, 0), await allowances.Claim("person", "short", false, default));
        Assert.Null(await allowances.Claim("person", "short", false, default));
        Assert.Equal(3, (await allowances.CatalogLibrary("person", default)).Places);
        await Add(allowances, "someone-else", "d");
        // A lower limit takes no book away, and a longer minimum of a place does not charge for a short work added before.
        var lowered = Create(local, table, TimeProvider.System, free: 2);
        Assert.Null(await lowered.Claim("person", "c", true, default));
        Assert.Null(await lowered.Claim("person", "short", true, default));
        await lowered.RequireDownload("person", "c", default);
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => lowered.Claim("person", "d", true, default)));
        Assert.Equal(0, new CatalogBookStatus(2, 3).Remaining);
    }

    [LocalDynamoFact]
    public async Task ParallelRequestsDoNotPassALimit()
    {
        await using var local = new LocalDynamo();
        var allowances = Create(local, await local.Create("account", "id"));
        await allowances.Premium.Apply("subscriber", Grant(DateTimeOffset.UtcNow.ToUnixTimeSeconds() + 3600), default);
        Assert.Equal(3, await Parallel("person", 10));
        Assert.Equal(15, await Parallel("subscriber", 30));
        Assert.Equal(3, (await allowances.CatalogLibrary("person", default)).Added.Count);
        Assert.Equal(15, (await allowances.CatalogLibrary("subscriber", default)).Added.Count);

        async Task<int> Parallel(string person, int requests) => (await Task.WhenAll(Books("book", requests).Select(async book =>
        {
            try { return await allowances.Claim(person, book, true, default) is null ? 0 : 1; }
            catch (CloudException) { return 0; }
        }))).Sum();
    }

    [LocalDynamoFact]
    public async Task PremiumAddsFifteenNewBooksAMonthAndTheyStay()
    {
        await using var local = new LocalDynamo();
        var clock = new Clock();
        var allowances = Create(local, await local.Create("account", "id"), clock);
        await Add(allowances, "person", "before");
        await allowances.Premium.Apply("person", Grant(clock.Now.AddDays(10).ToUnixTimeSeconds()), default);
        // Neither a book added before the subscription nor a short work counts in the month.
        Assert.Null(await allowances.Claim("person", "before", true, default));
        Assert.Equal(new CatalogClaim(CatalogBookGrounds.Short, 0), await allowances.Claim("person", "short", false, default));
        await Add(allowances, "person", Books("january", 15));
        Assert.Equal("CATALOG_MONTH_LIMIT", await Refusal(() => allowances.Claim("person", "january16", true, default)));
        Assert.Null(await allowances.Claim("person", "january1", true, default));
        Assert.Equal(15, (await allowances.CatalogLibrary("person", default)).ThisMonth);
        Assert.Equal(new DateTimeOffset(2027, 2, 1, 0, 0, 0, TimeSpan.Zero).ToUnixTimeSeconds(), allowances.NextMonth);

        clock.Now = new(2027, 2, 1, 0, 0, 0, TimeSpan.Zero);
        Assert.Equal(0, (await allowances.CatalogLibrary("person", default)).ThisMonth);
        await Add(allowances, "person", "january16");

        // When Premium ends every book stays, and no free place is left.
        clock.Now = clock.Now.AddDays(20);
        Assert.False(await allowances.IsPremium("person", default));
        foreach (var book in new[] { "before", "short", "january1", "january16" }) await allowances.RequireDownload("person", book, default);
        Assert.Equal((18, 17), ((await allowances.CatalogLibrary("person", default)).Added.Count, (await allowances.CatalogLibrary("person", default)).Places));
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => allowances.Claim("person", "february", true, default)));
    }

    [LocalDynamoFact]
    public async Task WhoAddedOneBookWithPremiumHasTwoFreePlacesLeft()
    {
        await using var local = new LocalDynamo();
        var clock = new Clock();
        var allowances = Create(local, await local.Create("account", "id"), clock);
        await allowances.Premium.Apply("person", Grant(clock.Now.AddHours(1).ToUnixTimeSeconds()), default);
        await Add(allowances, "person", "a");
        clock.Now = clock.Now.AddDays(5);
        await Add(allowances, "person", "b", "c");
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => allowances.Claim("person", "d", true, default)));
    }

    [LocalDynamoFact]
    public async Task EveryAdditionIsRecordedWithItsDateAndGrounds()
    {
        await using var local = new LocalDynamo();
        var clock = new Clock();
        var table = await local.Create("account", "id");
        var allowances = Create(local, table, clock);
        var first = clock.Now.ToUnixTimeSeconds();
        await Add(allowances, "person", "a");
        await allowances.Claim("person", "b", false, default);
        clock.Now = clock.Now.AddMinutes(1);
        await allowances.Premium.Apply("person", Grant(clock.Now.AddHours(1).ToUnixTimeSeconds()), default);
        await Add(allowances, "person", "c");
        // Adding again keeps the first date and grounds.
        foreach (var book in new[] { "a", "b" }) Assert.Null(await allowances.Claim("person", book, book == "a", default));
        var item = (await local.Client.GetItemAsync(table, new() { ["id"] = new("books:catalog:person") })).Item;
        Assert.Equal([(first, "place"), (first, "short"), (first + 60, "premium")], new[] { "a", "b", "c" }.Select(book => item[$"b#{book}"].M)
            .Select(entry => (long.Parse(entry["added_at"].N, System.Globalization.CultureInfo.InvariantCulture), entry["by"].S)));
        Assert.Equal(["a", "c"], item["book_ids"].SS.Order());
        Assert.Equal(["c"], item["m#2027-01"].SS);

        // Deleting the account deletes the history and keeps the counts, more of them than one update holds.
        foreach (var book in Books("short", 120)) await allowances.Claim("person", book, false, default);
        await allowances.ForgetCatalogEntries("person", default);
        await allowances.ForgetCatalogEntries("person", default);
        await allowances.ForgetCatalogEntries("nobody", default);
        item = (await local.Client.GetItemAsync(table, new() { ["id"] = new("books:catalog:person") })).Item;
        Assert.Equal(["book_ids", "id", "m#2027-01"], item.Keys.Order(StringComparer.Ordinal));
        // The recreated account gets its book back without another place.
        Assert.Null(await allowances.Claim("person", "a", true, default));
        Assert.Equal((2, 1), ((await allowances.CatalogLibrary("person", default)).Places, (await allowances.CatalogLibrary("person", default)).ThisMonth));
        Assert.Null(await allowances.Claim("person", "a", true, default));
    }

    [LocalDynamoFact]
    public async Task WhatADeletedJobCountedForIsKeptOnceForItsDayAndMonth()
    {
        await using var local = new LocalDynamo();
        var clock = new Clock();
        var allowances = new BookAllowances(local.Client, await local.Create("account", "id"), Limits, clock);
        var day = clock.Now.ToUnixTimeSeconds() / 86400 * 86400;
        BookJob Job(string id, long created, long queued, BookJobStatus status, long seconds) => new()
        {
            Owner = "user-person", JobId = id, Status = status, Progress = 0, CreatedAt = created, UpdatedAt = created, Attempts = 0, Revision = 1,
            AudioSeconds = seconds, History = [new BookJobEvent(BookJobStatus.Queued, queued)],
        };
        Assert.Equal(new AlignmentCarry(0, 0), await allowances.AlignmentCarry("person", default));
        var today = Job("today", day + 60, day + 120, BookJobStatus.Succeeded, 3600);
        await allowances.CarryAlignment("person", today, default);
        // A deletion that is repeated after a failure adds nothing.
        await allowances.CarryAlignment("person", today, default);
        // Created on an earlier day of this month: its hours still count, the job of the day does not. A failed job used no hours.
        await allowances.CarryAlignment("person", Job("earlier", day - 10 * 86400, day - 10 * 86400, BookJobStatus.SucceededWithReview, 1800), default);
        await allowances.CarryAlignment("person", Job("failed", day + 60, day + 120, BookJobStatus.Failed, 900), default);
        // Aligned last month: nothing of it counts now.
        await allowances.CarryAlignment("person", Job("old", day - 40 * 86400, day - 40 * 86400, BookJobStatus.Succeeded, 7200), default);
        Assert.Equal(new AlignmentCarry(2, 5400), await allowances.AlignmentCarry("person", default));
        Assert.Equal(new AlignmentCarry(0, 0), await allowances.AlignmentCarry("someone-else", default));
        clock.Now = clock.Now.AddDays(1);
        Assert.Equal(new AlignmentCarry(0, 5400), await allowances.AlignmentCarry("person", default));
        clock.Now = clock.Now.AddDays(1);
        Assert.Equal(new AlignmentCarry(0, 0), await allowances.AlignmentCarry("person", default));
    }

    private sealed class Clock : TimeProvider
    {
        public DateTimeOffset Now { get; set; } = new(2027, 1, 30, 23, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
    }

    [LocalDynamoFact]
    public async Task DownloadsHaveADailyBudgetOfBytesForEachPerson()
    {
        await using var local = new LocalDynamo();
        var clock = new Clock();
        var allowances = new BookAllowances(local.Client, await local.Create("account", "id"), Limits, clock);
        // Premium is counted too: the bytes cost the same.
        await allowances.Premium.Apply("person", Grant(clock.Now.AddYears(1).ToUnixTimeSeconds()), default);
        await allowances.CountDownload("person", 600, default);
        // Admitted while the day is under the budget, so the last download may pass it.
        await allowances.CountDownload("person", 600, default);
        var refused = await Assert.ThrowsAsync<CloudException>(() => allowances.CountDownload("person", 1, default));
        Assert.Equal(("DOWNLOAD_LIMIT_REACHED", 429), (refused.Code, refused.Status));
        await allowances.CountDownload("someone-else", 600, default);
        clock.Now = clock.Now.AddHours(1);
        await allowances.CountDownload("person", 600, default);
    }

    [LocalDynamoFact]
    public async Task AccountsSeeOnlyCatalogJobsAndDownloadOnlyAddedBooks()
    {
        await using var local = new LocalDynamo();
        var allowances = Create(local, await local.Create("account", "id"));
        var access = new CatalogBookAccess(new AccountAccess("user", false, "person"), allowances, [], _ => { });
        BookJob Job(BookJobKind? kind, BookJobStatus status) => new()
        {
            Owner = BookRepository.Owner, JobId = "job", Status = status, Progress = 0, CreatedAt = 0, UpdatedAt = 0, Attempts = 0,
            Kind = kind, CatalogId = kind is null ? null : "book", Revision = 1, History = [],
        };
        var hidden = await Assert.ThrowsAsync<CloudException>(() => BookFunctions.AuthorizeJob(access, Job(null, BookJobStatus.Succeeded), false, default));
        Assert.Equal(404, hidden.Status);
        var ready = Job(BookJobKind.CatalogImport, BookJobStatus.Succeeded);
        await BookFunctions.AuthorizeJob(access, ready, false, default);
        // Skipping the import passes no limit, with Premium neither.
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => BookFunctions.AuthorizeJob(access, ready, true, default)));
        await allowances.Premium.Apply("person", Grant(DateTimeOffset.UtcNow.ToUnixTimeSeconds() + 3600), default);
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => BookFunctions.AuthorizeJob(access, ready, true, default)));
        await access.Claim("book", true, default);
        await BookFunctions.AuthorizeJob(access, ready, true, default);
        await BookFunctions.AuthorizeJob(new CatalogBookAccess(new AccountAccess("op", true, "op"), Create(local, "unused"), [], _ => { }),
            Job(null, BookJobStatus.Failed), true, default);
    }

    [LocalDynamoFact]
    public async Task TheLogCountsPlacesAndRefusalsWithoutThePersonOrTheBook()
    {
        await using var local = new LocalDynamo();
        var allowances = new BookAllowances(local.Client, await local.Create("account", "id"), new BookLimits(2, 1, 1000), TimeProvider.System);
        List<string> log = [];
        var access = new CatalogBookAccess(new AccountAccess("user", false, "person"), allowances, ["b"], log.Add);
        await access.Claim("a", true, default);
        await access.Claim("a", true, default);
        await access.Claim("tiny", false, default);
        await access.Claim("b", true, default);
        await Refusal(() => access.Claim("c", true, default));
        await allowances.Premium.Apply("person", Grant(DateTimeOffset.UtcNow.ToUnixTimeSeconds() + 3600), default);
        await access.Claim("c", true, default);
        await Refusal(() => access.Claim("d", true, default));
        await new CatalogBookAccess(new AccountAccess("op", true, "op"), allowances, [], log.Add).Claim("e", true, default);
        Assert.Equal(
        [
            """{"event":"catalog_book_added","by":"place"}""", """{"event":"catalog_place_taken","used":1,"limit":2,"popular":false,"last":false}""",
            """{"event":"catalog_book_added","by":"short"}""",
            """{"event":"catalog_book_added","by":"place"}""", """{"event":"catalog_place_taken","used":2,"limit":2,"popular":true,"last":true}""",
            """{"event":"catalog_limit_reached","limit":2}""",
            """{"event":"catalog_book_added","by":"premium"}""",
            """{"event":"catalog_month_limit_reached","limit":1}""",
        ], log);
    }

    [LocalDynamoFact]
    public async Task AccountsImportOnlyPreparedBooksAndNeverStartCompute()
    {
        await using var local = new LocalDynamo();
        var allowances = new BookAllowances(local.Client, await local.Create("account", "id"), new BookLimits(2, 15, 1000), TimeProvider.System);
        var catalogTable = await local.Create("catalog", "generation", "id");
        var jobs = new BookRepository(local.Client, await local.Create("books", "owner", "job_id", recovery: true), TimeProvider.System);
        using var s3 = new StoredObjects("one", "two", "three", "four");
        List<string> log = [];
        var api = new CatalogApi(local.Client, catalogTable, jobs, s3, "library",
            new CatalogSettings(new CatalogPlan(2, 10), ["two", "unknown", "one", "new"]), log: log.Add);
        await CatalogSeed.Publish(local.Client, catalogTable, "one", "two", "three", "four", "lost", "new", "failed", "queued");
        foreach (var id in new[] { "one", "two", "three", "four", "lost" })
            await jobs.RecordLocalResult(CatalogApi.ImportJobId(id, CatalogSeed.Version), Admission(id),
                new BookArtifact { Key = id, VersionId = "1" }, review: id == "two", default);
        var failed = await jobs.AdmitCatalog(CatalogApi.ImportJobId("failed", CatalogSeed.Version), Admission("failed"), false, default);
        await jobs.Fail(failed, "ALIGNMENT_FAILED", default);
        await jobs.AdmitCatalog(CatalogApi.ImportJobId("queued", CatalogSeed.Version), Admission("queued"), false, default);
        var user = new CatalogBookAccess(new AccountAccess("user", false, "person"), allowances, [], _ => { });
        var operatorAccess = new CatalogBookAccess(new AccountAccess("op", true, "op"), allowances, [], _ => { });
        Task<object> Import(string id, ICatalogImportAccess access) => api.Handle(Request("POST /v1/catalog/books/{id}/import", id), access, default);
        async Task<string[]> Listed(ICatalogImportAccess access) =>
            Assert.IsType<CatalogPage>(await api.Handle(Request("GET /v1/catalog/books"), access, default)).Books.Select(book => book.Id).Order().ToArray();

        Assert.Equal(["four", "lost", "one", "three", "two"], await Listed(user));
        Assert.Equal(8, (await Listed(operatorAccess)).Length);

        // A guest sees the same books as an account, and nothing about the others.
        var open = Assert.IsType<CatalogPage>(await api.HandlePublic(Request("GET /v1/catalog/public-books"), default));
        Assert.Equal(["four", "lost", "one", "three", "two"], open.Books.Select(book => book.Id).Order());
        // The first page brings the plan and the popular books in their order, only those anyone can add; the others are logged.
        Assert.Equal(["two", "one"], open.Popular!);
        Assert.Equal(new CatalogPlan(2, 10), open.Plan);
        Assert.Equal("""{"event":"popular_books_missing","books":["unknown","new"]}""", log[^1]);
        var next = Assert.IsType<CatalogPage>(await api.HandlePublic(new CloudRequest(JsonSerializer.SerializeToElement(new
        {
            routeKey = "GET /v1/catalog/public-books", queryStringParameters = new { cursor = $"{new string('a', 32)}:four" },
        })), default));
        Assert.Equal((null, null), (next.Popular, next.Plan));
        Assert.Equal("one", Assert.IsType<CatalogBookDetail>(await api.HandlePublic(Request("GET /v1/catalog/public-books/{id}", "one"), default)).Id);
        foreach (var id in new[] { "new", "failed", "queued", "unknown", "../one" })
        {
            var hidden = await Assert.ThrowsAsync<CloudException>(() => api.HandlePublic(Request("GET /v1/catalog/public-books/{id}", id), default));
            Assert.Equal(("NOT_FOUND", 404), (hidden.Code, hidden.Status));
        }
        Assert.Equal(404, (await Assert.ThrowsAsync<CloudException>(() =>
            api.HandlePublic(Request("POST /v1/catalog/books/{id}/import", "one"), default))).Status);

        foreach (var id in new[] { "new", "failed", "queued", "lost" })
        {
            var refusal = await Assert.ThrowsAsync<CloudException>(() => Import(id, user));
            Assert.Equal(("BOOK_NOT_PREPARED", 409), (refusal.Code, refusal.Status));
        }
        // A refused book takes no place.
        Assert.Empty((await allowances.CatalogLibrary("person", default)).Added);
        Assert.Null(await jobs.Find(CatalogApi.ImportJobId("new", CatalogSeed.Version), default));
        Assert.Equal(BookJobStatus.Failed, (await jobs.Get(failed.JobId, default)).Status);

        // Without Premium an account adds the books of its choice while it has places; Premium adds more.
        foreach (var id in new[] { "one", "two", "one" }) Assert.True(Assert.IsType<BookJobView>(await Import(id, user)).Status.IsSuccess());
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => Import("three", user)));
        await allowances.Premium.Apply("person", Grant(DateTimeOffset.UtcNow.ToUnixTimeSeconds() + 3600), default);
        foreach (var id in new[] { "three", "four" }) Assert.True(Assert.IsType<BookJobView>(await Import(id, user)).Status.IsSuccess());
        Assert.Equal("OPERATOR_REQUIRED", await Refusal(() => api.Handle(Request("POST /v1/catalog/refresh"), user, default)));

        // The operator still starts and restarts cloud alignment.
        foreach (var id in new[] { "new", "failed", "lost" })
        {
            var started = Assert.IsType<BookJobView>(await Import(id, operatorAccess));
            Assert.Equal(BookJobStatus.Queued, started.Status);
            // Queued behind the job admitted earlier, with one worker slot and no running job.
            Assert.InRange(started.QueuePosition!.Value, 1, 4);
            Assert.False(started.WorkersBusy);
            Assert.NotNull(started.RemainingSeconds);
        }
    }

    [Theory]
    [InlineData("9:59", false)]
    [InlineData("10:00", true)]
    [InlineData("1:00:00", true)]
    [InlineData("0:45", false)]
    [InlineData("", true)]
    [InlineData("0:00", true)]
    [InlineData("ten minutes", true)]
    [InlineData(null, true)]
    public void AWorkUnderTenMinutesTakesNoPlaceAndAnUnknownLengthTakesOne(string? duration, bool takesPlace) =>
        Assert.Equal(takesPlace, new CatalogPlan(3, 10).TakesPlace(duration));

    private static CatalogAdmission Admission(string id) => new()
    {
        Kind = BookJobKind.CatalogImport, Title = id, Language = "pl", CatalogId = id, SourceVersion = CatalogSeed.Version, Pipeline = CatalogApi.Pipeline,
    };

    /// <summary>Library bucket that holds only the given result keys.</summary>
    private sealed class StoredObjects(params string[] keys) : AmazonS3Client(new AnonymousAWSCredentials(), RegionEndpoint.EUNorth1)
    {
        public override Task<GetObjectMetadataResponse> GetObjectMetadataAsync(GetObjectMetadataRequest request, CancellationToken cancellationToken = default) =>
            keys.Contains(request.Key) ? Task.FromResult(new GetObjectMetadataResponse())
                : throw new AmazonS3Exception("missing") { StatusCode = HttpStatusCode.NotFound };
    }

    private static CloudRequest Request(string route, string? id = null) =>
        new(JsonSerializer.SerializeToElement(new { routeKey = route, pathParameters = new { id } }));
}

internal static class CatalogSeed
{
    public const string Version = "v1";

    public static async Task Publish(Amazon.DynamoDBv2.IAmazonDynamoDB client, string table, params string[] ids)
    {
        var generation = new string('a', 32);
        await new CatalogRepository(client, table).WriteGeneration(generation, ids.Select(Book), default);
        await client.PutItemAsync(table, new()
        {
            ["generation"] = new("control"), ["id"] = new("active"), ["value"] = new(generation),
        });
    }

    private static CatalogBook Book(string id) => new()
    {
        Id = id, Title = id, Language = "pl", Author = "", Genres = [], Shelves = ["other"], ChapterCount = 1, SourceUrl = "u", Excerpt = "",
        SourceVersion = Version, Source = new CatalogSource
        {
            Slug = id, Text = "t", TextFormat = "epub", Validators = [],
            Tracks = [new CatalogTrack { Url = "a", Title = "1", Artist = "", Director = null }],
        },
    };
}
