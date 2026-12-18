using ForeignLanguageLearner.Alignment;
using System.Diagnostics;
using System.Globalization;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.PrivateCloud;

internal sealed class BookMedia(string modelDirectory, Func<string, string, string, string, CancellationToken, Task>? inference = null)
{
    private const int TextLimit = 10_000_000;

    public async Task<(string File, bool Review)> Align(string archive, string root, JsonObject job, string kind,
        Func<string, int, Task> progress, CancellationToken cancellation)
    {
        await progress("preparing", 15);
        var inputs = Directory.CreateDirectory(Path.Combine(root, "inputs")).FullName;
        var (tracks, text) = await Extract(archive, inputs, cancellation);
        if (new FileInfo(text).Length > TextLimit) throw new CloudException("INVALID_TEXT");
        var chapters = kind == "catalog_import";
        if (chapters && tracks.Length > 100) throw new CloudException("TRACK_LIMIT_EXCEEDED");
        var content = BookTimings.Clean(Path.GetExtension(text).Equals(".epub", StringComparison.OrdinalIgnoreCase)
            ? EpubReadingText.Read(text, chapters) : await File.ReadAllTextAsync(text, new UTF8Encoding(false, true), cancellation));
        if (content.Length == 0 || Encoding.UTF8.GetByteCount(content) > TextLimit) throw new CloudException("INVALID_TEXT");
        var transcript = Path.Combine(root, "transcript.txt");
        await File.WriteAllTextAsync(transcript, content, cancellation);
        var normalized = Directory.CreateDirectory(Path.Combine(root, "normalized")).FullName;
        var files = new List<string>(tracks.Length);
        for (var index = 0; index < tracks.Length; index++)
        {
            await Probe(tracks[index], cancellation);
            var file = $"{index:0000}.wav";
            await Ffmpeg(["-i", tracks[index], "-vn", "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le", Path.Combine(normalized, file)], cancellation);
            files.Add(file);
            await progress("preparing", 15 + 15 * (index + 1) / tracks.Length);
        }
        var list = Path.Combine(normalized, "tracks.txt");
        await File.WriteAllLinesAsync(list, files.Select(file => $"file '{file}'"), cancellation);
        var audio = Path.Combine(root, "audio.m4a");
        await Ffmpeg(["-f", "concat", "-safe", "1", "-i", list, "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart", audio], cancellation);
        var audioDuration = await Probe(audio, cancellation);
        await progress("aligning", 35);
        var output = Path.Combine(root, "alignment");
        if (inference is not null) await inference(transcript, audio, output, job.Text("language"), cancellation);
        else await AlignmentPipeline.Run(transcript, audio, output,
            new AlignmentSettings(job.Text("language"), "base", ModelDirectory: modelDirectory, Guided: true, AllowUntimed: true, Format: "srt"), cancellation);
        await progress("validating", 85);
        using var report = JsonDocument.Parse(await File.ReadAllTextAsync(Path.Combine(output, "alignment.json"), cancellation));
        var record = report.RootElement;
        var words = BookTimings.Read(record);
        var cues = BookTimings.ReadCues(record);
        BookTimings.Validate(cues, audioDuration);
        var review = record.Child("requires_review").ValueKind == JsonValueKind.True;
        var package = Directory.CreateDirectory(Path.Combine(root, "book")).FullName;
        var manifest = new JsonArray();
        File.Copy(transcript, Path.Combine(package, "transcript.txt"));
        if (chapters)
        {
            var offsets = new double[files.Count + 1];
            for (var index = 0; index < files.Count; index++)
                offsets[index + 1] = offsets[index] + await Probe(Path.Combine(normalized, files[index]), cancellation);
            var grouped = Enumerable.Range(0, files.Count).Select(_ => new List<AlignedWord>()).ToArray();
            foreach (var word in words)
            {
                var location = Array.BinarySearch(offsets, (word.Start + word.End) / 2);
                var index = location >= 0 ? location : ~location - 1;
                grouped[Math.Clamp(index, 0, files.Count - 1)].Add(word);
            }
            for (var index = 0; index < files.Count; index++)
            {
                var id = $"chapter-{index + 1:000}";
                var chapter = Directory.CreateDirectory(Path.Combine(package, id)).FullName;
                var outputAudio = Path.Combine(chapter, "audio.m4a");
                await Ffmpeg(["-i", Path.Combine(normalized, files[index]), "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart", outputAudio], cancellation);
                var duration = await Probe(outputAudio, cancellation);
                var name = job["source_book"]!["source"]!["tracks"]![index]!["title"]!.GetValue<string>();
                var track = new JsonObject
                {
                    ["id"] = id, ["title"] = string.Concat(name.EnumerateRunes().Take(500).Select(rune => rune.ToString())),
                    ["audio"] = $"{id}/audio.m4a", ["alignmentStatus"] = "untimed",
                };
                var clipped = grouped[index].Count == 0;
                var timed = new List<AlignedWord>();
                foreach (var word in grouped[index])
                {
                    var start = Math.Clamp(word.Start - offsets[index], 0, duration);
                    var end = Math.Clamp(word.End - offsets[index], start, duration);
                    if (start != word.Start - offsets[index] || end != word.End - offsets[index]) clipped = true;
                    timed.Add(word with { Start = start, End = end });
                }
                if (timed.Count > 0)
                {
                    IReadOnlyList<BookCue> local;
                    try { local = BookTimings.Cues(timed); }
                    catch (CloudException)
                    {
                        local = [new BookCue(0, BookTimings.ToMs(duration), string.Concat(timed.Select(word => word.Word)).Trim())];
                        clipped = true;
                    }
                    BookTimings.Validate(local, duration);
                    await File.WriteAllTextAsync(Path.Combine(chapter, "subtitles.srt"), BookTimings.Subtitle(local), cancellation);
                    await BookTimings.WriteWords(Path.Combine(chapter, "words.json"), timed, local, id, outputAudio, duration, cancellation);
                    track["subtitle"] = $"{id}/subtitles.srt";
                    track["wordTimings"] = $"{id}/words.json";
                    track["alignmentStatus"] = review || clipped ? "review-required" : "aligned";
                }
                review |= clipped;
                manifest.Add(track);
                await progress("validating", 85 + 9 * (index + 1) / files.Count);
            }
            CopyIfPresent("provenance.json", "provenance.json");
            CopyIfPresent("cover.jpg", "cover.jpg");
            CopyIfPresent("text.epub", "source.epub");
        }
        else
        {
            var packagedAudio = Path.Combine(package, "audio.m4a");
            File.Move(audio, packagedAudio);
            File.Copy(Path.Combine(output, "subtitles.srt"), Path.Combine(package, "subtitles.srt"));
            await BookTimings.WriteWords(Path.Combine(package, "words.json"), words, cues, "book", packagedAudio, audioDuration, cancellation);
            manifest.Add(new JsonObject
            {
                ["id"] = "book", ["title"] = job.Copy("title"), ["audio"] = "audio.m4a", ["subtitle"] = "subtitles.srt",
                ["wordTimings"] = "words.json", ["alignmentStatus"] = review ? "review-required" : "aligned",
            });
        }
        await File.WriteAllTextAsync(Path.Combine(package, "manifest.json"), new JsonObject
        {
            ["format"] = "foreign-language-learner.book", ["schemaVersion"] = 1, ["title"] = job.Copy("title"),
            ["sourceLanguage"] = job.Copy("language"), ["transcript"] = "transcript.txt", ["tracks"] = manifest,
        }.ToJsonString(), cancellation);
        var result = Path.Combine(root, "book.book.zip");
        ZipFile.CreateFromDirectory(package, result);
        return (result, review);

        void CopyIfPresent(string name, string target)
        {
            var file = Path.Combine(inputs, name);
            if (File.Exists(file)) File.Copy(file, Path.Combine(package, target));
        }
    }

