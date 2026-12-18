using System.Globalization;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal static partial class BookLibrary
{
    public static async Task<int> Prepare(string source, string output, string metadata)
    {
        var details = JsonNode.Parse(await File.ReadAllTextAsync(metadata))!.AsObject();
        var books = new JsonArray();
        var uploads = new JsonArray();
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
            JsonObject manifest;
            string fingerprint;
            using (var zip = new ZipArchive(raw, ZipArchiveMode.Read, leaveOpen: true))
            {
                foreach (var entry in zip.Entries)
                {
                    await using var content = entry.Open();
                    await content.CopyToAsync(Stream.Null);
                }
                await using var manifestStream = Entry(zip, "manifest.json").Open();
                manifest = (await JsonNode.ParseAsync(manifestStream))?.AsObject() ?? throw new InvalidDataException($"Missing manifest in {file}");
                if (manifest["tracks"] is not JsonArray { Count: > 0 } tracks ||
                    manifest["transcript"]?.GetValue<string>() is not { Length: > 0 } text)
                    throw new InvalidDataException($"Incomplete book: {file}");
                using var reader = new StreamReader(Entry(zip, text).Open(), new UTF8Encoding(false, true), detectEncodingFromByteOrderMarks: false);
                var canonical = (await reader.ReadToEndAsync()).Replace("\uFEFF", "", StringComparison.Ordinal).Normalize();
                var normalized = Spaces().Replace(canonical, " ").Trim(' ');
                var identity = normalized + "\0" + string.Join('\0', tracks.Select(track => Field(track!.AsObject(), "id")));
                fingerprint = Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(identity)));
            }
            raw.Position = 0;
            var digest = Convert.ToHexStringLower(await SHA256.HashDataAsync(raw));
            var key = $"library/books/{id}/{digest}.zip";
            var book = new JsonObject
            {
                ["id"] = id, ["title"] = Field(manifest, "title"), ["language"] = Field(manifest, "sourceLanguage"),
                ["bytes"] = raw.Length, ["sha256"] = digest, ["key"] = key, ["chapterCount"] = manifest["tracks"]!.AsArray().Count,
                ["contentFingerprint"] = fingerprint,
            };
            foreach (var field in new[] { "author", "authorInfo", "authorURL", "coverName" })
                if (details[id] is JsonObject entry && entry.ContainsKey(field)) book[field] = entry[field]?.DeepClone();
            books.Add(book);
            uploads.Add(new JsonObject { ["path"] = Path.GetFullPath(file), ["key"] = key });
            total += raw.Length;
        }
        if (books.Count == 0) throw new InvalidDataException("No complete book archives found");
        Directory.CreateDirectory(output);
        var format = new JsonSerializerOptions { WriteIndented = true };
        await File.WriteAllTextAsync(Path.Combine(output, "uploads.json"), uploads.ToJsonString(format));
        await File.WriteAllTextAsync(Path.Combine(output, "catalog.json"), new JsonObject { ["schema_version"] = 1, ["books"] = books }.ToJsonString(format));
        Console.WriteLine($"Validated {books.Count} books, {total.ToString("N0", CultureInfo.InvariantCulture)} bytes");
        return 0;
    }

    private static ZipArchiveEntry Entry(ZipArchive zip, string name) =>
        zip.GetEntry(name) ?? throw new InvalidDataException($"Missing book archive entry {name}");

    private static string Field(JsonObject obj, string name) =>
        obj[name]?.GetValue<string>() ?? throw new InvalidDataException($"Missing book manifest field {name}");

    [GeneratedRegex(@"\A[a-z0-9-]{1,120}\z", RegexOptions.CultureInvariant)]
    private static partial Regex StableId();

    [GeneratedRegex(@"[\s\u001C-\u001F]+", RegexOptions.CultureInvariant)]
    private static partial Regex Spaces();
}
