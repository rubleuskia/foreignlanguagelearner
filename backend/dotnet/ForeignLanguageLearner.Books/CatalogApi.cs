using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using Amazon.DynamoDBv2;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

/// <summary>
/// The caller's right to catalog books. The operator has no limit and may start cloud alignment; other accounts add the books of their
/// choice within the limits of their plan and get only books whose alignment is already prepared.
/// </summary>
internal interface ICatalogImportAccess
{
    bool IsOperator { get; }
    /// <summary>Adds a prepared book to the account for good, or throws when the plan has no place left. Repeating it changes nothing.</summary>
    Task Claim(string book, bool takesPlace, CancellationToken cancellation);
    /// <summary>Throws unless the account has added this book.</summary>
    Task RequireDownload(string book, CancellationToken cancellation);
}

internal sealed partial class CatalogApi(IAmazonDynamoDB dynamo, string table, BookRepository jobs, IAmazonS3 s3, string library,
    CatalogSettings settings, int workerLimit = 1, Action<string>? log = null)
{
    internal const string Pipeline = "wl-chapters-v1";
    private readonly CatalogRepository catalog = new(dynamo, table);

    /// <summary>Handles a catalog route and returns its response document.</summary>
    public async Task<object> Handle(CloudRequest request, ICatalogImportAccess access, CancellationToken cancellation)
    {
        if (request.Route == "POST /v1/catalog/refresh")
            return access.IsOperator ? BookJobView.From(await AdmitRefresh(jobs, cancellation)) : throw new CloudException("OPERATOR_REQUIRED", 403);
        if (request.Route == "GET /v1/catalog/books") return await Page(request.Query("cursor"), access.IsOperator, cancellation);
        if (request.Route == "POST /v1/catalog/recognize") return await Recognize(request.Body(65536), cancellation);
        var id = request.Path("id") ?? "";
        if (!BookId().IsMatch(id)) throw new CloudException("NOT_FOUND", 404);
        var generation = await catalog.ActiveGeneration(cancellation) ?? throw new CloudException("NOT_FOUND", 404);
        var book = await catalog.Get(generation, id, cancellation) ?? throw new CloudException("NOT_FOUND", 404);
        var version = book.SourceVersion;
        var jobId = ImportJobId(id, version);
        switch (request.Route)
        {
            case "GET /v1/catalog/books/{id}":
                return Detail(book);
            case "GET /v1/catalog/books/{id}/import":
                return await jobs.Find(jobId, cancellation) is { } result
                    ? await new BookQueue(jobs, workerLimit).View(result, cancellation) : new NoImportJob(null);
            case "POST /v1/catalog/books/{id}/import":
                var previous = await jobs.Find(jobId, cancellation);
                var ready = previous is not null && await HasResult(previous, cancellation);
                if (!access.IsOperator)
                {
                    // Cloud alignment of a catalog book is paid compute, so only the operator starts it.
                    if (!ready) throw new CloudException("BOOK_NOT_PREPARED", 409);
                    await access.Claim(id, settings.Plan.TakesPlace(book.Duration), cancellation);
                    return BookJobView.From(previous!);
                }
                var restart = previous is not null && previous.Status.IsTerminal() && !ready;
                var title = string.Concat(book.Title.EnumerateRunes().Take(200).Select(rune => rune.ToString()));
                var admitted = await jobs.AdmitCatalog(jobId, new CatalogAdmission
                {
                    Kind = BookJobKind.CatalogImport, Title = title, Language = "pl", CatalogId = id, SourceVersion = version, SourceBook = book,
                    Pipeline = Pipeline,
                }, restart, cancellation);
                return await new BookQueue(jobs, workerLimit).View(admitted, cancellation);
            default:
                throw new CloudException("NOT_FOUND", 404);
        }
    }

    /// <summary>The routes without sign-in: the books any account may take, as metadata only. Taking one needs an account.</summary>
    public async Task<object> HandlePublic(CloudRequest request, CancellationToken cancellation)
    {
        if (request.Route == PublicBooks) return await Page(request.Query("cursor"), unprepared: false, cancellation);
        var id = request.Path("id") ?? "";
        if (request.Route != PublicBook || !BookId().IsMatch(id)) throw new CloudException("NOT_FOUND", 404);
        var generation = await catalog.ActiveGeneration(cancellation) ?? throw new CloudException("NOT_FOUND", 404);
        var book = await catalog.Get(generation, id, cancellation) ?? throw new CloudException("NOT_FOUND", 404);
        var job = ImportJobId(id, book.SourceVersion);
        if (!(await jobs.Finished([job], cancellation)).Contains(job)) throw new CloudException("NOT_FOUND", 404);
        return Detail(book);
    }

    internal static bool IsPublic(string? route) => route is PublicBooks or PublicBook;

    private const string PublicBooks = "GET /v1/catalog/public-books";
    private const string PublicBook = "GET /v1/catalog/public-books/{id}";

    private CatalogBookDetail Detail(CatalogBook book) => new()
    {
        Id = book.Id, Title = book.Title, Language = book.Language, Author = book.Author, Genres = book.Genres, Shelves = book.Shelves,
        CoverUrl = book.CoverUrl, Duration = book.Duration, Excerpt = book.Excerpt, ChapterCount = book.ChapterCount,
        ParentId = book.ParentId, ParentTitle = book.ParentTitle, SourceUrl = book.SourceUrl, SourceVersion = book.SourceVersion,
        TakesPlace = settings.Plan.TakesPlace(book.Duration), Chapters = book.Source.Tracks.Select(track => track.Title).ToArray(),
    };

    /// <summary>A page of the catalog; without <paramref name="unprepared"/> it holds only books with a finished import, so it may be short.</summary>
    private async Task<CatalogPage> Page(string? cursor, bool unprepared, CancellationToken cancellation)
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
        var first = after is null;
        if (generation is null) return new CatalogPage([], null) { Popular = [], Plan = settings.Plan };
        var (books, next) = await catalog.Page(generation, after, cancellation);
        if (!unprepared)
        {
            var finished = await jobs.Finished(books.Select(book => ImportJobId(book.Id, book.SourceVersion)).ToArray(), cancellation);
            books = books.Where(book => finished.Contains(ImportJobId(book.Id, book.SourceVersion))).ToArray();
        }
        return new CatalogPage(books.Select(book => CatalogBookView.From(book, settings.Plan)).ToArray(), next is null ? null : $"{generation}:{next}")
        {
            Popular = first ? await Popular(generation, cancellation) : null, Plan = first ? settings.Plan : null,
        };
    }

    /// <summary>The popular books of the settings that anyone can add now. A refresh may drop a book, so the others are logged and left out.</summary>
    private async Task<IReadOnlyList<string>> Popular(string generation, CancellationToken cancellation)
    {
        if (settings.Popular.Count == 0) return [];
        var versions = await catalog.SourceVersions(generation, settings.Popular, cancellation);
        var finished = await jobs.Finished(versions.Select(book => ImportJobId(book.Key, book.Value)).ToArray(), cancellation);
        var ready = settings.Popular.ToLookup(id => versions.TryGetValue(id, out var version) && finished.Contains(ImportJobId(id, version)));
        if (ready[false].Any()) log?.Invoke(BookJson.Serialize(new PopularBooksMissingLog([.. ready[false]])));
        return [.. ready[true]];
    }

    /// <summary>
    /// Asked by the app before it uploads own files for alignment, so that a book the catalog already has is offered from there.
    /// The worker checks the uploaded files again, so skipping this request gains nothing.
    /// </summary>
    private async Task<CatalogRecognitionResponse> Recognize(JsonElement body, CancellationToken cancellation)
    {
        CatalogRecognitionRequest request;
        try { request = body.Deserialize<CatalogRecognitionRequest>(BookJson.Exact) ?? throw new CloudException("INVALID_PARAMETER"); }
        catch (JsonException) { throw new CloudException("INVALID_PARAMETER"); }
        if (request.AudioSha256 is not { Count: >= 1 and <= BookPackage.MaxTracks } audio || audio.Any(hash => hash is null || !BookRepository.IsHash(hash)))
            throw new CloudException("INVALID_PARAMETER");
        return new CatalogRecognitionResponse(await new CatalogRecognition(catalog, jobs).Find(audio, cancellation) is { } book
            ? CatalogBookView.From(book, settings.Plan) : null);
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