    internal static async Task<(string[] Audio, string Text)> Extract(string source, string destination, CancellationToken cancellation)
    {
        if (new FileInfo(source).Length is <= 0 or > BookRepository.ArchiveLimit) throw new CloudException("INPUT_TOO_LARGE", 413);
        try
        {
            using var archive = ZipFile.OpenRead(source);
            if (archive.Entries.Count > 1000 || archive.Entries.Sum(entry => entry.Length) > 1_000_000_000)
                throw new CloudException("INVALID_ARCHIVE");
            var seen = new HashSet<string>(StringComparer.Ordinal);
            var buffer = new byte[128 * 1024];
            foreach (var entry in archive.Entries)
            {
                var name = entry.FullName;
                if (name.Length == 0 || name.StartsWith('/') || name.Split('/').Contains("..") || name.IndexOfAny(['\\', ':', '\0']) >= 0 ||
                    !seen.Add(name) || ((entry.ExternalAttributes >> 16) & 0xF000) == 0xA000) throw new CloudException("INVALID_ARCHIVE");
                var target = Path.Combine(destination, name);
                if (name.EndsWith('/')) { Directory.CreateDirectory(target); continue; }
                Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                await using var input = entry.Open();
                await using var file = new FileStream(target, FileMode.CreateNew);
                var total = 0L;
                while (await input.ReadAsync(buffer, cancellation) is var length && length > 0)
                {
                    total += length;
                    if (total > entry.Length) throw new CloudException("INVALID_ARCHIVE");
                    await file.WriteAsync(buffer.AsMemory(0, length), cancellation);
                }
                if (total != entry.Length) throw new CloudException("INVALID_ARCHIVE");
            }
            using var document = JsonDocument.Parse(await File.ReadAllTextAsync(Path.Combine(destination, "input.json"), cancellation));
            var manifest = document.RootElement;
            if (manifest.ValueKind != JsonValueKind.Object || manifest.EnumerateObject().Count() != 3 || manifest.Integer("schemaVersion") != 1)
                throw new CloudException("INVALID_ARCHIVE");
            var tracks = manifest.Array("audio").Select(value => value.ValueKind == JsonValueKind.String ? value.GetString()! : "").ToArray();
            var text = manifest.Text("text") ?? "";
            if (tracks.Length is < 1 or > 500 || tracks.Distinct(StringComparer.Ordinal).Count() != tracks.Length ||
                tracks.Append(text).Any(path => !seen.Contains(path) || !File.Exists(Path.Combine(destination, path))))
                throw new CloudException("INVALID_ARCHIVE");
            if (tracks.Any(path => Path.GetExtension(path).ToLowerInvariant() is not (".mp3" or ".m4a" or ".wav"))) throw new CloudException("INVALID_AUDIO");
            if (Path.GetExtension(text).ToLowerInvariant() is not (".txt" or ".epub")) throw new CloudException("INVALID_TEXT");
            return (tracks.Select(path => Path.Combine(destination, path)).ToArray(), Path.Combine(destination, text));
        }
        catch (Exception error) when (error is InvalidDataException or IOException or JsonException or OverflowException)
        {
            throw new CloudException("INVALID_ARCHIVE");
        }
    }

