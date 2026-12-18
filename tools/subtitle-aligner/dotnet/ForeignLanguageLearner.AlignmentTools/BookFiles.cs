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

    internal static JsonObject Read(string path) => JsonNode.Parse(File.ReadAllText(path, new UTF8Encoding(false, true)))!.AsObject();
    internal static void Write(string path, JsonNode value) => File.WriteAllText(path, value.ToJsonString(JsonOptions) + "\n");
    internal static string Hash(string path) { using var stream = File.OpenRead(path); return Convert.ToHexStringLower(SHA256.HashData(stream)); }
    internal static string HashText(string text) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(text)));
    internal static string Text(JsonObject row, string name) =>
        row[name] is JsonValue value && value.TryGetValue<string>(out var text) ? text : throw new InvalidDataException($"Missing or invalid {name}");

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

    internal static void RequireFields(JsonObject value, params string[] allowed)
    {
        if (value.Any(pair => !allowed.Contains(pair.Key, StringComparer.Ordinal)))
            throw new InvalidDataException("Unexpected manifest field");
    }

    internal static JsonObject[] Tracks(JsonObject manifest)
    {
        if (Text(manifest, "format") != Format || manifest["schemaVersion"]?.GetValue<int>() != 1 || manifest["tracks"] is not JsonArray rows ||
            rows.Count is < 1 or > 100)
            throw new InvalidDataException("Expected 1–100 schema-v1 book tracks");
        var tracks = rows.Select(row => row!.AsObject()).ToArray();
        var ids = tracks.Select(track => Text(track, "id")).ToArray();
        if (ids.Any(id => !Regex.IsMatch(id, "^[A-Za-z0-9_-]{1,64}\\z")) || ids.Distinct(StringComparer.Ordinal).Count() != ids.Length)
            throw new InvalidDataException("Invalid or duplicate track ID");
        return tracks;
    }

    internal static byte[] WordTimings(JsonObject report, string subtitle, string id, string audioHash, double duration)
    {
        if (report["track_id"]?.GetValue<string>() is { } track && track != id ||
            report["fingerprint"]?["audio_sha256"]?.GetValue<string>() is { } hash && hash != audioHash)
            throw new InvalidDataException("Alignment belongs to a different track or audio file");
        var text = string.Join("\n\n", subtitle.Replace("\r\n", "\n").Replace('\r', '\n').Trim().Split("\n\n")
            .Select(block => block.Split('\n')).Where(lines => lines.Any(line => line.Contains("-->")))
            .Select(lines => WebUtility.HtmlDecode(Regex.Replace(string.Join('\n', lines.Skip(Array.FindIndex(lines, line => line.Contains("-->")) + 1)), "<[^>]+>", "")).Trim()));
        if (text.Length == 0) throw new InvalidDataException("No subtitle cues for word timings");
        var offset = report["offset_seconds"] is { } offsetNode ? JsonSerializer.SerializeToElement(offsetNode).GetDouble() : 0;
        if (!double.IsFinite(offset)) throw new InvalidDataException("Invalid timing offset");
        var words = BookTimings.Read(JsonSerializer.SerializeToElement(report))
            .Select(word => word with { Start = word.Start + offset, End = word.End + offset }).ToArray();
        return BookTimings.EncodeWords(words, BookTimings.Clean(text), id, audioHash, duration);
    }

    internal static async Task<JsonObject> Upgrade(string book, string alignments, string output, bool timingsOnly, CancellationToken ct)
    {
        if (File.Exists(output) || Directory.Exists(output)) throw new IOException("Output already exists");
        var manifest = Read(Path.Combine(book, "manifest.json"));
        var tracks = Tracks(manifest);
        var extra = new Dictionary<string, byte[]>();
        var words = 0;
        var untimed = 0;
        foreach (var track in tracks.Where(track => Text(track, "alignmentStatus") != "untimed"))
        {
            var id = Text(track, "id");
            var audio = SafePath(book, Text(track, "audio"), ".mp3", ".m4a", ".wav");
            var subtitle = SafePath(book, Text(track, "subtitle"), ".srt", ".vtt");
            var report = Read(SafePath(alignments, id + "/alignment.json"));
            var data = WordTimings(report, File.ReadAllText(subtitle), id, Hash(audio), await BookMedia.Probe(audio, ct));
            var name = $"word-timings/{id}.json";
            track["wordTimings"] = name;
            extra.Add(name, data);
            var boundaries = JsonNode.Parse(data)!["words"]!.AsArray();
            words += boundaries.Count;
            untimed += boundaries.Count(word => word!["start"]!.GetValue<double>() == word["end"]!.GetValue<double>());
        }
        var bytes = extra.Values.Sum(data => data.Length);
        if (extra.Count == 0 || bytes > 50_000_000) throw new InvalidDataException("Missing or excessive word timings");
        var names = new HashSet<string>(StringComparer.Ordinal) { Text(manifest, "transcript") };
        foreach (var track in tracks)
        {
            names.Add(Text(track, "audio"));
            if (track["subtitle"] is { } subtitle) names.Add(subtitle.GetValue<string>());
        }
        Archive(output, archive =>
        {
            if (!timingsOnly)
                foreach (var name in names.Order(StringComparer.Ordinal))
                    archive.CreateEntryFromFile(SafePath(book, name), name);
            WriteEntry(archive, "manifest.json", Encoding.UTF8.GetBytes(manifest.ToJsonString(JsonOptions)));
            foreach (var (name, data) in extra) WriteEntry(archive, name, data);
        });
        return new JsonObject { ["tracks"] = extra.Count, ["words"] = words, ["zero_duration_words"] = untimed, ["timing_bytes"] = bytes, ["output"] = output };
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
