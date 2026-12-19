using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.PrivateCloud;
using System.IO.Compression;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.AlignmentTools;

internal static class BookFiles
{
    internal const string Format = "foreign-language-learner.book";
    internal const string Normalization = "aligner-nfc-whitespace-v1";
    internal static readonly JsonSerializerOptions JsonOptions = new()
    { WriteIndented = true, Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping, PropertyNamingPolicy = JsonNamingPolicy.SnakeCaseLower };

    /// <summary>Reads the fields of a backend <c>alignment.json</c> report that word timings need.</summary>
    internal static TrackReportView ReadReport(string path) => JsonSerializer.Deserialize<TrackReportView>(ReadJson(path), JsonOptions)!;

    /// <summary>Reads a previous batch track report; null when it is valid JSON but not a complete <see cref="TrackAlignmentReport"/>.</summary>
    internal static TrackAlignmentReport? ReadTrackReport(string path)
    {
        var text = ReadJson(path);
        try { return JsonSerializer.Deserialize<TrackAlignmentReport>(text, JsonOptions); }
        catch (JsonException) { return null; }
    }

    /// <summary>The text of a JSON file in strict UTF-8; malformed JSON fails here with <see cref="JsonException"/>.</summary>
    private static string ReadJson(string path)
    {
        var text = File.ReadAllText(path, new UTF8Encoding(false, true));
        var reader = new Utf8JsonReader(Encoding.UTF8.GetBytes(text));
        while (reader.Read()) { }
        return text;
    }

    internal static BookDocument ReadManifest(string path)
    {
        var document = JsonNode.Parse(File.ReadAllText(path, new UTF8Encoding(false, true)))!.AsObject();
        return new BookDocument(document, document.Deserialize<BookManifest>(JsonOptions)!);
    }

    internal static string Text(string? value, string name) => value ?? throw new InvalidDataException($"Missing or invalid {name}");