    internal static async Task<double> Probe(string audio, CancellationToken cancellation)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        timeout.CancelAfter(TimeSpan.FromSeconds(60));
        try
        {
            var data = await Process("ffprobe", ["-v", "error", "-show_entries", "format=duration:stream=codec_type:stream_disposition=attached_pic", "-of", "json", audio],
                timeout.Token, collect: true);
            using var json = JsonDocument.Parse(data);
            var streams = json.RootElement.Array("streams").ToArray();
            if (!double.TryParse(json.RootElement.Child("format").Text("duration"), NumberStyles.Float, CultureInfo.InvariantCulture, out var duration) ||
                !double.IsFinite(duration) || duration <= 0 || !streams.Any(stream => stream.Text("codec_type") == "audio") ||
                streams.Any(stream => stream.Text("codec_type") == "video" && stream.Child("disposition").Integer("attached_pic") != 1))
                throw new CloudException("INVALID_AUDIO");
            return duration;
        }
        catch (Exception error) when (!cancellation.IsCancellationRequested && error is CloudException or JsonException or OperationCanceledException)
        {
            throw new CloudException("INVALID_AUDIO");
        }
    }

    private static Task<string> Ffmpeg(string[] arguments, CancellationToken cancellation) =>
        Process("ffmpeg", ["-nostdin", "-v", "error", .. arguments], cancellation, collect: false);

    private static async Task<string> Process(string executable, string[] arguments, CancellationToken cancellation, bool collect)
    {
        var start = new ProcessStartInfo(executable) { UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true };
        foreach (var argument in arguments) start.ArgumentList.Add(argument);
        using var process = System.Diagnostics.Process.Start(start) ?? throw new IOException($"Could not start {executable}");
        try
        {
            var capture = collect ? process.StandardOutput.ReadToEndAsync(cancellation) : Task.FromResult("");
            var output = collect ? Task.CompletedTask : process.StandardOutput.BaseStream.CopyToAsync(Stream.Null, cancellation);
            var errors = process.StandardError.BaseStream.CopyToAsync(Stream.Null, cancellation);
            await Task.WhenAll(process.WaitForExitAsync(cancellation), output, errors, capture);
            if (process.ExitCode != 0) throw new CloudException(executable == "ffprobe" ? "INVALID_AUDIO" : "ALIGNMENT_FAILED");
            return await capture;
        }
        finally
        {
            if (!process.HasExited)
            {
                process.Kill(entireProcessTree: true);
                await process.WaitForExitAsync();
            }
        }
    }
}
