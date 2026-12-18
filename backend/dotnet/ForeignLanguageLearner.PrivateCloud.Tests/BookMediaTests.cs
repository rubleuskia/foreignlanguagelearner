using ForeignLanguageLearner.Alignment;
using System.Diagnostics;
using System.IO.Compression;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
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
        var error = await Assert.ThrowsAsync<CloudException>(() => BookMedia.Extract(archive, scratch.CreateSubdirectory("work").FullName, default));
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
        var error = await Assert.ThrowsAsync<CloudException>(() => BookMedia.Extract(archive, scratch.CreateSubdirectory("work").FullName, default));
        Assert.Equal("INVALID_ARCHIVE", error.Code);
    }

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
        var stages = new List<(string, int)>();
        var result = await new BookMedia(scratch.FullName, async (_, _, output, _, cancellation) =>
        {
            Directory.CreateDirectory(output);
            await File.WriteAllTextAsync(Path.Combine(output, "subtitles.srt"), "1\n00:00:00,000 --> 00:05:05,000\nA long book\n", cancellation);
            await File.WriteAllTextAsync(Path.Combine(output, "alignment.json"),
                """{"requires_review":false,"cues":[{"start":0,"end":305000,"text":"A long book"}],"alignment":{"segments":[{"words":[{"word":"A","start":0,"end":1},{"word":" long","start":1,"end":2},{"word":" book","start":2,"end":305}]}]}}""", cancellation);
        }).Align(input, scratch.CreateSubdirectory("work").FullName, new JsonObject { ["title"] = "Long book", ["language"] = "en" }, "upload",
            (stage, progress) => { stages.Add((stage, progress)); return Task.CompletedTask; }, default);
        Assert.False(result.Review);
        using var package = ZipFile.OpenRead(result.File);
        Assert.Contains(("aligning", 35), stages);
        var manifest = Content(package, "manifest.json");
        Assert.Equal("foreign-language-learner.book", manifest["format"]!.ToString());
        Assert.Equal("words.json", manifest["tracks"]![0]!["wordTimings"]!.ToString());
        Assert.Equal(305, Content(package, "words.json")["words"]![2]!["end"]!.GetValue<double>());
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
        var job = JsonNode.Parse("""{"title":"Book","language":"en","source_book":{"source":{"tracks":[{"title":"One"},{"title":"Two"}]}}}""")!.AsObject();
        var result = await new BookMedia(scratch.FullName, async (_, _, output, _, cancellation) =>
        {
            Directory.CreateDirectory(output);
            await File.WriteAllTextAsync(Path.Combine(output, "alignment.json"),
                """{"requires_review":false,"cues":[{"start":0,"end":3500,"text":"First chapter. Second chapter."}],"alignment":{"segments":[{"words":[{"word":"First","start":0,"end":0.5},{"word":" chapter.","start":0.5,"end":1.5},{"word":" Second","start":2.1,"end":2.5},{"word":" chapter.","start":2.5,"end":3.5}]}]}}""", cancellation);
        }).Align(input, scratch.CreateSubdirectory("work").FullName, job, "catalog_import", (_, _) => Task.CompletedTask, default);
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
