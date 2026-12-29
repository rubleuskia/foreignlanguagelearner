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
    private static readonly BookLimits Limits = new(new HashSet<string> { "a", "b" }, 1000);
    private static BookAllowances Create(LocalDynamo local, string table) => new(local.Client, table, Limits, TimeProvider.System);
    private static PremiumPeriod Grant(long expiresAt) => new() { Source = EntitlementSource.Grant, Id = "gift", ExpiresAt = expiresAt, VerifiedAtMs = 0 };
    private static async Task<string> Refusal(Func<Task> action)
    {
        var error = await Assert.ThrowsAsync<CloudException>(action);
        Assert.Equal(403, error.Status);
        return error.Code;
    }

    [LocalDynamoFact]
    public async Task WithoutPremiumOnlyTheFreeBooksAreAdded()
    {
        await using var local = new LocalDynamo();
        var allowances = Create(local, await local.Create("account", "id"));
        Assert.Equal(["a", "b"], allowances.FreeBooks);
        foreach (var book in new[] { "a", "b", "a" }) await allowances.RequireCatalogBook("person", book, default);
        Assert.Equal("PREMIUM_REQUIRED", await Refusal(() => allowances.RequireCatalogBook("person", "c", default)));
        var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        await allowances.Premium.Apply("person", Grant(now + 3600), default);
        foreach (var book in new[] { "c", "d", "e", "f" }) await allowances.RequireCatalogBook("person", book, default);
        // Premium is one person's: nobody else gets the catalog with it.
        Assert.Equal("PREMIUM_REQUIRED", await Refusal(() => allowances.RequireCatalogBook("someone-else", "c", default)));
        // Nothing added with Premium stays open when it ends; the free books do.
        await allowances.Premium.Apply("person", Grant(now - 1), default);
        Assert.False(await allowances.IsPremium("person", default));
        Assert.Equal("PREMIUM_REQUIRED", await Refusal(() => allowances.RequireCatalogBook("person", "c", default)));
        await allowances.RequireCatalogBook("person", "a", default);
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
    public async Task AccountsSeeOnlyCatalogJobsAndDownloadOnlyFreeBooksWithoutPremium()
    {
        await using var local = new LocalDynamo();
        var access = new CatalogBookAccess(new AccountAccess("user", false, "person"), Create(local, await local.Create("account", "id")));
        BookJob Job(BookJobKind? kind, BookJobStatus status) => new()
        {
            Owner = BookRepository.Owner, JobId = "job", Status = status, Progress = 0, CreatedAt = 0, UpdatedAt = 0, Attempts = 0,
            Kind = kind, CatalogId = kind is null ? null : "book", Revision = 1, History = [],
        };
        var hidden = await Assert.ThrowsAsync<CloudException>(() => BookFunctions.AuthorizeJob(access, Job(null, BookJobStatus.Succeeded), false, default));
        Assert.Equal(404, hidden.Status);
        var ready = Job(BookJobKind.CatalogImport, BookJobStatus.Succeeded);
        await BookFunctions.AuthorizeJob(access, ready, false, default);
        Assert.Equal("PREMIUM_REQUIRED", await Refusal(() => BookFunctions.AuthorizeJob(access, ready, true, default)));
        await BookFunctions.AuthorizeJob(access, ready with { CatalogId = "a" }, true, default);
        await BookFunctions.AuthorizeJob(new CatalogBookAccess(new AccountAccess("op", true, "op"), Create(local, "unused")), Job(null, BookJobStatus.Failed), true, default);
    }

    [LocalDynamoFact]
    public async Task AccountsImportOnlyPreparedBooksAndNeverStartCompute()
    {
        await using var local = new LocalDynamo();
        var allowances = new BookAllowances(local.Client, await local.Create("account", "id"),
            new BookLimits(new HashSet<string> { "one", "two" }, 1000), TimeProvider.System);
        var catalogTable = await local.Create("catalog", "generation", "id");
        var jobs = new BookRepository(local.Client, await local.Create("books", "owner", "job_id", recovery: true), TimeProvider.System);
        using var s3 = new StoredObjects("one", "two", "three", "four");
        var api = new CatalogApi(local.Client, catalogTable, jobs, s3, "library");
        await CatalogSeed.Publish(local.Client, catalogTable, "one", "two", "three", "four", "lost", "new", "failed", "queued");
        foreach (var id in new[] { "one", "two", "three", "four", "lost" })
            await jobs.RecordLocalResult(CatalogApi.ImportJobId(id, CatalogSeed.Version), Admission(id),
                new BookArtifact { Key = id, VersionId = "1" }, review: id == "two", default);
        var failed = await jobs.AdmitCatalog(CatalogApi.ImportJobId("failed", CatalogSeed.Version), Admission("failed"), false, default);
        await jobs.Fail(failed, "ALIGNMENT_FAILED", default);
        await jobs.AdmitCatalog(CatalogApi.ImportJobId("queued", CatalogSeed.Version), Admission("queued"), false, default);
        var user = new CatalogBookAccess(new AccountAccess("user", false, "person"), allowances);
        var operatorAccess = new CatalogBookAccess(new AccountAccess("op", true, "op"), allowances);
        Task<object> Import(string id, ICatalogImportAccess access) => api.Handle(Request("POST /v1/catalog/books/{id}/import", id), access, default);
        async Task<string[]> Listed(ICatalogImportAccess access) =>
            Assert.IsType<CatalogPage>(await api.Handle(Request("GET /v1/catalog/books"), access, default)).Books.Select(book => book.Id).Order().ToArray();

        Assert.Equal(["four", "lost", "one", "three", "two"], await Listed(user));
        Assert.Equal(8, (await Listed(operatorAccess)).Length);

        // A guest sees the same books as an account, and nothing about the others.
        var open = Assert.IsType<CatalogPage>(await api.HandlePublic(Request("GET /v1/catalog/public-books"), default));
        Assert.Equal(["four", "lost", "one", "three", "two"], open.Books.Select(book => book.Id).Order());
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
        Assert.Null(await jobs.Find(CatalogApi.ImportJobId("new", CatalogSeed.Version), default));
        Assert.Equal(BookJobStatus.Failed, (await jobs.Get(failed.JobId, default)).Status);

        // Without Premium an account adds the free books only, as often as it likes; with Premium every prepared book.
        foreach (var id in new[] { "one", "two", "one" }) Assert.True(Assert.IsType<BookJobView>(await Import(id, user)).Status.IsSuccess());
        Assert.Equal("PREMIUM_REQUIRED", await Refusal(() => Import("three", user)));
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
