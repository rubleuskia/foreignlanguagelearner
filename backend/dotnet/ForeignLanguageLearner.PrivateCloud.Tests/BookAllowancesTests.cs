using System.Text.Json;
using Amazon;
using Amazon.Runtime;
using Amazon.S3;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class BookAllowancesTests
{
    private static BookAllowances Create(LocalDynamo local, string table) => new(local.Client, table, new BookLimits(3, 3), TimeProvider.System);
    private static async Task<string> Refusal(Func<Task> action)
    {
        var error = await Assert.ThrowsAsync<CloudException>(action);
        Assert.Equal(403, error.Status);
        return error.Code;
    }

    [LocalDynamoFact]
    public async Task EachShelfHasThreeLifetimePlacesAndRetriesAreFree()
    {
        await using var local = new LocalDynamo();
        var allowances = Create(local, await local.Create("account", "id"));
        Assert.Equal(new AllowanceStatus(3, 0, 3), await allowances.Status("person", BookShelf.Catalog, default));
        foreach (var book in new[] { "a", "b", "b", "c" }) await allowances.Claim("person", BookShelf.Catalog, book, default);
        Assert.Equal(new AllowanceStatus(3, 3, 0), await allowances.Status("person", BookShelf.Catalog, default));
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => allowances.Claim("person", BookShelf.Catalog, "d", default)));
        await allowances.Claim("person", BookShelf.Catalog, "a", default);
        // The shelves are counted apart, and so are people.
        foreach (var book in new[] { "1", "2", "3" }) await allowances.Claim("person", BookShelf.Personal, book, default);
        Assert.Equal("PERSONAL_BOOK_LIMIT", await Refusal(() => allowances.Claim("person", BookShelf.Personal, "4", default)));
        await allowances.Claim("someone-else", BookShelf.Catalog, "d", default);
    }

    [LocalDynamoFact]
    public async Task ConcurrentClaimsNeverExceedTheLimit()
    {
        await using var local = new LocalDynamo();
        var allowances = Create(local, await local.Create("account", "id"));
        var results = await Task.WhenAll(Enumerable.Range(0, 8).Select(async index =>
        {
            try { await allowances.Claim("person", BookShelf.Personal, $"book-{index}", default); return true; }
            catch (CloudException) { return false; }
        }));
        Assert.Equal(3, results.Count(taken => taken));
    }

    [LocalDynamoFact]
    public async Task PremiumTakesNoPlacesAndEndsWithItsExpiry()
    {
        await using var local = new LocalDynamo();
        var allowances = Create(local, await local.Create("account", "id"));
        var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        await allowances.SetEntitlement("person", new PremiumEntitlement { Source = EntitlementSource.Grant, ExpiresAt = now + 3600 }, default);
        foreach (var book in new[] { "a", "b", "c", "d" }) await allowances.Claim("person", BookShelf.Catalog, book, default);
        Assert.Equal(0, (await allowances.Status("person", BookShelf.Catalog, default)).Used);
        await allowances.SetEntitlement("person", new PremiumEntitlement { Source = EntitlementSource.Grant, ExpiresAt = now - 1 }, default);
        Assert.False(await allowances.IsPremium("person", default));
        foreach (var book in new[] { "a", "b", "c" }) await allowances.Claim("person", BookShelf.Catalog, book, default);
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => allowances.Claim("person", BookShelf.Catalog, "d", default)));
    }

    [LocalDynamoFact]
    public async Task AccountsSeeOnlyCatalogJobsAndDownloadOnlyClaimedBooks()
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
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => BookFunctions.AuthorizeJob(access, ready, true, default)));
        await access.Claim("book", default);
        await BookFunctions.AuthorizeJob(access, ready, true, default);
        // A failed import gives the place back.
        await BookFunctions.AuthorizeJob(access, Job(BookJobKind.CatalogImport, BookJobStatus.Failed), false, default);
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => BookFunctions.AuthorizeJob(access, ready, true, default)));
        await BookFunctions.AuthorizeJob(new CatalogBookAccess(new AccountAccess("op", true, "op"), Create(local, "unused")), Job(null, BookJobStatus.Failed), true, default);
    }

    [LocalDynamoFact]
    public async Task ImportTakesAPlaceBeforeQueueingAndDoesNotRestartFailures()
    {
        await using var local = new LocalDynamo();
        var allowances = Create(local, await local.Create("account", "id"));
        var catalogTable = await local.Create("catalog", "generation", "id");
        var jobsTable = await local.Create("books", "owner", "job_id");
        var jobs = new BookRepository(local.Client, jobsTable, TimeProvider.System);
        using var s3 = new AmazonS3Client(new AnonymousAWSCredentials(), RegionEndpoint.EUNorth1);
        var api = new CatalogApi(local.Client, catalogTable, jobs, s3, "library");
        await CatalogSeed.Publish(local.Client, catalogTable, "one", "two", "three", "four");
        var access = new CatalogBookAccess(new AccountAccess("user", false, "person"), allowances);
        Task<object> Import(string id) => api.Handle(Request("POST /v1/catalog/books/{id}/import", id), access, default);

        var first = Assert.IsType<BookJobView>(await Import("one"));
        Assert.Equal(BookJobStatus.Queued, first.Status);
        await Import("two");
        await Import("three");
        Assert.Equal("CATALOG_BOOK_LIMIT", await Refusal(() => Import("four")));
        Assert.Null(await jobs.Find(CatalogApi.ImportJobId("four", CatalogSeed.Version), default));

        await jobs.Change(await jobs.Get(first.JobId, default), BookJobStatus.Failed, 0, null, default);
        Assert.Equal(BookJobStatus.Failed, Assert.IsType<BookJobView>(await Import("one")).Status);
        await Import("four");
        Assert.Equal("OPERATOR_REQUIRED", await Refusal(() => api.Handle(Request("POST /v1/catalog/refresh"), access, default)));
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
