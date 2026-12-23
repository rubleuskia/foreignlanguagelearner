using ForeignLanguageLearner.Alignment;
using System.Diagnostics;
using System.Globalization;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

/// <summary>What the archive is built for: the job's title and language and, for a catalog import, the title of each source track.</summary>
internal sealed record BookPackage(string? Title, string Language, IReadOnlyList<string?>? ChapterTitles)
{
    /// <summary>Chapters a book package may hold: the iOS and Android importers accept at most this many tracks.</summary>
    public const int MaxChapters = 100;

    /// <summary>Source audio tracks the worker accepts in one input, for uploads and catalog imports alike.</summary>
    public const int MaxTracks = 500;

    public bool Chapters => ChapterTitles is not null;

    /// <summary>Catalog imports are staged by the worker itself from provider media, so they get the larger catalog bounds.</summary>
    public BookInputLimits Limits => Chapters ? BookInputLimits.Catalog : BookInputLimits.Upload;

    public static BookPackage For(BookJob job) => new(job.Title,
        job.Language ?? throw new InvalidDataException("Missing DynamoDB record field language"),
        job.EffectiveKind == BookJobKind.CatalogImport
            ? (job.SourceBook ?? throw new InvalidDataException("Missing DynamoDB record field source_book")).Source.Tracks.Select(track => track.Title).ToArray()
            : null);

    /// <summary>
    /// Consecutive source tracks packaged as one chapter each. Up to <see cref="MaxChapters"/> tracks every track is its own chapter;
    /// beyond that the fewest equal runs of neighbouring tracks that fit (the last run may be shorter), so a chapter never splits a track.
    /// </summary>
    public static IReadOnlyList<Range> ChapterRuns(int tracks)
    {
        if (tracks is < 1 or > MaxTracks) throw new CloudException("TRACK_LIMIT_EXCEEDED");
        var size = (tracks + MaxChapters - 1) / MaxChapters;
        return Enumerable.Range(0, (tracks + size - 1) / size).Select(index => new Range(index * size, Math.Min(tracks, (index + 1) * size))).ToArray();
    }

    /// <summary>The chapter title of a run of source tracks: their titles in order, separated by a slash.</summary>
    public string ChapterTitle(Range run) => string.Join(" / ", ChapterTitles!.Take(run).Select(title => title ?? throw new InvalidDataException("Missing catalog track title")));
}

/// <summary>
/// Size bounds of one alignment input archive. Uploads keep the request limit the API signs. Catalog inputs are staged by the worker from
/// provider-pinned media, never sent by a client, and only need to fit the task's disk next to their decoded audio.
/// </summary>
internal sealed record BookInputLimits(long Archive, long Expanded)
{
    public static readonly BookInputLimits Upload = new(BookRepository.ArchiveLimit, 1_000_000_000);
    public static readonly BookInputLimits Catalog = new(BookRepository.CatalogArchiveLimit, BookRepository.CatalogArchiveLimit + 100_000_000);
}

/// <summary>
/// Reads the alignment engine's log (its stderr) for the lines <c>guided.py</c> prints as it goes: <c>Transcribed window i/n</c>, then
/// <c>Aligned passage i/n</c>. <see cref="Done"/> is the share of the aligning stage behind it (0..1), with transcription weighted by
/// <see cref="BookEstimate.TranscriptionShare"/>. Everything else in the log is discarded, as before.
/// </summary>
internal sealed partial class AlignmentProgress : Stream
{
    private const int LineLimit = 4096;
    private readonly Lock gate = new();
    private readonly List<byte> line = [];
    private double transcribed, aligned;

    public double Done
    {
        get
        {
            lock (gate) return BookEstimate.TranscriptionShare * transcribed + (1 - BookEstimate.TranscriptionShare) * aligned;
        }
    }

    public override void Write(byte[] buffer, int offset, int count) => Write(buffer.AsSpan(offset, count));

    public override void Write(ReadOnlySpan<byte> buffer)
    {
        lock (gate)
            foreach (var value in buffer)
            {
                if (value is (byte)'\n' or (byte)'\r')
                {
                    Read(Encoding.UTF8.GetString([.. line]));
                    line.Clear();
                }
                else if (line.Count < LineLimit) line.Add(value);
            }
    }

    public override Task WriteAsync(byte[] buffer, int offset, int count, CancellationToken cancellationToken)
    {
        Write(buffer.AsSpan(offset, count));
        return Task.CompletedTask;
    }

    public override ValueTask WriteAsync(ReadOnlyMemory<byte> buffer, CancellationToken cancellationToken = default)
    {
        Write(buffer.Span);
        return ValueTask.CompletedTask;
    }

