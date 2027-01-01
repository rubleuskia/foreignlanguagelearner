using System.Globalization;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

internal sealed partial class WolneLekturySource(HttpClient http)
{
    private const string Host = "https://wolnelektury.pl";

    /// <summary>
    /// Where book files may live. Since 2026-11-25 (fnp/wolnelektury fc8859ef) audio media is served from the project's OVH
    /// Object Storage bucket, while text, EPUB and covers stay under /media/book/ on the main host.
    /// </summary>
    private static readonly string[] MediaPrefixes = [Host + "/media/book/", "https://wolnelektury.s3.waw.io.cloud.ovh.net/book/"];
    private static readonly (string Shelf, string[] Fragments, string[] Exact)[] Genres =
    [
        ("adventure", ["przygod"], ["epos"]),
        ("crime", ["kryminal"], []),
        ("drama", ["dramat", "tragedia", "komedia", "tragifarsa"], []),
        ("essays", ["esej", "rozprawa", "traktat", "pamiętnik", "reportaż", "list", "kazanie", "akt prawny"], []),
        ("fairy-tales", ["dzieci"], ["baśń", "bajka", "bajka ludowa", "legenda"]),
        ("novels", ["powieść"], ["romans"]),
        ("poetry", ["wiersz", "poemat", "sonet", "pieśń", "fraszka", "tren", "hymn", "ballada", "oda", "sielanka", "epigramat", "anakreontyk", "plankt"], []),
        ("short-stories", [], ["opowiadanie", "nowela", "przypowieść"]),
    ];

    /// <summary>
    /// Tracks the provider lists out of the order of the text, by book: the first file belongs right after the second one.
    /// Checked against the texts on 2026-12-24. A file the provider has renamed or removed is ignored.
    /// </summary>
    private static readonly Dictionary<string, (string File, string After)> MisplacedTracks = new(StringComparer.Ordinal)
    {
        ["ksiega-dzungli"] = ("ksiega-dzungli_005_sziwa-i-konik-polny.mp3", "05-rudyard-kipling-ksiega-dzungli-tumai-przyjaciel-sloni.mp3"),
        ["podroze-guliwera"] = ("podroze-guliwera_013_czesc-druga-rozdzial-piaty.mp3", "podroze-guliwera_014_czesc-druga-rozdzial-czwarty.mp3"),
        ["wells-wehikul-czasu"] = ("wells-wehikul-czasu_001_epilog.mp3", "wells-wehikul-czasu_013_rozdzial-xii.mp3"),
    };

    /// <summary>
    /// Books kept out of the catalog, because their recording does not narrate their text. Checked by listening on 2026-12-31
    /// (docs/BOOK_TIMINGS_2026-12-31.md). A slug leaves this list when the provider has the right recording.
    /// </summary>
    private static readonly HashSet<string> Withdrawn = new(StringComparer.Ordinal)
    {
        "bajki-i-przypowiesci-lew-i-zwierzeta", // another fable of the same name, which "lew-i-zwierzeta" has rightly
        "keff-snajper-poemat-bez-dedykacji", // the song "Blues pod tytułem Snajper"
        "szewczenko-kobziarz", // only the translator's foreword; the poems are books of their own
        "tkaczyszyn-dycki-kamien-pelen-pokarmu", // five poems of the whole collection
    };

    /// <summary>The audiobook listing; entries that are not objects read as <c>null</c>.</summary>
    public async Task<IReadOnlyList<WlListingItem?>> Listing(CancellationToken cancellation)
    {
        using var document = await Json($"{Host}/api/audiobooks/?format=json", cancellation);
        if (document.RootElement is not { ValueKind: JsonValueKind.Array } listing || listing.GetArrayLength() == 0)
            throw new CloudException("INVALID_SOURCE");
        return listing.EnumerateArray().Select(item => item.ValueKind == JsonValueKind.Object ? item.Deserialize<WlListingItem>() : null).ToArray();
    }

    public async Task<WlBookDetail> Detail(string slug, CancellationToken cancellation)
    {
        ValidateSlug(slug);
        using var document = await Json($"{Host}/api/books/{slug}/?format=json", cancellation);
        if (document.RootElement.ValueKind != JsonValueKind.Object) throw new InvalidDataException("Wolne Lektury book detail is not an object");
        return document.RootElement.Deserialize<WlBookDetail>()!;
    }

