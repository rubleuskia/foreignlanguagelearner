using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.AlignmentTools;
using System.IO.Compression;
using System.Text.Json;
using System.Text.Json.Nodes;
using Xunit;
using static ForeignLanguageLearner.AlignmentTools.BookFiles;

public sealed class BatchTests : IDisposable
{
    private readonly string root = Directory.CreateTempSubdirectory("alignment-batch-").FullName;

    [Fact]
    public async Task TwentyEightTracksPublishAndOnlyTheSelectedTrackIsReprocessed()
    {
        var manifest = CreateManifest(28);
        var first = Path.Combine(root, "first");
        var second = Path.Combine(root, "second");
        var settings = new AlignmentSettings("pl", Format: "srt");
        Assert.Equal(0, await BatchAlignment.Run(manifest, first, settings, null, null, default, Infer, new string('a', 64), Probe));
        var report = JsonSerializer.Deserialize<BatchReport>(File.ReadAllText(Path.Combine(first, "batch-report.json")))!;
        Assert.Equal(28, report.Tracks.Count);
        using var archive = ZipFile.OpenRead(Path.Combine(first, "book.book.zip"));
        Assert.NotNull(archive.GetEntry("audio/027.mp3"));
        Assert.NotNull(archive.GetEntry("word-timings/027.json"));
        var timing = JsonNode.Parse(archive.GetEntry("word-timings/027.json")!.Open())!.AsObject();
        Assert.Equal("word27", timing["words"]![0]!["text"]!.ToString());
        var called = new List<string>();
        Assert.Equal(0, await BatchAlignment.Run(manifest, second, settings, first, "001", default,
            async (file, text, ct) => { called.Add(Path.GetFileName(file)); return await Infer(file, text, ct); }, new string('a', 64), Probe));
        Assert.Equal(new[] { "001.mp3" }, called);
        Assert.True(File.Exists(Path.Combine(second, "book.book.zip")));
        Assert.Equal(File.ReadAllText(Path.Combine(first, "tracks", "000", "alignment.json")),
            File.ReadAllText(Path.Combine(second, "tracks", "000", "alignment.json")));
    }

    [Fact]
    public async Task FailedTrackPreventsBookPublicationAndInvalidCoverageFailsBeforeInference()
    {
        var manifest = CreateManifest(3);
        var output = Path.Combine(root, "failed");
        var settings = new AlignmentSettings("pl", Format: "srt");
        var result = await BatchAlignment.Run(manifest, output, settings, null, null, default,
            (audio, text, ct) => TextMismatch(audio, text, ct), new string('a', 64), Probe);
        Assert.Equal(1, result);
        Assert.False(Directory.Exists(Path.Combine(output, "book")));
        Assert.Equal("001", Assert.Single(JsonSerializer.Deserialize<BatchReport>(File.ReadAllText(Path.Combine(output, "batch-report.json")))!.FailedTrackIds));
        var changed = ReadManifest(manifest).Document;
        changed["tracks"]![1]!["textRange"]!["startWord"] = 0;
        Write(manifest, changed);
        var attempted = false;
        await Assert.ThrowsAsync<InvalidDataException>(() => BatchAlignment.Run(manifest, Path.Combine(root, "invalid"), settings, null, null, default,
            (audio, text, ct) => { attempted = true; return Infer(audio, text, ct); }, new string('a', 64), Probe));
        Assert.False(attempted);
    }

    [Fact]
    public async Task SavedWordTimingsValidateSourceTextHashAndOffset()
    {
        var raw = await Infer("fixture", "word", default);
        var report = new TrackReportView { TrackId = "008", Alignment = EngineAlignment.Read(raw), OffsetSeconds = 1 };
        var subtitle = "1\n00:00:00,000 --> 00:00:05,000\nword\n";
        var value = JsonNode.Parse(WordTimings(report, subtitle, "008", new string('a', 64), 5));
        Assert.Equal(1, value!["words"]![0]!["start"]!.GetValue<double>());
        Assert.Equal(2, value["words"]![0]!["end"]!.GetValue<double>());
        Assert.Throws<InvalidDataException>(() => WordTimings(report, subtitle, "009", new string('a', 64), 5));
        Assert.Throws<ForeignLanguageLearner.Cloud.CloudException>(() => WordTimings(report, subtitle.Replace("word", "wrong"), "008", new string('a', 64), 5));
    }

    private static Task<double> Probe(string audio, CancellationToken ct) => Task.FromResult(2.0);
    private static Task<JsonObject> Infer(string audio, string text, CancellationToken ct) => Task.FromResult(new JsonObject
    {
        ["segments"] = new JsonArray(new JsonObject { ["words"] = new JsonArray(new JsonObject { ["word"] = text, ["start"] = 0, ["end"] = 1 }) }),
    });
    private static Task<JsonObject> TextMismatch(string audio, string text, CancellationToken ct) =>
        Infer(audio, Path.GetFileName(audio) == "001.mp3" ? "wrong" : text, ct);

    private string CreateManifest(int count)
    {
        var folder = Directory.CreateDirectory(Path.Combine(root, "input")).FullName;
        var text = string.Join(' ', Enumerable.Range(0, count).Select(index => $"word{index}"));
        File.WriteAllText(Path.Combine(folder, "transcript.txt"), text);
        var tracks = new JsonArray();
        for (var index = 0; index < count; index++)
        {
            var id = $"{index:000}";
            var name = id + ".mp3";
            File.WriteAllText(Path.Combine(folder, name), id);
            tracks.Add(new JsonObject
            {
                ["id"] = id, ["title"] = id, ["audio"] = name, ["alignmentStatus"] = "untimed",
                ["textRange"] = new JsonObject { ["startWord"] = index, ["endWord"] = index + 1 },
            });
        }
        var path = Path.Combine(folder, "manifest.json");
        Write(path, new JsonObject
        {
            ["format"] = Format, ["schemaVersion"] = 1, ["sourceLanguage"] = "pl", ["title"] = "Synthetic book", ["transcript"] = "transcript.txt",
            ["tracks"] = tracks, ["textMapping"] = new JsonObject
            { ["normalization"] = Normalization, ["normalizedSHA256"] = HashText(text), ["wordCount"] = count },
        });
        return path;
    }

    public void Dispose() => Directory.Delete(root, true);
}
