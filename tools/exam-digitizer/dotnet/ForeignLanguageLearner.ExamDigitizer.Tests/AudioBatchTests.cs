using System.Text.Json.Nodes;
using ForeignLanguageLearner.ExamDigitizer;
using Xunit;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizerTests;

public sealed class AudioBatchTests : IDisposable
{
    private static readonly Settings DefaultSettings = new("base", "pl", 6);
    private readonly DirectoryInfo temporary = Directory.CreateTempSubdirectory("fll-audio-batch-test-");
    private readonly AudioJob[] jobs;
    private readonly string root;
    private readonly string sources;
    private readonly FakeEngine engine = new();
    private int loads;

    public AudioBatchTests()
    {
        root = RealPath(Directory.CreateDirectory(Path.Combine(temporary.FullName, "output")).FullName);
        sources = RealPath(Directory.CreateDirectory(Path.Combine(temporary.FullName, "sources")).FullName);
        jobs = [CreateJob(1), CreateJob(2)];
        SaveIndex();
    }

    [Fact]
    public async Task OneModelServesTheBatchAndCompletedArtifactsAreReusable()
    {
        Assert.Equal(0, await Batch().Execute(default));
        Assert.Equal(1, loads);
        Assert.Equal(new[] { "audio-1.mp3", "audio-2.mp3" }, engine.Calls);
        foreach (var job in jobs)
        {
            var artifacts = Artifacts(job);
            var quality = Recognition.ValidateCache(artifacts, job.Sources.Audio, DefaultSettings);
            Assert.False(quality["forced_alignment_executed"]!.GetValue<bool>());
            Assert.False(quality["task_occurrences_verified"]!.GetValue<bool>());
            Assert.False(quality["human_review_performed"]!.GetValue<bool>());
            Assert.Contains("Żółty", File.ReadAllText(Path.Combine(artifacts, Recognition.TextFile)));
            Assert.True(File.Exists(Path.Combine(artifacts, "rough-transcription.srt")));
            Assert.Empty(Directory.EnumerateDirectories(Path.GetDirectoryName(artifacts)!, ".stage-*"));
        }
        Assert.Equal(0, await Batch().Execute(default));
        Assert.Equal(2, Count("cached"));
        Assert.Equal(1, loads);
        Assert.Equal(2, engine.Calls.Count);
    }

    [Fact]
    public async Task CorruptCacheIsRetainedUntilRetryQuarantinesIt()
    {
        Assert.Equal(0, await Batch().Execute(default));
        var artifact = Path.Combine(Artifacts(jobs[0]), Recognition.TextFile);
        File.WriteAllText(artifact, "Operator annotation");
        Assert.Equal(1, await Batch().Execute(default));
        Assert.Equal(1, Count("failed"));
        Assert.Equal(1, Count("cached"));
        Assert.Equal("Operator annotation", File.ReadAllText(artifact));
        Assert.Equal(0, await Batch(retry: true).Execute(default));
        var rejected = Assert.Single(Directory.EnumerateDirectories(Path.GetDirectoryName(Artifacts(jobs[0]))!, "rejected-asr-*"));
        Assert.Equal("Operator annotation", File.ReadAllText(Path.Combine(rejected, Recognition.TextFile)));
    }

    [Fact]
    public async Task OriginalChangeDuringRecognitionFailsOneJobBeforePublication()
    {
        engine.Mutate = path => { if (Path.GetFileName(path) == "audio-1.mp3") File.WriteAllText(path, "changed"); };
        Assert.Equal(1, await Batch().Execute(default));
        Assert.Equal(1, Count("failed"));
        Assert.Equal(1, Count("completed"));
        Assert.False(Directory.Exists(Artifacts(jobs[0])));
        Assert.True(Directory.Exists(Artifacts(jobs[1])));
        var status = Read<JsonObject>(Path.Combine(Path.GetDirectoryName(Artifacts(jobs[0]))!, "status.json"));
        Assert.Contains("differs from the download manifest", status["error"]!.GetValue<string>());
    }

    [Fact]
    public async Task OriginalCorruptionFailsEvenWithValidCache()
    {
        Assert.Equal(0, await Batch().Execute(default));
        File.WriteAllText(Path.Combine(sources, jobs[0].Sources.Audio.Path), "changed");
        Assert.Equal(1, await Batch().Execute(default));
        Assert.Equal(1, Count("cached"));
        Assert.Equal(1, Count("failed"));
        Assert.Equal(2, engine.Calls.Count);
    }