    private void Read(string text)
    {
        if (Step().Match(text) is not { Success: true } match) return;
        var done = int.Parse(match.Groups[2].ValueSpan, CultureInfo.InvariantCulture);
        var total = int.Parse(match.Groups[3].ValueSpan, CultureInfo.InvariantCulture);
        if (total <= 0) return;
        var share = Math.Clamp(done / (double)total, 0, 1);
        if (match.Groups[1].Value == "Transcribed window") transcribed = Math.Max(transcribed, share);
        else
        {
            transcribed = 1;
            aligned = Math.Max(aligned, share);
        }
    }

    [System.Text.RegularExpressions.GeneratedRegex(@"\A\s*(Transcribed window|Aligned passage) ([0-9]{1,9})/([0-9]{1,9})\s*\z")]
    private static partial System.Text.RegularExpressions.Regex Step();

    public override bool CanRead => false;
    public override bool CanSeek => false;
    public override bool CanWrite => true;
    public override long Length => throw new NotSupportedException();
    public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
    public override void Flush() { }
    public override int Read(byte[] buffer, int offset, int count) => throw new NotSupportedException();
    public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
    public override void SetLength(long value) => throw new NotSupportedException();
}

/// <param name="inference">Test hook replacing the engine: transcript, audio, output directory, language and the engine log stream.</param>
internal sealed class BookMedia(string modelDirectory, Func<string, string, string, string, Stream, CancellationToken, Task>? inference = null)
{
    private const int TextLimit = 10_000_000;

    /// <summary>How often the aligning stage's progress is read from the engine log and stored.</summary>
    internal static TimeSpan ProgressInterval { get; set; } = TimeSpan.FromSeconds(15);

    /// <param name="measured">Receives the decoded audio length when alignment starts, before the long stage.</param>
    public async Task<(string File, bool Review, double AudioSeconds)> Align(string archive, string root, BookPackage job,
        Func<BookJobStatus, int, Task> progress, CancellationToken cancellation, Func<double, Task>? measured = null)
    {
        await progress(BookJobStatus.Preparing, 15);
        var inputs = Directory.CreateDirectory(Path.Combine(root, "inputs")).FullName;
        var (tracks, text) = await Extract(archive, inputs, job.Limits, cancellation);
        if (new FileInfo(text).Length > TextLimit) throw new CloudException("INVALID_TEXT");
        var chapters = job.Chapters;
        if (chapters && job.ChapterTitles!.Count != tracks.Length) throw new CloudException("INVALID_ARCHIVE");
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
            await progress(BookJobStatus.Preparing, 15 + 15 * (index + 1) / tracks.Length);
        }
        var list = Path.Combine(normalized, "tracks.txt");
        await File.WriteAllLinesAsync(list, files.Select(file => $"file '{file}'"), cancellation);
        var audio = Path.Combine(root, "audio.m4a");
        await Ffmpeg(["-f", "concat", "-safe", "1", "-i", list, "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart", audio], cancellation);
        var audioDuration = await Probe(audio, cancellation);
        await progress(BookJobStatus.Aligning, BookEstimate.AligningStart);
        if (measured is not null) await measured(audioDuration);
        var output = Path.Combine(root, "alignment");
        await using var log = new AlignmentProgress();
        var aligning = inference is not null ? inference(transcript, audio, output, job.Language, log, cancellation)
            : AlignmentPipeline.Align(transcript, audio, output,
                new AlignmentSettings(job.Language, "base", ModelDirectory: modelDirectory, Guided: true, AllowUntimed: true, Format: "srt"),
                cancellation, log: log);
        var reported = BookEstimate.AligningStart;
        while (!aligning.IsCompleted)
        {
            await Task.WhenAny(aligning, Task.Delay(ProgressInterval, cancellation));
            cancellation.ThrowIfCancellationRequested();
            var percent = BookEstimate.AligningProgress(log.Done);
            if (aligning.IsCompleted || percent <= reported || percent >= BookEstimate.AligningEnd) continue;
            await progress(BookJobStatus.Aligning, percent);
            reported = percent;
        }
        await aligning;
        await progress(BookJobStatus.Validating, BookEstimate.AligningEnd);
        AlignmentReportView record;
        using (var report = JsonDocument.Parse(await File.ReadAllTextAsync(Path.Combine(output, "alignment.json"), cancellation)))
            record = AlignmentReportView.Read(report.RootElement);
        var words = BookTimings.Read(record);
        var cues = BookTimings.ReadCues(record);
        BookTimings.Validate(cues, audioDuration);
        var review = record.RequiresReview;
        var package = Directory.CreateDirectory(Path.Combine(root, "book")).FullName;
        var manifest = new List<PackageTrack>();
        File.Copy(transcript, Path.Combine(package, "transcript.txt"));
        if (chapters)
        {
            var offsets = new double[files.Count + 1];
            for (var index = 0; index < files.Count; index++)
                offsets[index + 1] = offsets[index] + await Probe(Path.Combine(normalized, files[index]), cancellation);
            var runs = BookPackage.ChapterRuns(files.Count);
            var chapterOf = new int[files.Count];
            for (var index = 0; index < runs.Count; index++)
                for (var file = runs[index].Start.Value; file < runs[index].End.Value; file++) chapterOf[file] = index;
            var grouped = runs.Select(_ => new List<AlignedWord>()).ToArray();
            foreach (var word in words)
            {
                var location = Array.BinarySearch(offsets, (word.Start + word.End) / 2);
                var source = location >= 0 ? location : ~location - 1;
                grouped[chapterOf[Math.Clamp(source, 0, files.Count - 1)]].Add(word);
            }
            for (var index = 0; index < runs.Count; index++)
            {
                var run = runs[index];
                var start = offsets[run.Start.Value];
                var id = $"chapter-{index + 1:000}";
                var chapter = Directory.CreateDirectory(Path.Combine(package, id)).FullName;
                var outputAudio = Path.Combine(chapter, "audio.m4a");
                string[] input = ["-i", Path.Combine(normalized, files[run.Start.Value])];
                if (run.End.Value - run.Start.Value > 1)
                {
                    var runList = Path.Combine(normalized, $"{id}.txt");
                    await File.WriteAllLinesAsync(runList, files.Take(run).Select(file => $"file '{file}'"), cancellation);
                    input = ["-f", "concat", "-safe", "1", "-i", runList];
                }
                await Ffmpeg([.. input, "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart", outputAudio], cancellation);
                var duration = await Probe(outputAudio, cancellation);
                var name = job.ChapterTitle(run);
                var track = new ChapterTrack
                {
                    Id = id, Title = string.Concat(name.EnumerateRunes().Take(500).Select(rune => rune.ToString())),
                    Audio = $"{id}/audio.m4a", AlignmentStatus = "untimed",
                };
                var clipped = grouped[index].Count == 0;
                var timed = new List<AlignedWord>();
                foreach (var word in grouped[index])
                {
                    var shifted = (Start: word.Start - start, End: word.End - start);
                    var clamped = Math.Clamp(shifted.Start, 0, duration);
                    var end = Math.Clamp(shifted.End, clamped, duration);
                    if (clamped != shifted.Start || end != shifted.End) clipped = true;
                    timed.Add(word with { Start = clamped, End = end });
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
                    track = track with
                    {
                        Subtitle = $"{id}/subtitles.srt", WordTimings = $"{id}/words.json",
                        AlignmentStatus = review || clipped ? "review-required" : "aligned",
                    };
                }
                review |= clipped;
                manifest.Add(track);
                await progress(BookJobStatus.Validating, 85 + 9 * (index + 1) / runs.Count);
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
            manifest.Add(new WholeBookTrack { Title = job.Title, AlignmentStatus = review ? "review-required" : "aligned" });
        }
        await File.WriteAllTextAsync(Path.Combine(package, "manifest.json"), BookJson.Serialize(new BookPackageManifest
        {
            Title = job.Title, SourceLanguage = job.Language, Tracks = manifest,
        }), cancellation);
        var result = Path.Combine(root, "book.book.zip");
        ZipFile.CreateFromDirectory(package, result);
        return (result, review, audioDuration);

        void CopyIfPresent(string name, string target)
        {
            var file = Path.Combine(inputs, name);
            if (File.Exists(file)) File.Copy(file, Path.Combine(package, target));
        }
    }

