using System.Globalization;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.PrivateCloud;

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

    public async Task<JsonArray> Listing(CancellationToken cancellation) =>
        await Json($"{Host}/api/audiobooks/?format=json", cancellation) is JsonArray { Count: > 0 } listing
            ? listing : throw new CloudException("INVALID_SOURCE");

    public async Task<JsonObject> Detail(string slug, CancellationToken cancellation)
    {
        ValidateSlug(slug);
        return (await Json($"{Host}/api/books/{slug}/?format=json", cancellation)).AsObject();
    }

    public async Task<JsonObject> Validator(string url, CancellationToken cancellation)
    {
        using var deadline = Timeout(cancellation);
        using var response = await Open(url, HttpMethod.Head, media: true, deadline.Token);
        return new JsonObject
        {
            ["url"] = url,
            ["etag"] = Header(response, "ETag"),
            ["modified"] = Header(response, "Last-Modified"),
            ["bytes"] = response.Content.Headers.ContentLength ?? 0L,
        };
    }

    public async Task<(long Bytes, string Sha256)> Download(string url, string path, long limit, JsonObject? expected, CancellationToken cancellation)
    {
        using var deadline = Timeout(cancellation);
        using var response = await Open(url, HttpMethod.Get, media: true, deadline.Token);
        Check("etag", "ETag");
        Check("modified", "Last-Modified");
        await using var input = await response.Content.ReadAsStreamAsync(deadline.Token);
        return await Copy(input, path, limit, response.Content.Headers.ContentLength, deadline.Token);

        void Check(string name, string header)
        {
            if (expected?[name]?.ToString() is { Length: > 0 } value && Header(response, header) != value)
                throw new CloudException("SOURCE_CHANGED", 409);
        }
    }

    public static async Task<(long Bytes, string Sha256)> Copy(Stream input, string path, long limit, long? declared, CancellationToken cancellation)
    {
        if (declared > limit) throw new CloudException("INPUT_TOO_LARGE", 413);
        await using var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None, 128 * 1024, FileOptions.Asynchronous);
        using var digest = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        var buffer = new byte[128 * 1024];
        long length = 0;
        while (true)
        {
            var read = await input.ReadAsync(buffer, cancellation);
            if (read == 0) break;
            length += read;
            if (length > limit) throw new CloudException("INPUT_TOO_LARGE", 413);
            digest.AppendData(buffer, 0, read);
            await output.WriteAsync(buffer.AsMemory(0, read), cancellation);
        }
        if (length == 0 || (declared is > 0 && declared != length)) throw new CloudException("SOURCE_UNAVAILABLE", 409);
        return (length, Convert.ToHexStringLower(digest.GetHashAndReset()));
    }

    public static JsonObject? Normalize(string slug, JsonObject detail, JsonArray? validators = null)
    {
        if (detail["language"]?.ToString() != "pol" || Truthy(detail["preview"])) return null;
        var tracks = new JsonArray();
        var media = detail["media"]?.AsArray() ?? new JsonArray();
        for (var index = 0; index < media.Count; index++)
        {
            if (media[index] is not JsonObject item || item["type"]?.ToString() != "mp3") continue;
            var url = item.Text("url");
            CheckedUrl(url, media: true);
            tracks.Add(new JsonObject
            {
                ["url"] = url, ["title"] = Truthy(item["name"]) ? item.Copy("name") : JsonValue.Create((index + 1).ToString(CultureInfo.InvariantCulture)),
                ["artist"] = item.ContainsKey("artist") ? item.Copy("artist") : JsonValue.Create(""),
                ["director"] = item.ContainsKey("director") ? item.Copy("director") : JsonValue.Create(""),
            });
        }
        var txt = detail["txt"]?.ToString();
        var text = string.IsNullOrEmpty(txt) ? detail["epub"]?.ToString() : txt;
        if (tracks.Count == 0 || string.IsNullOrEmpty(text)) return null;
        CheckedUrl(text, media: true);
        var parent = detail["parent"] as JsonObject;
        var genres = Names(detail, "genres");
        var lower = genres.Select(genre => genre.ToLowerInvariant()).ToArray();
        var shelves = Genres.Where(group => lower.Any(genre => group.Exact.Contains(genre, StringComparer.Ordinal) ||
            group.Fragments.Any(fragment => genre.Contains(fragment, StringComparison.Ordinal)))).Select(group => group.Shelf).ToArray();
        var source = new JsonObject
        {
            ["slug"] = slug, ["text"] = text, ["textFormat"] = string.IsNullOrEmpty(txt) ? "epub" : "txt",
            ["tracks"] = tracks, ["validators"] = validators?.DeepClone() ?? new JsonArray(),
        };
        var excerpt = WebUtility.HtmlDecode(Tags().Replace(detail["fragment_data"]?["html"]?.ToString() ?? "", ""));
        return new JsonObject
        {
            ["id"] = Identity(slug), ["title"] = detail.Text("title"), ["language"] = "pl", ["author"] = string.Join(", ", Names(detail, "authors")),
            ["genres"] = Strings(genres), ["shelves"] = Strings(shelves.Length == 0 ? ["other"] : shelves),
            ["coverURL"] = Truthy(detail["simple_cover"]) ? detail.Copy("simple_cover") : detail.Copy("cover"),
            ["duration"] = detail.ContainsKey("audio_length") ? detail.Copy("audio_length") : JsonValue.Create(""), ["chapterCount"] = tracks.Count,
            ["parentID"] = parent is { Count: > 0 } ? Identity(parent.Text("slug")) : null, ["parentTitle"] = parent?.Copy("title"),
            ["sourceURL"] = detail.Text("url"), ["excerpt"] = string.Concat(excerpt.EnumerateRunes().Take(2000).Select(rune => rune.ToString())),
            ["sourceVersion"] = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(source), spaced: true), ["source"] = source,
        };
    }

    private async Task<JsonNode> Json(string url, CancellationToken cancellation)
    {
        using var deadline = Timeout(cancellation);
        using var response = await Open(url, HttpMethod.Get, media: false, deadline.Token);
        var bytes = await CloudHttp.ReadBounded(response.Content, 16_000_000, deadline.Token);
        return JsonNode.Parse(bytes) ?? throw new CloudException("INVALID_SOURCE");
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
    private static string[] Names(JsonObject detail, string field) => detail[field]?.AsArray().OfType<JsonObject>().Select(value => value.Text("name")).ToArray() ?? [];
    private static JsonArray Strings(string[] values) => new(values.Select(value => (JsonNode?)JsonValue.Create(value)).ToArray());
    private static bool Truthy(JsonNode? value) => value is not null && value.GetValueKind() switch
    {
        JsonValueKind.False or JsonValueKind.Null => false,
        JsonValueKind.True => true,
        JsonValueKind.String => value.GetValue<string>().Length != 0,
        JsonValueKind.Number => value.ToString() != "0",
        JsonValueKind.Object => value.AsObject().Count != 0,
        JsonValueKind.Array => value.AsArray().Count != 0,
        _ => false,
    };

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