    [Fact]
    public async Task OutOfBoundsTimesAreRetainedWithoutAnInvalidSrt()
    {
        engine.End = 9;
        Assert.Equal(0, await Batch().Execute(default));
        var folder = Artifacts(jobs[0]);
        var quality = Read<JsonObject>(Path.Combine(folder, Recognition.QualityFile));
        Assert.Equal(9, quality["timestamp_review_issues"]![0]!["end"]!.GetValue<int>());
        Assert.False(File.Exists(Path.Combine(folder, "rough-transcription.srt")));
        var result = Read<JsonObject>(Path.Combine(folder, Recognition.ResultFile));
        Assert.Equal(9, result["segments"]![0]!["end"]!.GetValue<int>());
    }

    [Fact]
    public async Task CacheRejectsChangedSettingsAndUnlistedFiles()
    {
        Assert.Equal(0, await Batch().Execute(default));
        Assert.Equal(1, await Batch(settings: DefaultSettings with { Model = "tiny" }).Execute(default));
        Assert.Equal(2, Count("failed"));
        var folder = Artifacts(jobs[0]);
        File.WriteAllText(Path.Combine(folder, "unlisted.txt"), "unlisted");
        Assert.Contains("unlisted", Assert.Throws<InvalidDataException>(() =>
            Recognition.ValidateCache(folder, jobs[0].Sources.Audio, DefaultSettings)).Message);
    }

    [Fact]
    public void LockRejectsConcurrentBatchAndReleasesWhenDisposed()
    {
        using (AudioBatch.Lock(root))
            Assert.Throws<IOException>(() => AudioBatch.Lock(root));
        using var reacquired = AudioBatch.Lock(root);
    }

    [Fact]
    public void PathsCannotEscapeTheBatchThroughTraversalOrSymlinks()
    {
        var original = jobs[0];
        jobs[0] = original with { Directory = "../escape" };
        SaveIndex();
        Assert.Throws<InvalidDataException>(() => Batch().LoadJobs());
        jobs[0] = original;
        SaveIndex();
        var folder = Directory.CreateDirectory(Path.Combine(root, original.Directory));
        Directory.CreateSymbolicLink(Path.Combine(folder.FullName, "audio"), sources);
        Assert.Throws<InvalidDataException>(() => Batch().LoadJobs());
    }

    [Fact]
    public async Task ReviewedPackageMayBeSkippedOnlyWhenItBindsTheOriginalAudio()
    {
        var pilot = Directory.CreateDirectory(Path.Combine(root, "pilot"));
        var exam = Path.Combine(pilot.FullName, "exam.json");
        void WritePilot(string sha256) => WriteJson(exam, Node(new { id = "pilot", revision = "revision", sources = new[] { new { id = "audio", sha256 } } }));
        jobs[0] = jobs[0] with { ExistingPackage = pilot.FullName };
        SaveIndex();
        WritePilot(jobs[0].Sources.Audio.Sha256);
        Assert.Equal(0, await Batch().Execute(default));
        Assert.Equal(1, Count("existing_reviewed"));
        Assert.Equal("audio-2.mp3", Assert.Single(engine.Calls));
        WritePilot(new string('f', 64));
        Assert.Equal(1, await Batch().Execute(default));
        Assert.Equal(1, Count("failed"));
    }

    private AudioJob CreateJob(int number)
    {
        var name = $"audio-{number}.mp3";
        var path = Path.Combine(sources, name);
        File.WriteAllText(path, $"original recording {number}");
        var source = new AudioSource(name, $"https://example.test/{name}", new FileInfo(path).Length, Digest(path));
        return new AudioJob($"2024/session/B{number}", $"2024/session/B{number}", new AudioJobSources(source), null);
    }

    private void SaveIndex() => WriteJson(Path.Combine(root, "batch-index.json"), Node(new BatchIndex("1.0", sources, jobs)));
    private int Count(string key) => Read<JsonObject>(Path.Combine(root, "audio-run-status.json"))[key]!.GetValue<int>();
    private string Artifacts(AudioJob job) => Path.Combine(root, job.Directory, "audio", "asr");
    private AudioBatch Batch(bool retry = false, Settings? settings = null) => new(root, sources, settings ?? DefaultSettings, retry,
        _ => { loads++; return Task.FromResult<ITranscriptionEngine>(engine); }, (_, _) => Task.FromResult(5d));
    public void Dispose() => temporary.Delete(recursive: true);

    private sealed class FakeEngine : ITranscriptionEngine
    {
        public JsonObject Metadata { get; } = new() { ["producer"] = "test engine", ["torch_version"] = "none" };
        public List<string> Calls { get; } = [];
        public Action<string>? Mutate { get; set; }
        public int End { get; set; } = 1;

        public Task<JsonObject> Transcribe(string path, string language, CancellationToken cancellation)
        {
            Calls.Add(Path.GetFileName(path));
            Mutate?.Invoke(path);
            return Task.FromResult((JsonObject)Node(new
            {
                language, segments = new[] { new { start = 0, end = End, text = " Żółty kot słucha. ", words = new[] { new { word = "kot", start = 0.2, end = 0.4 } } } },
            }));
        }
        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}