    internal static async Task<(string[] Audio, string Text)> Extract(string source, string destination, BookInputLimits limits,
        CancellationToken cancellation)
    {
        var size = new FileInfo(source).Length;
        if (size <= 0 || size > limits.Archive) throw new CloudException("INPUT_TOO_LARGE", 413);
        try
        {
            using var archive = ZipFile.OpenRead(source);
            if (archive.Entries.Count > 1000 || archive.Entries.Sum(entry => entry.Length) > limits.Expanded)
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
            // Exactly three fields, duplicates included, so the field count is checked on the document itself.
            if (document.RootElement.ValueKind != JsonValueKind.Object || document.RootElement.EnumerateObject().Count() != 3)
                throw new CloudException("INVALID_ARCHIVE");
            var manifest = document.RootElement.Deserialize<BookInputView>()!;
            if (manifest.SchemaVersion != 1) throw new CloudException("INVALID_ARCHIVE");
            var tracks = (manifest.Audio ?? []).ToArray();
            var text = manifest.Text ?? "";
            if (tracks.Length is < 1 or > BookPackage.MaxTracks || tracks.Distinct(StringComparer.Ordinal).Count() != tracks.Length ||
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
            var probe = json.RootElement.ValueKind == JsonValueKind.Object ? json.RootElement.Deserialize<AudioProbe>()! : new AudioProbe();
            var streams = probe.Streams ?? [];
            if (!double.TryParse(probe.Format?.Duration, NumberStyles.Float, CultureInfo.InvariantCulture, out var duration) ||
                !double.IsFinite(duration) || duration <= 0 || !streams.Any(stream => stream?.CodecType == "audio") ||
                streams.Any(stream => stream?.CodecType == "video" && stream.Disposition?.AttachedPic != 1))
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
