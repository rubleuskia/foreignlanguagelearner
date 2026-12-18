using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.PrivateCloud;
using System.IO.Compression;
using System.Text.Json.Nodes;
using static ForeignLanguageLearner.AlignmentTools.BookFiles;

namespace ForeignLanguageLearner.AlignmentTools;

internal sealed record BatchTrack(JsonObject Manifest, string Audio, string Text, double Duration)
{
    public string Id => BookFiles.Text(Manifest, "id");
}

internal static class BatchAlignment
{
    internal static async Task<int> Run(string manifestPath, string output, AlignmentSettings settings, string? previous,
        string? selected, CancellationToken ct, Func<string, string, CancellationToken, Task<JsonObject>>? testInference = null,
        string? modelDigest = null, Func<string, CancellationToken, Task<double>>? probe = null)
    {
        if (File.Exists(output) || Directory.Exists(output)) throw new IOException("Output directory already exists");
        if (Path.GetFileName(manifestPath) != "manifest.json" || new FileInfo(manifestPath).Length > 1_048_576)
            throw new InvalidDataException("Expected an unpacked manifest.json no larger than 1 MiB");
        if ((previous is null) != (selected is null)) throw new ArgumentException("Supply previous output and selected track together");
        if (settings.Format == "vtt" || settings.Offset != 0) throw new ArgumentException("A book requires SRT and local timestamps");
        settings.Validate();
        var root = Path.GetDirectoryName(Path.GetFullPath(manifestPath))!;
        var manifest = Read(manifestPath);
        RequireFields(manifest, "format", "schemaVersion", "title", "sourceLanguage", "transcript", "tracks", "textMapping");
        if (string.IsNullOrWhiteSpace(Text(manifest, "title")) || Text(manifest, "sourceLanguage") != settings.Language)
            throw new InvalidDataException("Book title and matching source language are required");
        var transcript = SafePath(root, Text(manifest, "transcript"), ".txt");
        var normalized = AlignmentPipeline.ReadTranscript(transcript);
        var tokens = normalized.Split(' ');
        var mapping = manifest["textMapping"]?.AsObject() ?? throw new InvalidDataException("Text mapping is required");
        RequireFields(mapping, "normalization", "normalizedSHA256", "wordCount");
        if (Text(mapping, "normalization") != Normalization || Text(mapping, "normalizedSHA256") != HashText(normalized) ||
            mapping["wordCount"]?.GetValue<int>() != tokens.Length)
            throw new InvalidDataException("Text mapping does not match normalized transcript");
        var tracks = Tracks(manifest);
        var paths = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var prepared = new List<BatchTrack>();
        var next = 0;
        foreach (var track in tracks)
        {
            RequireFields(track, "id", "title", "audio", "alignmentStatus", "subtitle", "textRange", "wordTimings");
            if (string.IsNullOrWhiteSpace(Text(track, "title"))) throw new InvalidDataException("Track title is required");
            var audio = SafePath(root, Text(track, "audio"), ".mp3", ".m4a", ".wav");
            if (!File.Exists(audio) || new FileInfo(audio).Length == 0 || !paths.Add(audio))
                throw new InvalidDataException("Missing, empty or duplicate track audio");
            var range = track["textRange"]?.AsObject() ?? throw new InvalidDataException("Track requires a text range");
            RequireFields(range, "startWord", "endWord");
            var start = range["startWord"]!.GetValue<int>();
            var end = range["endWord"]!.GetValue<int>();
            if (start != next || end <= start || end > tokens.Length) throw new InvalidDataException("Track text ranges must be contiguous and valid");
            next = end;
            prepared.Add(new BatchTrack(track, audio, string.Join(' ', tokens[start..end]), 0));
        }
        if (next != tokens.Length) throw new InvalidDataException("Track ranges must cover the full transcript");
        if (selected is not null && prepared.All(track => track.Id != selected)) throw new ArgumentException("Unknown selected track");
        // Validate every track before loading the expensive model.
        for (var index = 0; index < prepared.Count; index++)
            prepared[index] = prepared[index] with { Duration = await (probe ?? BookMedia.Probe)(prepared[index].Audio, ct) };
        await using var inference = testInference is null ? await AlignmentInference.Start(settings, true, ct) : null;
        modelDigest = inference?.ModelDigest ?? modelDigest ?? throw new InvalidOperationException("Missing model digest");
        var fingerprints = prepared.ToDictionary(track => track.Id, track => Fingerprint(track, settings, modelDigest));
        var reports = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
        // Verify all prior reports before reserving the output name.
        var reuse = new Dictionary<string, string>(StringComparer.Ordinal);
        if (previous is not null)
        {
            foreach (var track in prepared.Where(track => track.Id != selected))
            {
                var old = SafePath(previous, $"tracks/{track.Id}/alignment.json");
                if (!File.Exists(old)) throw new InvalidDataException($"Missing previous report for {track.Id}");
                var report = Read(old);
                if (report["status"]?.ToString() is not ("aligned" or "review-required") ||
                    !JsonNode.DeepEquals(report["fingerprint"], fingerprints[track.Id]))
                    throw new InvalidDataException($"Previous output cannot be reused for {track.Id}");
                var subtitle = SafePath(previous, $"tracks/{track.Id}/subtitles.srt");
                if (!File.Exists(subtitle)) throw new InvalidDataException($"Missing previous subtitles for {track.Id}");
                WordTimings(report, File.ReadAllText(subtitle), track.Id, Hash(track.Audio), track.Duration);
                reuse[track.Id] = Path.GetDirectoryName(old)!;
                reports[track.Id] = report;
            }
        }
        NewDirectory(output);
        Directory.CreateDirectory(Path.Combine(output, "tracks"));
        foreach (var (id, folder) in reuse)
        {
            var target = Directory.CreateDirectory(Path.Combine(output, "tracks", id)).FullName;
            foreach (var name in new[] { "alignment.json", "subtitles.srt", "subtitles.vtt", "normalized.txt" })
                if (File.Exists(SafePath(folder, name))) File.Copy(SafePath(folder, name), Path.Combine(target, name));
        }
        var failed = new List<string>();
        foreach (var track in prepared.Where(track => selected is null || track.Id == selected))
        {
            ct.ThrowIfCancellationRequested();
            var folder = Path.Combine(output, "tracks", track.Id);
            try
            {
                var raw = testInference is null ? await inference!.Align(track.Audio, track.Text, settings, ct)
                    : await testInference(track.Audio, track.Text, ct);
                reports[track.Id] = AlignmentPipeline.WriteOutput(folder, track.Text, raw, settings, trackId: track.Id, fingerprint: fingerprints[track.Id]);
                WordTimings(reports[track.Id], File.ReadAllText(Path.Combine(folder, "subtitles.srt")), track.Id, Hash(track.Audio), track.Duration);
            }
            catch (Exception error) when (error is IOException or CloudException or InvalidOperationException or ArgumentException)
            {
                Directory.CreateDirectory(folder);
                var failure = new JsonObject
                {
                    ["schema_version"] = 1, ["track_id"] = track.Id, ["status"] = "failed", ["error"] = error.Message,
                    ["fingerprint"] = fingerprints[track.Id].DeepClone(),
                };
                Write(Path.Combine(folder, "alignment-failed.json"), failure);
                reports[track.Id] = failure;
                failed.Add(track.Id);
            }
        }
        Write(Path.Combine(output, "batch-report.json"), new JsonObject
        {
            ["schema_version"] = 1, ["manifest_sha256"] = Hash(manifestPath),
            ["tracks"] = new JsonArray(prepared.Select(track => reports[track.Id].DeepClone()).ToArray()),
            ["failed_track_ids"] = new JsonArray(failed.Select(id => (JsonNode?)JsonValue.Create(id)).ToArray()),
        });
        if (failed.Count > 0) return 1;
        Publish(output, manifest, transcript, prepared, reports);
        return 0;
    }

