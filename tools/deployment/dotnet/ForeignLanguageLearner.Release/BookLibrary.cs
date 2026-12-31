using System.Globalization;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal static partial class BookLibrary
{
    public static async Task<int> Prepare(string source, string output, string metadata)
    {
        var details = JsonSerializer.Deserialize<Dictionary<string, BookMetadata>>(await File.ReadAllTextAsync(metadata))
            ?? throw new InvalidDataException("Missing book library metadata");
        var books = new List<CatalogBook>();
        var uploads = new List<CatalogUpload>();
        var ids = new HashSet<string>(StringComparer.Ordinal);
        long total = 0;
        var files = Directory.EnumerateDirectories(source)
            .SelectMany(directory => Directory.EnumerateFiles(directory, "*.book.zip"))
            .Order(StringComparer.Ordinal);
        foreach (var file in files)
        {
            var id = Path.GetFileName(Path.GetDirectoryName(file))!;
            if (!StableId().IsMatch(id)) throw new ArgumentException($"Invalid stable catalog ID: {id}");
            if (!ids.Add(id)) throw new InvalidDataException($"Duplicate catalog ID: {id}");
            await using var raw = File.OpenRead(file);
            BookManifest manifest;
            string fingerprint;
            using (var zip = new ZipArchive(raw, ZipArchiveMode.Read, leaveOpen: true))
            {
                foreach (var entry in zip.Entries)
                {
                    await using var content = entry.Open();
                    await content.CopyToAsync(Stream.Null);
                }
                await using var manifestStream = Entry(zip, "manifest.json").Open();
                manifest = await JsonSerializer.DeserializeAsync<BookManifest>(manifestStream) ?? throw new InvalidDataException($"Missing manifest in {file}");
                if (manifest.Tracks is not { Count: > 0 } tracks || manifest.Transcript is not { Length: > 0 } text)
                    throw new InvalidDataException($"Incomplete book: {file}");
                using var reader = new StreamReader(Entry(zip, text).Open(), new UTF8Encoding(false, true), detectEncodingFromByteOrderMarks: false);
                var canonical = (await reader.ReadToEndAsync()).Replace("\uFEFF", "", StringComparison.Ordinal).Normalize();
                var normalized = Spaces().Replace(canonical, " ").Trim(' ');
                // The XML of Wolne Lektury ends a line of verse with a slash; the reader would show it, and it would get into saved phrases.
                if (VerseMark().Match(normalized) is { Success: true } mark)
                    throw new InvalidDataException($"Verse line mark in the text of {file}: {mark.Value}");
                var identity = normalized + "\0" + string.Join('\0', tracks.Select(track => Field(track.Id, "id")));
                fingerprint = Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(identity)));
            }
            raw.Position = 0;
            var digest = Convert.ToHexStringLower(await SHA256.HashDataAsync(raw));
            var key = $"library/books/{id}/{digest}.zip";
            var known = details.GetValueOrDefault(id);
            books.Add(new CatalogBook
            {
                Id = id, Title = Field(manifest.Title, "title"), Language = Field(manifest.SourceLanguage, "sourceLanguage"),
                Bytes = raw.Length, Sha256 = digest, Key = key, ChapterCount = manifest.Tracks.Count, ContentFingerprint = fingerprint,
                Author = known?.Author, AuthorInfo = known?.AuthorInfo, AuthorUrl = known?.AuthorUrl, CoverName = known?.CoverName, CoverUrl = known?.CoverUrl,
            });
            uploads.Add(new CatalogUpload(Path.GetFullPath(file), key));
            total += raw.Length;
        }
        if (books.Count == 0) throw new InvalidDataException("No complete book archives found");
        Directory.CreateDirectory(output);
        var format = new JsonSerializerOptions { WriteIndented = true };
        await File.WriteAllTextAsync(Path.Combine(output, "uploads.json"), JsonSerializer.Serialize(uploads, format));
        await File.WriteAllTextAsync(Path.Combine(output, "catalog.json"), JsonSerializer.Serialize(new Catalog(1, books), format));
        Console.WriteLine($"Validated {books.Count} books, {total.ToString("N0", CultureInfo.InvariantCulture)} bytes");
        return 0;
    }

    private static ZipArchiveEntry Entry(ZipArchive zip, string name) =>
        zip.GetEntry(name) ?? throw new InvalidDataException($"Missing book archive entry {name}");

    private static string Field(string? value, string name) => value ?? throw new InvalidDataException($"Missing book manifest field {name}");

    [GeneratedRegex(@"\A[a-z0-9-]{1,120}\z", RegexOptions.CultureInvariant)]
    private static partial Regex StableId();

    [GeneratedRegex(@"[^\s/]+/(?=\s|\z)", RegexOptions.CultureInvariant)]
    private static partial Regex VerseMark();

    [GeneratedRegex(@"[\s\u001C-\u001F]+", RegexOptions.CultureInvariant)]
    private static partial Regex Spaces();
}

/// <summary>The fields of a packaged book's <c>manifest.json</c> that the catalog uses.</summary>
internal sealed record BookManifest
{
    [JsonPropertyName("title")] public string? Title { get; init; }
    [JsonPropertyName("sourceLanguage")] public string? SourceLanguage { get; init; }
    [JsonPropertyName("transcript")] public string? Transcript { get; init; }
    [JsonPropertyName("tracks")] public IReadOnlyList<BookTrack>? Tracks { get; init; }
}

internal sealed record BookTrack([property: JsonPropertyName("id")] string? Id);

/// <summary>An entry of <c>App/Resources/BookLibraryMetadata.json</c>; only the presentation fields are copied into the catalog.</summary>
internal sealed record BookMetadata
{
    [JsonPropertyName("author")] public string? Author { get; init; }
    [JsonPropertyName("authorInfo")] public IReadOnlyDictionary<string, string>? AuthorInfo { get; init; }
    [JsonPropertyName("authorURL")] public string? AuthorUrl { get; init; }
    [JsonPropertyName("coverName")] public string? CoverName { get; init; }
    [JsonPropertyName("coverURL")] public string? CoverUrl { get; init; }
}

/// <summary><c>catalog.json</c> uploaded with the book library. Property order is the file format.</summary>
internal sealed record Catalog(
    [property: JsonPropertyName("schema_version")] int SchemaVersion,
    [property: JsonPropertyName("books")] IReadOnlyList<CatalogBook> Books);

internal sealed record CatalogBook
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("title")] public required string Title { get; init; }
    [JsonPropertyName("language")] public required string Language { get; init; }
    [JsonPropertyName("bytes")] public required long Bytes { get; init; }
    [JsonPropertyName("sha256")] public required string Sha256 { get; init; }
    [JsonPropertyName("key")] public required string Key { get; init; }
    [JsonPropertyName("chapterCount")] public required int ChapterCount { get; init; }
    [JsonPropertyName("contentFingerprint")] public required string ContentFingerprint { get; init; }
    [JsonPropertyName("author"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Author { get; init; }
    [JsonPropertyName("authorInfo"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyDictionary<string, string>? AuthorInfo { get; init; }
    [JsonPropertyName("authorURL"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? AuthorUrl { get; init; }
    [JsonPropertyName("coverName"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? CoverName { get; init; }
    [JsonPropertyName("coverURL"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? CoverUrl { get; init; }
}

/// <summary>An entry of <c>uploads.json</c>: a validated archive and the S3 key it is uploaded to.</summary>
internal sealed record CatalogUpload(
    [property: JsonPropertyName("path")] string Path,
    [property: JsonPropertyName("key")] string Key);
