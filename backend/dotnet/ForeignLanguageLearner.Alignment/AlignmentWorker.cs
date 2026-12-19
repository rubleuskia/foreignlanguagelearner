using System.Diagnostics;
using System.Globalization;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using Amazon;
using Amazon.DynamoDBv2;
using Amazon.S3;

namespace ForeignLanguageLearner.Alignment;

internal sealed class WorkerError(string code, IReadOnlyDictionary<string, StoredArtifact>? diagnostics = null) : Exception(code)
{
    public IReadOnlyDictionary<string, StoredArtifact> Diagnostics { get; } = diagnostics ?? new Dictionary<string, StoredArtifact>();
}

public static class AlignmentWorker
{
    public static async Task<int> Run()
    {
        using var dynamo = new AmazonDynamoDBClient(RegionEndpoint.EUNorth1);
        using var s3 = new AmazonS3Client(RegionEndpoint.EUNorth1);
        using var cancelled = new CancellationTokenSource();
        using var signal = PosixSignalRegistration.Create(PosixSignal.SIGTERM, context =>
        {
            context.Cancel = true;
            cancelled.Cancel();
        });
        using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(225));
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(timeout.Token, cancelled.Token);
        var repo = new AlignmentRepository(dynamo, Required("ALIGNMENT_TABLE"), null, null);
        var storage = new AlignmentArtifacts(s3, Required("ALIGNMENT_BUCKET"));
        var worker = new AlignmentAttempt(repo, storage, Required("MODEL_DIR"), Required("WORKER_IMAGE_DIGEST"),
            Environment.GetEnvironmentVariable("OPERATOR_ALIGNMENT_PILOT") == "pl-300-v1", TimeProvider.System);
        return await worker.Run(AlignmentAttempt.ParseInput(Required("ALIGNMENT_INPUT")), TaskArn, linked.Token, timeout.Token);
    }

    private static async Task<string> TaskArn(CancellationToken cancellation)
    {
        if (Environment.GetEnvironmentVariable("ECS_TASK_ARN") is { Length: > 0 } arn) return arn;
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(2) };
        var endpoint = Required("ECS_CONTAINER_METADATA_URI_V4").TrimEnd('/') + "/task";
        var value = JsonSerializer.Deserialize<TaskMetadata>(await http.GetStringAsync(endpoint, cancellation))?.TaskArn;
        return !string.IsNullOrEmpty(value) ? value : throw new WorkerError("INFRASTRUCTURE_FAILURE");
    }

    private static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
        ? value : throw new InvalidOperationException($"Missing {name}");
}

