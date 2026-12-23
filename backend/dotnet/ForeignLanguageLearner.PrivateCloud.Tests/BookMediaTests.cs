using ForeignLanguageLearner.Alignment;
using System.Diagnostics;
using System.IO.Compression;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Books;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class BookMediaTests : IDisposable
{
    private readonly DirectoryInfo scratch = Directory.CreateTempSubdirectory("book-media-test-");

    [Theory]
    [InlineData("../outside.txt")]
    [InlineData("/absolute")]
    [InlineData("a\\b")]
    [InlineData("C:drive")]
    public async Task RejectsUnsafeArchiveNames(string name)
    {
        var archive = Archive(zip => Write(zip, name, "unsafe"));
        var error = await Assert.ThrowsAsync<CloudException>(() => BookMedia.Extract(archive, scratch.CreateSubdirectory("work").FullName, BookInputLimits.Upload, default));
        Assert.Equal("INVALID_ARCHIVE", error.Code);
    }

    [Fact]
    public async Task RejectsManifestWithoutAudio()
    {
        var archive = Archive(zip =>
        {
            Write(zip, "input.json", """{"schemaVersion":1,"audio":["missing.mp3"],"text":"text.txt"}""");
            Write(zip, "text.txt", "words");
        });
        var error = await Assert.ThrowsAsync<CloudException>(() => BookMedia.Extract(archive, scratch.CreateSubdirectory("work").FullName, BookInputLimits.Upload, default));
        Assert.Equal("INVALID_ARCHIVE", error.Code);
    }

    [Fact]
    public async Task ArchiveBoundsDependOnTheInputKind()
    {
        Assert.Equal(100_000_000, BookInputLimits.Upload.Archive);
        Assert.Equal(1_000_000_000, BookInputLimits.Upload.Expanded);
        Assert.Equal(2_000_000_000, BookInputLimits.Catalog.Archive);
        Assert.Same(BookInputLimits.Upload, new BookPackage("Upload", "pl", null).Limits);
        Assert.Same(BookInputLimits.Catalog, new BookPackage("Catalog", "pl", ["One"]).Limits);
        var archive = Archive(zip =>
        {
            Write(zip, "input.json", """{"schemaVersion":1,"audio":["a.mp3"],"text":"text.txt"}""");
            Write(zip, "a.mp3", new string('a', 1000));
            Write(zip, "text.txt", "words");
        });
        var size = new FileInfo(archive).Length;
        Assert.Equal("INPUT_TOO_LARGE", (await Assert.ThrowsAsync<CloudException>(() =>
            BookMedia.Extract(archive, scratch.CreateSubdirectory("small").FullName, new BookInputLimits(size - 1, 10_000), default))).Code);
        Assert.Equal("INVALID_ARCHIVE", (await Assert.ThrowsAsync<CloudException>(() =>
            BookMedia.Extract(archive, scratch.CreateSubdirectory("expanded").FullName, new BookInputLimits(size, 1000), default))).Code);
        var (audio, _) = await BookMedia.Extract(archive, scratch.CreateSubdirectory("fits").FullName, new BookInputLimits(size, 10_000), default);
        Assert.Single(audio);
    }

    [Theory]
    [InlineData(1, 1, 1)]
    [InlineData(100, 100, 1)]
    [InlineData(101, 51, 2)]
    [InlineData(116, 58, 2)]
    [InlineData(291, 97, 3)]
    [InlineData(500, 100, 5)]
    public void TracksBeyondTheImporterLimitAreJoinedIntoNeighbouringRuns(int tracks, int chapters, int size)
    {
        var runs = BookPackage.ChapterRuns(tracks);
        Assert.Equal(chapters, runs.Count);
        Assert.InRange(runs.Count, 1, BookPackage.MaxChapters);
        Assert.Equal(Enumerable.Range(0, tracks), runs.SelectMany(run => Enumerable.Range(run.Start.Value, run.End.Value - run.Start.Value)));
        Assert.All(runs.SkipLast(1), run => Assert.Equal(size, run.End.Value - run.Start.Value));
        Assert.InRange(runs[^1].End.Value - runs[^1].Start.Value, 1, size);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(501)]
    public void TrackCountsOutsideTheWorkerLimitAreRejected(int tracks) =>
        Assert.Equal("TRACK_LIMIT_EXCEEDED", Assert.Throws<CloudException>(() => BookPackage.ChapterRuns(tracks)).Code);

    [Fact]
    public void JoinedChapterTitlesKeepEveryTrackTitleInOrder() =>
        Assert.Equal("One / Two", new BookPackage("Book", "pl", ["One", "Two", "Three"]).ChapterTitle(new Range(0, 2)));

    [Fact]
    public void CueValidationUsesAudioDurationRatherThanAFiveMinuteLimit()
    {
        BookTimings.Validate([new BookCue(0, 600_000, "book")], 601);
        Assert.Equal("INVALID_TIMINGS", Assert.Throws<CloudException>(() =>
            BookTimings.Validate([new BookCue(0, 602_000, "book")], 601)).Code);
    }

    [BookFfmpegFact]
    public async Task FullLengthPackagePreservesWordTimingsOverFiveMinutes()
    {
        var audio = await Tone(306);
        var input = Archive(zip =>
        {
            zip.CreateEntryFromFile(audio, "audio.mp3");
            Write(zip, "input.json", """{"schemaVersion":1,"audio":["audio.mp3"],"text":"text.txt"}""");
            Write(zip, "text.txt", "A long book");
        });
        var stages = new List<(BookJobStatus, int)>();
        var result = await new BookMedia(scratch.FullName, async (_, _, output, _, _, cancellation) =>
        {
            Directory.CreateDirectory(output);
            await File.WriteAllTextAsync(Path.Combine(output, "subtitles.srt"), "1\n00:00:00,000 --> 00:05:05,000\nA long book\n", cancellation);
            await File.WriteAllTextAsync(Path.Combine(output, "alignment.json"),
                """{"requires_review":false,"cues":[{"start":0,"end":305000,"text":"A long book"}],"alignment":{"segments":[{"words":[{"word":"A","start":0,"end":1},{"word":" long","start":1,"end":2},{"word":" book","start":2,"end":305}]}]}}""", cancellation);
        }).Align(input, scratch.CreateSubdirectory("work").FullName, new BookPackage("Long book", "en", null),
            (stage, progress) => { stages.Add((stage, progress)); return Task.CompletedTask; }, default);
        Assert.False(result.Review);
        using var package = ZipFile.OpenRead(result.File);
        Assert.Contains((BookJobStatus.Aligning, 35), stages);
        var manifest = Content(package, "manifest.json");
        Assert.Equal("foreign-language-learner.book", manifest["format"]!.ToString());
        Assert.Equal("words.json", manifest["tracks"]![0]!["wordTimings"]!.ToString());
        Assert.Equal(305, Content(package, "words.json")["words"]![2]!["end"]!.GetValue<double>());
    }

    [BookFfmpegFact]
    public async Task AligningProgressFollowsTheEngineLogAndTheLengthIsReportedFirst()
    {
        var audio = await Tone(3);
        var input = Archive(zip =>
        {
            zip.CreateEntryFromFile(audio, "audio.mp3");
            Write(zip, "input.json", """{"schemaVersion":1,"audio":["audio.mp3"],"text":"text.txt"}""");
            Write(zip, "text.txt", "A book");
        });
        var events = new List<string>();
        var previous = BookMedia.ProgressInterval;
        BookMedia.ProgressInterval = TimeSpan.FromMilliseconds(20);
        try
        {
            await new BookMedia(scratch.FullName, async (_, _, output, _, log, cancellation) =>
            {
                await log.WriteAsync(System.Text.Encoding.UTF8.GetBytes("Transcribed window 1/1\nAligned passage 1/2\n"), cancellation);
                await Task.Delay(300, cancellation);
                Directory.CreateDirectory(output);
                await File.WriteAllTextAsync(Path.Combine(output, "subtitles.srt"), "1\n00:00:00,000 --> 00:00:02,000\nA book\n", cancellation);
                await File.WriteAllTextAsync(Path.Combine(output, "alignment.json"),
                    """{"requires_review":false,"cues":[{"start":0,"end":2000,"text":"A book"}],"alignment":{"segments":[{"words":[{"word":"A","start":0,"end":1},{"word":" book","start":1,"end":2}]}]}}""", cancellation);
            }).Align(input, scratch.CreateSubdirectory("work").FullName, new BookPackage("Book", "en", null),
                (stage, progress) => { events.Add($"{stage}:{progress}"); return Task.CompletedTask; }, default,
                seconds => { events.Add($"audio:{Math.Round(seconds)}"); return Task.CompletedTask; });
        }
        finally { BookMedia.ProgressInterval = previous; }
        var aligning = events.IndexOf("Aligning:35");
        Assert.Equal("audio:3", events[aligning + 1]);
        Assert.Equal("Aligning:72", events[aligning + 2]);
        Assert.Equal("Validating:85", events[aligning + 3]);
    }

    [BookFfmpegFact]
    public async Task ChaptersKeepTheOriginalBoundariesAndProvenance()
    {
        var audio = await Tone(2);
        var input = Archive(zip =>
        {
            zip.CreateEntryFromFile(audio, "one.mp3");
            zip.CreateEntryFromFile(audio, "two.mp3");
            Write(zip, "text.txt", "First chapter. Second chapter.");
            Write(zip, "provenance.json", """{"provider":"Wolne Lektury"}""");
            Write(zip, "input.json", """{"schemaVersion":1,"audio":["one.mp3","two.mp3"],"text":"text.txt"}""");
        });
        var job = new BookPackage("Book", "en", ["One", "Two"]);
        var result = await new BookMedia(scratch.FullName, async (_, _, output, _, _, cancellation) =>
        {
            Directory.CreateDirectory(output);
            await File.WriteAllTextAsync(Path.Combine(output, "alignment.json"),
                """{"requires_review":false,"cues":[{"start":0,"end":3500,"text":"First chapter. Second chapter."}],"alignment":{"segments":[{"words":[{"word":"First","start":0,"end":0.5},{"word":" chapter.","start":0.5,"end":1.5},{"word":" Second","start":2.1,"end":2.5},{"word":" chapter.","start":2.5,"end":3.5}]}]}}""", cancellation);
        }).Align(input, scratch.CreateSubdirectory("work").FullName, job, (_, _) => Task.CompletedTask, default);
        using var package = ZipFile.OpenRead(result.File);
        var tracks = Content(package, "manifest.json")["tracks"]!.AsArray();
        Assert.Equal(["One", "Two"], tracks.Select(track => track!["title"]!.GetValue<string>()));
        var words = tracks.Select(track =>
        {
            var timings = Content(package, track!["wordTimings"]!.GetValue<string>());
            Assert.Equal(track["id"]!.ToString(), timings["trackID"]!.ToString());
            Assert.True(timings["words"]!.AsArray()[^1]!["end"]!.GetValue<double>() < 2);
            return timings["words"]!.AsArray().Select(word => word!["text"]!.ToString());
        });
        Assert.Equal(["First", "chapter.", "Second", "chapter."], words.SelectMany(local => local));
        Assert.Equal("Wolne Lektury", Content(package, "provenance.json")["provider"]!.ToString());
    }

    [BookFfmpegFact]
    public async Task MoreTracksThanTheImporterAcceptsArePackagedAsJoinedChapters()
    {
        var audio = await Tone(1);
        const int tracks = BookPackage.MaxChapters + 1;
        var names = Enumerable.Range(1, tracks).Select(index => $"{index:000}.mp3").ToArray();
        var input = Archive(zip =>
        {
            foreach (var name in names) zip.CreateEntryFromFile(audio, name);
            Write(zip, "text.txt", string.Join(" ", Enumerable.Range(1, tracks).Select(index => $"w{index}")));
            Write(zip, "input.json", JsonSerializer.Serialize(new { schemaVersion = 1, audio = names, text = "text.txt" }));
        });
        // One word in the middle of every source track, on the joined book clock.
        var words = Enumerable.Range(0, tracks).Select(index => new { word = $" w{index + 1}", start = index + .2, end = index + .6 });
        var alignment = JsonSerializer.Serialize(new
        {
            requires_review = false, cues = new[] { new { start = 0, end = tracks * 1000 - 400, text = "words" } },
            alignment = new { segments = new[] { new { words } } },
        });
        var job = new BookPackage("Book", "pl", Enumerable.Range(1, tracks).Select(index => (string?)$"T{index}").ToArray());
        var result = await new BookMedia(scratch.FullName, async (_, _, output, _, _, cancellation) =>
        {
            Directory.CreateDirectory(output);
            await File.WriteAllTextAsync(Path.Combine(output, "alignment.json"), alignment, cancellation);
        }).Align(input, scratch.CreateSubdirectory("work").FullName, job, (_, _) => Task.CompletedTask, default);
        using var package = ZipFile.OpenRead(result.File);
        var chapters = Content(package, "manifest.json")["tracks"]!.AsArray();
        Assert.Equal(51, chapters.Count);
        Assert.Equal("T1 / T2", chapters[0]!["title"]!.GetValue<string>());
        Assert.Equal("T101", chapters[^1]!["title"]!.GetValue<string>());
        var first = Content(package, chapters[0]!["wordTimings"]!.GetValue<string>())["words"]!.AsArray();
        Assert.Equal(["w1", "w2"], first.Select(word => word!["text"]!.ToString()));
        Assert.InRange(first[1]!["start"]!.GetValue<double>(), 1.1, 1.3);
        var last = Content(package, chapters[^1]!["wordTimings"]!.GetValue<string>())["words"]!.AsArray();
        Assert.Equal("w101", Assert.Single(last)!["text"]!.ToString());
        Assert.InRange(last[0]!["start"]!.GetValue<double>(), .1, .3);
    }

    private async Task<string> Tone(int seconds)
    {
        var file = Path.Combine(scratch.FullName, "audio.mp3");
        var start = new ProcessStartInfo("ffmpeg") { UseShellExecute = false };
        foreach (var argument in new[] { "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440", "-t",
            seconds.ToString(System.Globalization.CultureInfo.InvariantCulture), "-ac", "1", "-ar", "16000", "-b:a", "16k", file })
            start.ArgumentList.Add(argument);
        using var process = Process.Start(start)!;
        await process.WaitForExitAsync();
        Assert.Equal(0, process.ExitCode);
        return file;
    }

    private string Archive(Action<ZipArchive> make)
    {
        var file = Path.Combine(scratch.FullName, "input.zip");
        using var zip = ZipFile.Open(file, ZipArchiveMode.Create);
        make(zip);
        return file;
    }

    private static void Write(ZipArchive zip, string name, string text)
    {
        using var writer = new StreamWriter(zip.CreateEntry(name).Open());
        writer.Write(text);
    }

    private static JsonNode Content(ZipArchive zip, string name)
    {
        using var stream = zip.GetEntry(name)!.Open();
        return JsonNode.Parse(stream)!;
    }

    public void Dispose() => scratch.Delete(recursive: true);
}

public sealed class BookFfmpegFactAttribute : FactAttribute
{
    public BookFfmpegFactAttribute()
    {
        var paths = (Environment.GetEnvironmentVariable("PATH") ?? "").Split(Path.PathSeparator);
        if (new[] { "ffmpeg", "ffprobe" }.Any(command => !paths.Any(path => File.Exists(Path.Combine(path, command)))))
            Skip = "The audio package fixtures require FFmpeg and ffprobe.";
    }
}