    public async Task<SourceValidator> Validator(string url, CancellationToken cancellation)
    {
        using var deadline = Timeout(cancellation);
        using var response = await Open(url, HttpMethod.Head, media: true, deadline.Token);
        var etag = Header(response, "ETag");
        return new SourceValidator
        {
            // A file without an ETag is generated per request and carries the time of the request as Last-Modified. Kept here, that time
            // would give the book a new source version at every refresh and orphan its finished alignment.
            Url = url, Etag = etag, Modified = etag.Length > 0 ? Header(response, "Last-Modified") : "", Bytes = response.Content.Headers.ContentLength ?? 0L,
        };
    }

    /// <summary>Attempts at one media file: a dropped connection or a stalled body is retried with a fresh file.</summary>
    internal const int DownloadAttempts = 3;
    /// <summary>Longest wait for the next bytes of a media body. The whole body has no deadline: a long book's mp3 is hundreds of megabytes.</summary>
    internal static TimeSpan ReadIdle { get; set; } = TimeSpan.FromSeconds(60);
    /// <summary>Pause before the second attempt; each later attempt waits one more step.</summary>
    internal static TimeSpan RetryStep { get; set; } = TimeSpan.FromSeconds(2);

    public async Task<(long Bytes, string Sha256)> Download(string url, string path, long limit, SourceValidator? expected, CancellationToken cancellation)
    {
        for (var attempt = 1; ; attempt++)
        {
            try { return await DownloadOnce(url, path, limit, expected, cancellation); }
            catch (Exception error)
            {
                // A partial file never survives: the next attempt needs a fresh path and a failed download leaves nothing behind.
                File.Delete(path);
                if (attempt >= DownloadAttempts || cancellation.IsCancellationRequested || !Transient(error)) throw;
            }
            await Task.Delay(RetryStep * attempt, cancellation);
        }

        static bool Transient(Exception error) => error switch
        {
            CloudException cloud => cloud.Code == "SOURCE_UNAVAILABLE",
            HttpRequestException or IOException or OperationCanceledException => true,
            _ => false,
        };
    }

    private async Task<(long Bytes, string Sha256)> DownloadOnce(string url, string path, long limit, SourceValidator? expected, CancellationToken cancellation)
    {
        using var deadline = Timeout(cancellation);
        using var response = await Open(url, HttpMethod.Get, media: true, deadline.Token);
        if (expected is { Etag.Length: > 0 })
        {
            Check(expected.Etag, "ETag");
            Check(expected.Modified, "Last-Modified");
        }
        // Without an ETag the file is generated per request (the EPUB of a text-only book): its Last-Modified is the time of the
        // request, so only its length can show a changed source.
        else if (expected is { Bytes: > 0 } && response.Content.Headers.ContentLength is { } length && length != expected.Bytes)
            throw new CloudException("SOURCE_CHANGED", 409);
        // The 15-second deadline covers the response headers only; the body is bounded by the idle time between reads.
        await using var input = await response.Content.ReadAsStreamAsync(cancellation);
        return await Copy(input, path, limit, response.Content.Headers.ContentLength, cancellation, ReadIdle);

        void Check(string? expectedValue, string header)
        {
            if (expectedValue is { Length: > 0 } value && Header(response, header) != value)
                throw new CloudException("SOURCE_CHANGED", 409);
        }
    }