internal sealed class AlignmentAttempt(AlignmentRepository repo, AlignmentArtifacts storage, string model,
    string image, bool pilot, TimeProvider clock)
{
    private static readonly HashSet<string> Codecs =
        ["mp3", "aac", "alac", "pcm_s16le", "pcm_s24le", "pcm_s32le", "pcm_f32le"];

    /// <summary>Parses <c>ALIGNMENT_INPUT</c>. A document that is not a valid execution input yields an empty input, which is reported
    /// as an unknown job, as before typed parsing.</summary>
    public static AlignmentExecutionInput ParseInput(string json)
    {
        try { return JsonSerializer.Deserialize<AlignmentExecutionInput>(json) ?? new AlignmentExecutionInput(); }
        catch (JsonException) { return new AlignmentExecutionInput(); }
    }

    public async Task<int> Run(AlignmentExecutionInput spec, Func<CancellationToken, Task<string>> task,
        CancellationToken cancellation, CancellationToken timeout)
    {
        var id = spec.JobId;
        if (id is null || !Guid.TryParseExact(id, "D", out _))
        {
            WriteExit("unknown", 1, code: "INFRASTRUCTURE_FAILURE");
            return 1;
        }
        try
        {
            if (spec.SchemaVersion != 1 || spec.ProfileId != "base-guided-v1" || !Directory.Exists(model))
                throw new WorkerError("INFRASTRUCTURE_FAILURE");
            if (pilot && spec.Language != "pl") throw new WorkerError("INVALID_TEXT");
            if (!await repo.ClaimWorker(id, await task(cancellation), Now, cancellation))
            {
                WriteExit(id, 75);
                return 75;
            }
            var (key, version) = await Process(id, spec, cancellation);
            await repo.RecordOutput(id, key, version, success: true, Now, cancellation);
            WriteExit(id, 0, "manifest", key, version);
            return 0;
        }
        catch (Exception error)
        {
            var code = timeout.IsCancellationRequested ? "WORKER_TIMEOUT" : (error as WorkerError)?.Message ?? "INFRASTRUCTURE_FAILURE";
            try
            {
                using var finish = new CancellationTokenSource(TimeSpan.FromSeconds(15));
                var (key, version) = await storage.PublishJson(id, "outcome.json", new WorkerOutcome
                {
                    SchemaVersion = 1, JobId = id, Attempt = 1, ErrorCode = code,
                    DiagnosticArtifacts = (error as WorkerError)?.Diagnostics ?? new Dictionary<string, StoredArtifact>(),
                }, finish.Token);
                await repo.RecordOutput(id, key, version, success: false, Now, finish.Token);
                WriteExit(id, 1, "outcome", key, version, code);
            }
            catch (Exception) { WriteExit(id, 1, code: "INFRASTRUCTURE_FAILURE"); }
            return 1;
        }
    }

    private async Task<(string Key, string Version)> Process(string id, AlignmentExecutionInput spec, CancellationToken cancellation)
    {
        using var temporary = new WorkerDirectory();
        var audio = Path.Combine(temporary.Path, "audio.input");
        var transcript = Path.Combine(temporary.Path, "transcript.txt");
        var output = Path.Combine(temporary.Path, "output");
        var audioInput = spec.Audio ?? throw new InvalidDataException("Missing audio input");
        var textInput = spec.Text ?? throw new InvalidDataException("Missing text input");
        await repo.Stage(id, WorkerStage.Downloading, Now, cancellation);
        await storage.Download(audioInput, audio, 1_000_000_000, cancellation);
        await storage.Download(textInput, transcript, 10_000_000, cancellation);
        var duration = await Probe(audio, pilot ? 300 : 3600, cancellation);
        await repo.Stage(id, WorkerStage.Aligning, Now, cancellation);
        try
        {
            await AlignmentPipeline.Align(transcript, audio, output,
                new AlignmentSettings(spec.Language ?? throw new InvalidDataException("Missing language"), "base", ModelDirectory: model, Guided: true,
                    AllowUntimed: spec.AllowUntimedWords == true), cancellation);
        }
        catch (ForeignLanguageLearner.Cloud.CloudException error)
        {
            var diagnostic = new Dictionary<string, StoredArtifact>();
            foreach (var name in new[] { "alignment-failed.json", "normalized.txt" })
            {
                var path = Path.Combine(output, name);
                if (File.Exists(path) && new FileInfo(path).Length is > 0 and < 10_000_000)
                    diagnostic[name] = await storage.PublishFile(id, $"diagnostics/{name}", path, cancellation);
            }
            throw new WorkerError(error.Code == "ALIGNMENT_FAILED" ? "INFRASTRUCTURE_FAILURE" : error.Code, diagnostic);
        }

        await repo.Stage(id, WorkerStage.Validating, Now, cancellation);
        var files = new Dictionary<string, string> { ["srt"] = "subtitles.srt", ["vtt"] = "subtitles.vtt", ["json"] = "alignment.json" };
        if (files.Values.Any(file => new FileInfo(Path.Combine(output, file)).Length >= 10_000_000)) throw new WorkerError("OUTPUT_TOO_LARGE");
        await using var raw = File.OpenRead(Path.Combine(output, files["json"]));
        var report = await JsonSerializer.DeserializeAsync<AlignmentReportSummary>(raw, cancellationToken: cancellation)
            ?? throw new InvalidDataException("Empty alignment report");
        var cues = ValidateCues(report.Cues, duration);
        var words = report.Alignment?.Segments?.Sum(segment => segment.Words.Count) ?? throw new WorkerError("INVALID_TIMINGS");
        await repo.Stage(id, WorkerStage.Uploading, Now, cancellation);
        var artifacts = new Dictionary<string, StoredArtifact>();
        foreach (var (kind, file) in files) artifacts[kind] = await storage.PublishFile(id, file, Path.Combine(output, file), cancellation);
        return await storage.PublishJson(id, "manifest.json", new WorkerManifest
        {
            SchemaVersion = 1, JobId = id, Attempt = 1, ProfileId = spec.ProfileId, ImageDigest = image, Language = spec.Language,
            Artifacts = artifacts, Inputs = new ManifestInputs { Audio = Pin(audioInput), Text = Pin(textInput) },
            RequiresReview = report.RequiresReview ?? false,
            Counts = new Dictionary<string, long>
            {
                ["cues"] = cues, ["words"] = words, ["untimed_words"] = report.UntimedWords?.Count ?? 0,
                ["engine_duplicate_words"] = report.Alignment?.EngineDuplicateWords?.Count ?? 0,
            },
        }, cancellation);
    }

    internal static int ValidateCues(IReadOnlyList<ReportCue?>? cues, double duration)
    {
        if (cues is null || cues.Count == 0) throw new WorkerError("INVALID_TIMINGS");
        var previous = 0d;
        foreach (var cue in cues)
        {
            if (cue is not { Start: { } from, End: { } to } || !double.IsFinite(from) || !double.IsFinite(to) || from < previous || from >= to)
                throw new WorkerError("INVALID_TIMINGS");
            if (to > duration * 1000 + 100) throw new WorkerError("TIMING_OUT_OF_RANGE");
            previous = to;
        }
        return cues.Count;
    }

    internal static async Task<double> Probe(string audio, double limit, CancellationToken cancellation)
    {
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
            timeout.CancelAfter(TimeSpan.FromMinutes(1));
            var result = await RunProcess("ffprobe", ["-v", "error", "-show_entries",
                "format=duration:stream=codec_type,codec_name:stream_disposition=attached_pic", "-of", "json", audio], timeout.Token);
            if (result.ExitCode != 0 || result.Output.Length >= 65536) throw new WorkerError("INVALID_AUDIO");
            return ValidateProbe(result.Output, limit);
        }
        catch (Exception error) when (error is not WorkerError && !cancellation.IsCancellationRequested)
        {
            throw new WorkerError("INVALID_AUDIO");
        }
    }

    internal static double ValidateProbe(string raw, double limit)
    {
        var probe = JsonSerializer.Deserialize<ProbeReport>(raw) ?? throw new WorkerError("INVALID_AUDIO");
        var streams = probe.Streams;
        var audioStreams = streams.Where(stream => stream.CodecType == "audio").ToArray();
        if (streams.Any(stream => stream.CodecType == "video" && (stream.Disposition?.AttachedPic ?? 0) != 1) ||
            audioStreams.Length == 0 || audioStreams.Any(stream => !Codecs.Contains(stream.CodecName ?? "")) ||
            !double.TryParse(probe.Format?.Duration, CultureInfo.InvariantCulture, out var duration) ||
            !double.IsFinite(duration) || duration <= 0) throw new WorkerError("INVALID_AUDIO");
        return duration <= limit ? duration : throw new WorkerError("DURATION_LIMIT");
    }

    private static async Task<(int ExitCode, string Output, string Error)> RunProcess(string executable, IEnumerable<string> args, CancellationToken cancellation)
    {
        var info = new ProcessStartInfo(executable) { RedirectStandardOutput = true, RedirectStandardError = true };
        info.Environment.Clear();
        foreach (var key in new[] { "PATH", "LANG", "LC_ALL", "PYTHONDONTWRITEBYTECODE", "PYTHONUNBUFFERED", "MKL_NUM_THREADS", "OMP_NUM_THREADS" })
            if (Environment.GetEnvironmentVariable(key) is { } value) info.Environment[key] = value;
        foreach (var arg in args) info.ArgumentList.Add(arg);
        using var process = System.Diagnostics.Process.Start(info) ?? throw new WorkerError("INFRASTRUCTURE_FAILURE");
        var output = Capture(process.StandardOutput, keepTail: false);
        var error = Capture(process.StandardError, keepTail: true);
        try
        {
            await process.WaitForExitAsync(cancellation);
        }
        catch (OperationCanceledException)
        {
            try { process.Kill(entireProcessTree: true); }
            catch (InvalidOperationException) { }
            await Task.WhenAll(output, error);
            throw;
        }
        return (process.ExitCode, await output, await error);
    }

    private static async Task<string> Capture(StreamReader stream, bool keepTail)
    {
        const int limit = 65536;
        var value = new StringBuilder();
        var buffer = new char[4096];
        int read;
        while ((read = await stream.ReadAsync(buffer)) > 0)
        {
            if (keepTail && value.Length + read > limit) value.Remove(0, value.Length + read - limit);
            value.Append(buffer, 0, Math.Min(read, limit - value.Length));
        }
        return value.ToString();
    }

    private static InputPin Pin(ExecutionFile source) => new() { VersionId = source.VersionId, Sha256 = source.Sha256 };
    private long Now => clock.GetUtcNow().ToUnixTimeSeconds();

    private static void WriteExit(string id, int status, string? pointer = null, string? key = null, string? version = null, string? code = null)
    {
        var value = new WorkerExitLine
        {
            JobId = id, WorkerExitCode = status, DuplicateClaim = status == 75 ? true : null,
            ManifestKey = pointer == "manifest" ? key : null, ManifestVersionId = pointer == "manifest" ? version : null,
            OutcomeKey = pointer == "outcome" ? key : null, OutcomeVersionId = pointer == "outcome" ? version : null, SafeErrorCode = code,
        };
        Console.WriteLine(AlignmentJson.Serialize(value));
    }

    private sealed class WorkerDirectory : IDisposable
    {
        public string Path { get; } = Directory.CreateTempSubdirectory("alignment-").FullName;
        public void Dispose() => Directory.Delete(Path, recursive: true);
    }
}
