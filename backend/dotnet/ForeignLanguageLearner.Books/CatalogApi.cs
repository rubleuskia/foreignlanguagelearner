using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using Amazon.DynamoDBv2;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

/// <summary>The caller's right to import catalog books: the operator has no limit, other accounts take a free place per book.</summary>
internal interface ICatalogImportAccess
{
    bool IsOperator { get; }
    /// <summary>Takes a place for the book, or throws when none is left. Repeating it for the same book is free.</summary>
    Task Claim(string book, CancellationToken cancellation);
    /// <summary>Gives the place back after an import that failed.</summary>
    Task Release(string book, CancellationToken cancellation);
}

internal sealed partial class CatalogApi(IAmazonDynamoDB dynamo, string table, BookRepository jobs, IAmazonS3 s3, string library)
{
    internal const string Pipeline = "wl-chapters-v1";
    private readonly CatalogRepository catalog = new(dynamo, table);

    /// <summary>Handles a catalog route and returns its response document.</summary>
    public async Task<object> Handle(CloudRequest request, ICatalogImportAccess access, CancellationToken cancellation)
    {
        if (request.Route == "POST /v1/catalog/refresh")
            return access.IsOperator ? BookJobView.From(await AdmitRefresh(jobs, cancellation)) : throw new CloudException("OPERATOR_REQUIRED", 403);
        if (request.Route == "GET /v1/catalog/books") return await Page(request.Query("cursor"), cancellation);
        var id = request.Path("id") ?? "";
        if (!BookId().IsMatch(id)) throw new CloudException("NOT_FOUND", 404);
        var generation = await catalog.ActiveGeneration(cancellation) ?? throw new CloudException("NOT_FOUND", 404);
        var book = await catalog.Get(generation, id, cancellation) ?? throw new CloudException("NOT_FOUND", 404);
        var version = book.SourceVersion;
        var jobId = ImportJobId(id, version);
        switch (request.Route)
        {
            case "GET /v1/catalog/books/{id}":
                return new CatalogBookDetail
                {
                    Id = book.Id, Title = book.Title, Language = book.Language, Author = book.Author, Genres = book.Genres, Shelves = book.Shelves,
                    CoverUrl = book.CoverUrl, Duration = book.Duration, Excerpt = book.Excerpt, ChapterCount = book.ChapterCount,
                    ParentId = book.ParentId, ParentTitle = book.ParentTitle, SourceUrl = book.SourceUrl, SourceVersion = book.SourceVersion,
                    Chapters = book.Source.Tracks.Select(track => track.Title).ToArray(),
                };
            case "GET /v1/catalog/books/{id}/import":
                if (await jobs.Find(jobId, cancellation) is not { } result) return new NoImportJob(null);
                if (result.Status == BookJobStatus.Failed) await access.Release(id, cancellation);
                return BookJobView.From(result);
            case "POST /v1/catalog/books/{id}/import":
                await access.Claim(id, cancellation);
                var previous = await jobs.Find(jobId, cancellation);
                // Only the operator restarts a failed import: other accounts could otherwise run paid compute on it again and again.
                var restart = previous is not null && previous.Status.IsTerminal() && (access.IsOperator || previous.Status.IsSuccess()) &&
                    !await HasResult(previous, cancellation);
                var title = string.Concat(book.Title.EnumerateRunes().Take(200).Select(rune => rune.ToString()));
                var admitted = await jobs.AdmitCatalog(jobId, new CatalogAdmission
                {
                    Kind = BookJobKind.CatalogImport, Title = title, Language = "pl", CatalogId = id, SourceVersion = version, SourceBook = book,
                    Pipeline = Pipeline,
                }, restart, cancellation);
                if (admitted.Status == BookJobStatus.Failed) await access.Release(id, cancellation);
                return BookJobView.From(admitted);
            default:
                throw new CloudException("NOT_FOUND", 404);
        }
    }

    private async Task<CatalogPage> Page(string? cursor, CancellationToken cancellation)
    {
        string? after = null;
        string? generation;
        if (cursor is { Length: > 0 })
        {
            var match = Cursor().Match(cursor);
            if (!match.Success) throw new CloudException("INVALID_CURSOR");
            generation = match.Groups[1].Value;
            after = match.Groups[2].Value;
        }
        else generation = await catalog.ActiveGeneration(cancellation);
        if (generation is null) return new CatalogPage([], null);
        var (books, next) = await catalog.Page(generation, after, cancellation);
        return new CatalogPage(books.Select(CatalogBookView.From).ToArray(), next is null ? null : $"{generation}:{next}");
    }

    private async Task<bool> HasResult(BookJob row, CancellationToken cancellation)
    {
        if (!row.Status.IsSuccess() || row.Result is not { Key: { } key, VersionId: { } version }) return false;
        try
        {
            await s3.GetObjectMetadataAsync(new GetObjectMetadataRequest { BucketName = library, Key = key, VersionId = version }, cancellation);
            return true;
        }
        catch (AmazonS3Exception error) when (error.StatusCode is HttpStatusCode.NotFound or HttpStatusCode.MethodNotAllowed) { return false; }
    }

    internal static readonly string RefreshId = Sha("catalog-refresh");

    /// <summary>The deterministic import job of a catalog book's source version.</summary>
    internal static string ImportJobId(string bookId, string sourceVersion) => Sha($"{bookId}:{sourceVersion}:{Pipeline}");

    /// <summary>The single shared refresh job: a running refresh is joined, a finished one is restarted.</summary>
    internal static Task<BookJob> AdmitRefresh(BookRepository jobs, CancellationToken cancellation) =>
        jobs.AdmitCatalog(RefreshId, new CatalogAdmission { Kind = BookJobKind.CatalogRefresh, Title = "Wolne Lektury catalog", Language = "pl" },
            restart: true, cancellation);

    /// <summary>
    /// An import found its source gone or changed, so the catalog is probably stale (the provider moved its media once already).
    /// Queue a refresh unless one is running or finished within <paramref name="interval"/>: a book the provider really removed
    /// must not make every retry walk the whole catalog again.
    /// </summary>
    internal static async Task<bool> RefreshStaleCatalog(BookRepository jobs, TimeSpan interval, CancellationToken cancellation)
    {
        if (await jobs.Find(RefreshId, cancellation) is { } previous &&
            (!previous.Status.IsTerminal() || jobs.Now - previous.UpdatedAt < interval.TotalSeconds))
            return false;
        await AdmitRefresh(jobs, cancellation);
        return true;
    }

    private static string Sha(string value) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(value)));

    [GeneratedRegex(@"\A[a-z0-9-]{1,120}\z")]
    private static partial Regex BookId();
    [GeneratedRegex(@"\A([a-f0-9]{32}):([a-z0-9-]{1,120})\z")]
    private static partial Regex Cursor();
}