    public static async Task<(long Bytes, string Sha256)> Copy(Stream input, string path, long limit, long? declared, CancellationToken cancellation,
        TimeSpan? idle = null)
    {
        using var stall = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        if (declared > limit) throw new CloudException("INPUT_TOO_LARGE", 413);
        await using var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None, 128 * 1024, FileOptions.Asynchronous);
        using var digest = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        var buffer = new byte[128 * 1024];
        long length = 0;
        while (true)
        {
            if (idle is { } wait) stall.CancelAfter(wait);
            var read = await input.ReadAsync(buffer, stall.Token);
            if (read == 0) break;
            length += read;
            if (length > limit) throw new CloudException("INPUT_TOO_LARGE", 413);
            digest.AppendData(buffer, 0, read);
            await output.WriteAsync(buffer.AsMemory(0, read), cancellation);
        }
        if (length == 0 || (declared is > 0 && declared != length)) throw new CloudException("SOURCE_UNAVAILABLE", 409);
        return (length, Convert.ToHexStringLower(digest.GetHashAndReset()));
    }

    /// <summary>The catalog record of a provider book, or null when the book is withdrawn or not a Polish audiobook with a text.</summary>
    public static CatalogBook? Normalize(string slug, WlBookDetail detail, IReadOnlyList<SourceValidator>? validators = null)
    {
        if (Withdrawn.Contains(slug) || detail.Language != "pol" || detail.Preview) return null;
        var tracks = new List<CatalogTrack>();
        var media = detail.Media ?? [];
        for (var index = 0; index < media.Count; index++)
        {
            if (media[index] is not { Type: "mp3" } item) continue;
            var url = Required(item.Url, "media url");
            CheckedUrl(url, media: true);
            // The provider lists some files twice; the narration has them once.
            if (tracks.Exists(track => track.Url == url)) continue;
            tracks.Add(new CatalogTrack
            {
                Url = url, Title = item.HasName ? item.Name : (index + 1).ToString(CultureInfo.InvariantCulture),
                Artist = item.HasArtist ? item.Artist : "", Director = item.HasDirector ? item.Director : "",
            });
        }
        RestoreTextOrder(slug, tracks);
        var txt = detail.Txt;
        var text = string.IsNullOrEmpty(txt) ? detail.Epub : txt;
        if (tracks.Count == 0 || string.IsNullOrEmpty(text)) return null;
        CheckedUrl(text, media: true);
        var parent = detail.Parent;
        var genres = Names(detail.Genres);
        var lower = genres.Select(genre => genre.ToLowerInvariant()).ToArray();
        var shelves = Genres.Where(group => lower.Any(genre => group.Exact.Contains(genre, StringComparer.Ordinal) ||
            // From the start of a word: "przypowieść", a parable, is not a "powieść".
            group.Fragments.Any(fragment => genre.Split(' ').Any(word => word.StartsWith(fragment, StringComparison.Ordinal))))).Select(group => group.Shelf).ToArray();
        var source = new CatalogSource
        {
            Slug = slug, Text = text, TextFormat = string.IsNullOrEmpty(txt) ? "epub" : "txt", Tracks = tracks, Validators = validators ?? [],
        };
        var excerpt = WebUtility.HtmlDecode(Tags().Replace(detail.FragmentData?.Html ?? "", ""));
        return new CatalogBook
        {
            Id = Identity(slug), Title = Required(detail.Title, "title"), Language = "pl", Author = string.Join(", ", Names(detail.Authors)),
            Genres = genres, Shelves = shelves.Length == 0 ? ["other"] : shelves,
            CoverUrl = string.IsNullOrEmpty(detail.SimpleCover) ? detail.Cover : detail.SimpleCover,
            Duration = detail.HasAudioLength ? detail.AudioLength : "", ChapterCount = tracks.Count,
            ParentId = parent is { IsEmpty: false } ? Identity(Required(parent.Slug, "parent slug")) : null, ParentTitle = parent?.Title,
            SourceUrl = Required(detail.Url, "url"), Excerpt = string.Concat(excerpt.EnumerateRunes().Take(2000).Select(rune => rune.ToString())),
            SourceVersion = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(source), spaced: true), Source = source,
        };
    }

    private static void RestoreTextOrder(string slug, List<CatalogTrack> tracks)
    {
        if (!MisplacedTracks.TryGetValue(slug, out var move)) return;
        var from = tracks.FindIndex(track => track.Url.EndsWith("/" + move.File, StringComparison.Ordinal));
        if (from < 0 || !tracks.Exists(track => track.Url.EndsWith("/" + move.After, StringComparison.Ordinal))) return;
        var misplaced = tracks[from];
        tracks.RemoveAt(from);
        tracks.Insert(tracks.FindIndex(track => track.Url.EndsWith("/" + move.After, StringComparison.Ordinal)) + 1, misplaced);
    }

    /// <summary>A provider API response; <c>null</c> is not a valid answer, malformed JSON throws <see cref="JsonException"/>.</summary>
    private async Task<JsonDocument> Json(string url, CancellationToken cancellation)
    {
        using var deadline = Timeout(cancellation);
        using var response = await Open(url, HttpMethod.Get, media: false, deadline.Token);
        var bytes = await CloudHttp.ReadBounded(response.Content, 16_000_000, deadline.Token);
        var document = JsonDocument.Parse(bytes);
        if (document.RootElement.ValueKind != JsonValueKind.Null) return document;
        document.Dispose();
        throw new CloudException("INVALID_SOURCE");
    }

    private async Task<HttpResponseMessage> Open(string source, HttpMethod method, bool media, CancellationToken cancellation)
    {
        var url = CheckedUrl(source, media);
        for (var redirects = 0; redirects < 5; redirects++)
        {
            using var request = new HttpRequestMessage(method, url);
            request.Headers.UserAgent.ParseAdd("ForeignLanguageLearner/1 (Wolne Lektury catalog)");
            request.Headers.Accept.ParseAdd(media ? "*/*" : "application/json");
            var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, cancellation);
            if (response.IsSuccessStatusCode) return response;
            using (response)
            {
                if (response.StatusCode is HttpStatusCode.NotFound or HttpStatusCode.Gone) throw new CloudException("SOURCE_UNAVAILABLE", 409);
                if (response.StatusCode is not (HttpStatusCode.MovedPermanently or HttpStatusCode.Found or HttpStatusCode.SeeOther or
                    HttpStatusCode.TemporaryRedirect or HttpStatusCode.PermanentRedirect) || response.Headers.Location is not { } location)
                    throw new HttpRequestException("Wolne Lektury request failed", null, response.StatusCode);
                url = CheckedUrl(location.IsAbsoluteUri ? location.OriginalString : new Uri(url, location).AbsoluteUri, media);
            }
        }
        throw new HttpRequestException("Wolne Lektury exceeded the redirect limit");
    }

    internal static Uri CheckedUrl(string text, bool media)
    {
        var prefix = (media ? MediaPrefixes : [Host + "/api/"]).FirstOrDefault(value => text.StartsWith(value, StringComparison.Ordinal));
        if (prefix is null || !Uri.TryCreate(text, UriKind.Absolute, out var url) || url.Fragment.Length != 0 ||
            (media && text.Contains('?', StringComparison.Ordinal)))
            throw new CloudException("INVALID_SOURCE");
        var path = text.AsSpan(prefix.IndexOf('/', "https://".Length));
        var query = path.IndexOf('?');
        if (query >= 0) path = path[..query];
        if (path.Contains('%') || path.Contains('\\') || path.Contains("..", StringComparison.Ordinal) || path.Contains('#') ||
            path.Contains('\r') || path.Contains('\n') || path.Contains('\t') || url.UserInfo.Length != 0)
            throw new CloudException("INVALID_SOURCE");
        return url;
    }

    private static CancellationTokenSource Timeout(CancellationToken cancellation)
    {
        var token = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        token.CancelAfter(TimeSpan.FromSeconds(15));
        return token;
    }

    private static string Header(HttpResponseMessage response, string name) =>
        (response.Headers.TryGetValues(name, out var values) || response.Content.Headers.TryGetValues(name, out values)) ? values.FirstOrDefault() ?? "" : "";
    private static string[] Names(IReadOnlyList<WlName?>? values) =>
        values?.OfType<WlName>().Select(value => Required(value.Name, "name")).ToArray() ?? [];
    private static string Required(string? value, string field) => value ?? throw new InvalidDataException($"Wolne Lektury field {field} is missing");

    private static string Identity(string slug)
    {
        ValidateSlug(slug);
        var digest = Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(slug)));
        return $"wl-{slug[..Math.Min(slug.Length, 96)].TrimEnd('-')}-{digest[..8]}";
    }

    private static void ValidateSlug(string slug)
    {
        if (!Slug().IsMatch(slug)) throw new CloudException("INVALID_SOURCE");
    }

    [GeneratedRegex(@"\A[a-z0-9-]+\z")]
    private static partial Regex Slug();
    [GeneratedRegex("<[^>]*>")]
    private static partial Regex Tags();
}