    internal static void Write<T>(string path, T value) => File.WriteAllText(path, JsonSerializer.Serialize(value, JsonOptions) + "\n");
    internal static string Hash(string path) { using var stream = File.OpenRead(path); return Convert.ToHexStringLower(SHA256.HashData(stream)); }
    internal static string HashText(string text) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(text)));

    internal static string SafePath(string root, string name, params string[] extensions)
    {
        if (name.Contains('\\') || name.Contains('\0') || Path.IsPathRooted(name) || name.Split('/').Any(piece => piece is "" or "." or "..") ||
            Regex.IsMatch(name, "^[A-Za-z]:") || extensions.Length > 0 && !extensions.Contains(Path.GetExtension(name), StringComparer.OrdinalIgnoreCase))
            throw new InvalidDataException($"Unsafe relative artifact path {name}");
        var current = Path.GetFullPath(root);
        foreach (var piece in name.Split('/'))
        {
            current = Path.Combine(current, piece);
            if (new FileInfo(current).LinkTarget is not null) throw new InvalidDataException("Symbolic links are not allowed in book packages");
        }
        return current;
    }

    internal static void NewDirectory(string path)
    {
        if (Directory.Exists(path) || File.Exists(path)) throw new IOException("Output already exists. Choose a new path.");
        Directory.CreateDirectory(path);
    }

    internal static void RequireKnownFields(Dictionary<string, JsonElement>? unknown)
    {
        if (unknown is { Count: > 0 }) throw new InvalidDataException("Unexpected manifest field");
    }

    internal static BookTrack[] Tracks(BookManifest manifest)
    {
        if (Text(manifest.Format, "format") != Format || manifest.Version != 1 || manifest.Tracks is not { ValueKind: JsonValueKind.Array } rows ||
            rows.GetArrayLength() is < 1 or > 100)
            throw new InvalidDataException("Expected 1–100 schema-v1 book tracks");
        var tracks = rows.Deserialize<BookTrack[]>(JsonOptions)!;
        var ids = tracks.Select(track => Text(track.Id, "id")).ToArray();
        if (ids.Any(id => !Regex.IsMatch(id, "^[A-Za-z0-9_-]{1,64}\\z")) || ids.Distinct(StringComparer.Ordinal).Count() != ids.Length)
            throw new InvalidDataException("Invalid or duplicate track ID");
        return tracks;
    }

    internal static byte[] WordTimings(TrackReportView view, string subtitle, string id, string audioHash, double duration)
    {
        if (view.TrackId is { } track && track != id || view.Fingerprint?.AudioSha256 is { } hash && hash != audioHash)
            throw new InvalidDataException("Alignment belongs to a different track or audio file");
        var text = string.Join("\n\n", subtitle.Replace("\r\n", "\n").Replace('\r', '\n').Trim().Split("\n\n")
            .Select(block => block.Split('\n')).Where(lines => lines.Any(line => line.Contains("-->")))
            .Select(lines => WebUtility.HtmlDecode(Regex.Replace(string.Join('\n', lines.Skip(Array.FindIndex(lines, line => line.Contains("-->")) + 1)), "<[^>]+>", "")).Trim()));
        if (text.Length == 0) throw new InvalidDataException("No subtitle cues for word timings");
        var offset = view.OffsetSeconds ?? 0;
        if (!double.IsFinite(offset)) throw new InvalidDataException("Invalid timing offset");
        var words = BookTimings.Read(new ForeignLanguageLearner.Alignment.AlignmentReportView { Alignment = view.Alignment })
            .Select(word => word with { Start = word.Start + offset, End = word.End + offset }).ToArray();
        return BookTimings.EncodeWords(words, BookTimings.Clean(text), id, audioHash, duration);
    }

    internal static async Task<WordTimingSummary> Upgrade(string book, string alignments, string output, bool timingsOnly, CancellationToken ct)
    {
        if (File.Exists(output) || Directory.Exists(output)) throw new IOException("Output already exists");
        var (document, manifest) = ReadManifest(Path.Combine(book, "manifest.json"));
        var tracks = Tracks(manifest);
        // The upgraded manifest is the authored document with each timed track's wordTimings set in place.
        var rows = document["tracks"]!.AsArray();
        var extra = new Dictionary<string, byte[]>();
        var words = 0;
        var untimed = 0;
        for (var index = 0; index < tracks.Length; index++)
        {
            var track = tracks[index];
            if (Text(track.AlignmentStatus, "alignmentStatus") == "untimed") continue;
            var id = Text(track.Id, "id");
            var audio = SafePath(book, Text(track.Audio, "audio"), ".mp3", ".m4a", ".wav");
            var subtitle = SafePath(book, Text(track.Subtitle, "subtitle"), ".srt", ".vtt");
            var report = ReadReport(SafePath(alignments, id + "/alignment.json"));
            var data = WordTimings(report, File.ReadAllText(subtitle), id, Hash(audio), await BookMedia.Probe(audio, ct));
            var name = $"word-timings/{id}.json";
            rows[index]!.AsObject()["wordTimings"] = name;
            extra.Add(name, data);
            var boundaries = JsonSerializer.Deserialize<WordTimingFile>(data)!.Words;
            words += boundaries.Count;
            untimed += boundaries.Count(word => word.Start == word.End);
        }
        var bytes = extra.Values.Sum(data => data.Length);
        if (extra.Count == 0 || bytes > 50_000_000) throw new InvalidDataException("Missing or excessive word timings");
        var names = new HashSet<string>(StringComparer.Ordinal) { Text(manifest.Transcript, "transcript") };
        foreach (var track in tracks)
        {
            names.Add(Text(track.Audio, "audio"));
            if (track.Subtitle is { } subtitle) names.Add(subtitle);
        }
        Archive(output, archive =>
        {
            if (!timingsOnly)
                foreach (var name in names.Order(StringComparer.Ordinal))
                    archive.CreateEntryFromFile(SafePath(book, name), name);
            WriteEntry(archive, "manifest.json", Encoding.UTF8.GetBytes(document.ToJsonString(JsonOptions)));
            foreach (var (name, data) in extra) WriteEntry(archive, name, data);
        });
        return new WordTimingSummary(extra.Count, words, untimed, bytes, output);
    }

    internal static void Archive(string output, Action<ZipArchive> write)
    {
        var full = Path.GetFullPath(output);
        Directory.CreateDirectory(Path.GetDirectoryName(full)!);
        var temporary = full + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            using (var zip = ZipFile.Open(temporary, ZipArchiveMode.Create)) write(zip);
            File.Move(temporary, full);
        }
        finally { File.Delete(temporary); }
    }

    private static void WriteEntry(ZipArchive zip, string name, byte[] value)
    { using var stream = zip.CreateEntry(name).Open(); stream.Write(value); }
}