    private static JsonObject Fingerprint(BatchTrack track, AlignmentSettings settings, string modelDigest) => new()
    {
        ["audio_sha256"] = Hash(track.Audio), ["normalized_slice_sha256"] = HashText(track.Text),
        ["language"] = settings.Language, ["model_weights_digest"] = modelDigest, ["core_version"] = "3",
        ["parameters_sha256"] = HashText(NodeSettings(settings).ToJsonString()),
    };

    private static JsonObject NodeSettings(AlignmentSettings settings) => new()
    {
        ["language"] = settings.Language, ["model"] = settings.Model, ["token_step"] = settings.TokenStep,
        ["guided"] = settings.Guided, ["allow_untimed_words"] = settings.AllowUntimed,
        ["format"] = settings.Format, ["max_chars"] = settings.MaxChars, ["max_duration"] = settings.MaxDuration, ["max_gap"] = settings.MaxGap,
    };

    private static void Publish(string output, JsonObject manifest, string transcript, List<BatchTrack> tracks, Dictionary<string, JsonObject> reports)
    {
        var book = Path.Combine(output, "book");
        foreach (var subdirectory in new[] { "audio", "subtitles", "word-timings" }) Directory.CreateDirectory(Path.Combine(book, subdirectory));
        File.Copy(transcript, Path.Combine(book, "transcript.txt"));
        var result = new JsonArray();
        long bytes = 0;
        foreach (var track in tracks)
        {
            var audio = $"audio/{track.Id}{Path.GetExtension(track.Audio).ToLowerInvariant()}";
            var subtitle = $"subtitles/{track.Id}.srt";
            var timing = $"word-timings/{track.Id}.json";
            var packagedAudio = Path.Combine(book, audio);
            var packagedSubtitle = Path.Combine(book, subtitle);
            File.Copy(track.Audio, packagedAudio);
            File.Copy(Path.Combine(output, "tracks", track.Id, "subtitles.srt"), packagedSubtitle);
            var report = reports[track.Id];
            var content = WordTimings(report, File.ReadAllText(packagedSubtitle), track.Id, Hash(packagedAudio), track.Duration);
            bytes += content.Length;
            if (bytes > 50_000_000) throw new InvalidDataException("Combined word timings exceed 50 MB");
            File.WriteAllBytes(Path.Combine(book, timing), content);
            result.Add(new JsonObject
            {
                ["id"] = track.Id, ["title"] = track.Manifest["title"]!.DeepClone(), ["audio"] = audio,
                ["alignmentStatus"] = report["status"]!.DeepClone(), ["subtitle"] = subtitle, ["textRange"] = track.Manifest["textRange"]!.DeepClone(),
                ["wordTimings"] = timing,
            });
        }
        manifest["transcript"] = "transcript.txt";
        manifest["tracks"] = result;
        Write(Path.Combine(book, "manifest.json"), manifest);
        Archive(Path.Combine(output, "book.book.zip"), archive =>
        {
            foreach (var path in Directory.EnumerateFiles(book, "*", SearchOption.AllDirectories).Order(StringComparer.Ordinal))
                archive.CreateEntryFromFile(path, Path.GetRelativePath(book, path).Replace(Path.DirectorySeparatorChar, '/'));
        });
    }
}
