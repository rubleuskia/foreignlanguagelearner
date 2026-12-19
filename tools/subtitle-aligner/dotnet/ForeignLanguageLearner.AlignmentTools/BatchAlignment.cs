using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.PrivateCloud;
using System.IO.Compression;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using static ForeignLanguageLearner.AlignmentTools.BookFiles;

namespace ForeignLanguageLearner.AlignmentTools;

internal sealed record BatchTrack(string Id, string Title, BookTextRange Range, string Audio, string Text, double Duration);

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
        var (document, manifest) = ReadManifest(manifestPath);
        RequireKnownFields(manifest.Unknown);
        if (string.IsNullOrWhiteSpace(Text(manifest.Title, "title")) || Text(manifest.SourceLanguage, "sourceLanguage") != settings.Language)
            throw new InvalidDataException("Book title and matching source language are required");
        var transcript = SafePath(root, Text(manifest.Transcript, "transcript"), ".txt");
        var normalized = AlignmentPipeline.ReadTranscript(transcript);
        var tokens = normalized.Split(' ');
        var mapping = manifest.TextMapping ?? throw new InvalidDataException("Text mapping is required");
        RequireKnownFields(mapping.Unknown);
        if (Text(mapping.Normalization, "normalization") != Normalization || Text(mapping.NormalizedSha256, "normalizedSHA256") != HashText(normalized) ||
            !mapping.Counts(tokens.Length))
            throw new InvalidDataException("Text mapping does not match normalized transcript");
        var tracks = Tracks(manifest);
        var paths = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var prepared = new List<BatchTrack>();
        var next = 0;
        foreach (var track in tracks)
        {
            RequireKnownFields(track.Unknown);
            var title = Text(track.Title, "title");
            if (string.IsNullOrWhiteSpace(title)) throw new InvalidDataException("Track title is required");
            var audio = SafePath(root, Text(track.Audio, "audio"), ".mp3", ".m4a", ".wav");
            if (!File.Exists(audio) || new FileInfo(audio).Length == 0 || !paths.Add(audio))
                throw new InvalidDataException("Missing, empty or duplicate track audio");
            var range = track.TextRange ?? throw new InvalidDataException("Track requires a text range");
            RequireKnownFields(range.Unknown);
            var start = range.StartWord;
            var end = range.EndWord;
            if (start != next || end <= start || end > tokens.Length) throw new InvalidDataException("Track text ranges must be contiguous and valid");
            next = end;
            prepared.Add(new BatchTrack(track.Id!, title, range, audio, string.Join(' ', tokens[start..end]), 0));
        }
        if (next != tokens.Length) throw new InvalidDataException("Track ranges must cover the full transcript");
        if (selected is not null && prepared.All(track => track.Id != selected)) throw new ArgumentException("Unknown selected track");
        // Validate every track before loading the expensive model.
        for (var index = 0; index < prepared.Count; index++)
            prepared[index] = prepared[index] with { Duration = await (probe ?? BookMedia.Probe)(prepared[index].Audio, ct) };
        await using var inference = testInference is null ? await AlignmentInference.Start(settings, true, ct) : null;
        modelDigest = inference?.ModelDigest ?? modelDigest ?? throw new InvalidOperationException("Missing model digest");
        var fingerprints = prepared.ToDictionary(track => track.Id, track => Fingerprint(track, settings, modelDigest));
        var reports = new Dictionary<string, TrackAlignmentReport>(StringComparer.Ordinal);
        var failures = new Dictionary<string, TrackFailure>(StringComparer.Ordinal);
        // Verify all prior reports before reserving the output name.
        var reuse = new Dictionary<string, string>(StringComparer.Ordinal);
        if (previous is not null)
        {
            foreach (var track in prepared.Where(track => track.Id != selected))
            {
                var old = SafePath(previous, $"tracks/{track.Id}/alignment.json");
                if (!File.Exists(old)) throw new InvalidDataException($"Missing previous report for {track.Id}");
                var report = ReadTrackReport(old);
                if (report is not { Status: "aligned" or "review-required" } || report.Fingerprint != fingerprints[track.Id])
                    throw new InvalidDataException($"Previous output cannot be reused for {track.Id}");
                var subtitle = SafePath(previous, $"tracks/{track.Id}/subtitles.srt");
                if (!File.Exists(subtitle)) throw new InvalidDataException($"Missing previous subtitles for {track.Id}");
                WordTimings(TrackReportView.Of(report), File.ReadAllText(subtitle), track.Id, Hash(track.Audio), track.Duration);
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
                reports[track.Id] = (TrackAlignmentReport)AlignmentPipeline.Write(folder, track.Text, raw, settings, trackId: track.Id, fingerprint: fingerprints[track.Id]);
                WordTimings(TrackReportView.Of(reports[track.Id]), File.ReadAllText(Path.Combine(folder, "subtitles.srt")), track.Id, Hash(track.Audio), track.Duration);
            }
            catch (Exception error) when (error is IOException or CloudException or InvalidOperationException or ArgumentException)
            {
                Directory.CreateDirectory(folder);
                var failure = new TrackFailure { TrackId = track.Id, Error = error.Message, Fingerprint = fingerprints[track.Id] };
                Write(Path.Combine(folder, "alignment-failed.json"), failure);
                failures[track.Id] = failure;
                failed.Add(track.Id);
            }
        }
        Write(Path.Combine(output, "batch-report.json"), new BatchReport
        {
            ManifestSha256 = Hash(manifestPath), FailedTrackIds = failed,
            Tracks = prepared.Select(track => failures.TryGetValue(track.Id, out var failure) ? failure : (object)reports[track.Id]).ToArray(),
        });
        if (failed.Count > 0) return 1;
        Publish(output, document, transcript, prepared, reports);
        return 0;
    }

    private static TrackFingerprint Fingerprint(BatchTrack track, AlignmentSettings settings, string modelDigest) => new()
    {
        AudioSha256 = Hash(track.Audio), NormalizedSliceSha256 = HashText(track.Text), Language = settings.Language,
        ModelWeightsDigest = modelDigest, CoreVersion = "3", ParametersSha256 = HashText(JsonSerializer.Serialize(Parameters(settings))),
    };

    private static AlignmentParameters Parameters(AlignmentSettings settings) => new(settings.Language, settings.Model, settings.TokenStep,
        settings.Guided, settings.AllowUntimed, settings.Format, settings.MaxChars, settings.MaxDuration, settings.MaxGap);

    private static void Publish(string output, JsonObject manifest, string transcript, List<BatchTrack> tracks, Dictionary<string, TrackAlignmentReport> reports)
    {
        var book = Path.Combine(output, "book");
        foreach (var subdirectory in new[] { "audio", "subtitles", "word-timings" }) Directory.CreateDirectory(Path.Combine(book, subdirectory));
        File.Copy(transcript, Path.Combine(book, "transcript.txt"));
        var result = new List<PublishedTrack>();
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
            var content = WordTimings(TrackReportView.Of(report), File.ReadAllText(packagedSubtitle), track.Id, Hash(packagedAudio), track.Duration);
            bytes += content.Length;
            if (bytes > 50_000_000) throw new InvalidDataException("Combined word timings exceed 50 MB");
            File.WriteAllBytes(Path.Combine(book, timing), content);
            result.Add(new PublishedTrack(track.Id, track.Title, audio, report.Status, subtitle, track.Range, timing));
        }
        // The published manifest is the authored one with its transcript and tracks replaced in place.
        manifest["transcript"] = "transcript.txt";
        manifest["tracks"] = JsonSerializer.SerializeToNode(result, JsonOptions);
        Write(Path.Combine(book, "manifest.json"), manifest);
        Archive(Path.Combine(output, "book.book.zip"), archive =>
        {
            foreach (var path in Directory.EnumerateFiles(book, "*", SearchOption.AllDirectories).Order(StringComparer.Ordinal))
                archive.CreateEntryFromFile(path, Path.GetRelativePath(book, path).Replace(Path.DirectorySeparatorChar, '/'));
        });
    }
}
