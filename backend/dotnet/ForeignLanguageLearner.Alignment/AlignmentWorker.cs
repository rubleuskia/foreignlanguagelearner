using System.Diagnostics;
using System.Globalization;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.DynamoDBv2;
using Amazon.S3;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment;

internal sealed class WorkerError(string code, JsonObject? diagnostics = null) : Exception(code)
{
    public JsonObject Diagnostics { get; } = diagnostics ?? new JsonObject();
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
        return await worker.Run(JsonNode.Parse(Required("ALIGNMENT_INPUT"))!.AsObject(), TaskArn, linked.Token, timeout.Token);
    }

    private static async Task<string> TaskArn(CancellationToken cancellation)
    {
        if (Environment.GetEnvironmentVariable("ECS_TASK_ARN") is { Length: > 0 } arn) return arn;
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(2) };
        var endpoint = Required("ECS_CONTAINER_METADATA_URI_V4").TrimEnd('/') + "/task";
        var value = JsonNode.Parse(await http.GetStringAsync(endpoint, cancellation))!.AsObject().Text("TaskARN");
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

    public async Task<int> Run(JsonObject spec, Func<CancellationToken, Task<string>> task,
        CancellationToken cancellation, CancellationToken timeout)
    {
        var id = spec["job_id"]?.ToString();
        if (!Guid.TryParseExact(id, "D", out _))
        {
            WriteExit("unknown", 1, code: "INFRASTRUCTURE_FAILURE");
            return 1;
        }
        try
        {
            if (spec.Number("schema_version") != 1 || spec.Text("profile_id") != "base-guided-v1" || !Directory.Exists(model))
                throw new WorkerError("INFRASTRUCTURE_FAILURE");
            if (pilot && spec.Text("language") != "pl") throw new WorkerError("INVALID_TEXT");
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
                var (key, version) = await storage.PublishJson(id, "outcome.json", new JsonObject
                {
                    ["schema_version"] = 1, ["job_id"] = id, ["attempt"] = 1, ["error_code"] = code,
                    ["diagnostic_artifacts"] = (error as WorkerError)?.Diagnostics ?? new JsonObject(),
                }, finish.Token);
                await repo.RecordOutput(id, key, version, success: false, Now, finish.Token);
                WriteExit(id, 1, "outcome", key, version, code);
            }
            catch (Exception) { WriteExit(id, 1, code: "INFRASTRUCTURE_FAILURE"); }
            return 1;
        }
    }

    private async Task<(string Key, string Version)> Process(string id, JsonObject spec, CancellationToken cancellation)
    {
        using var temporary = new WorkerDirectory();
        var audio = Path.Combine(temporary.Path, "audio.input");
        var transcript = Path.Combine(temporary.Path, "transcript.txt");
        var output = Path.Combine(temporary.Path, "output");
        var audioInput = spec["audio"]!.AsObject();
        var textInput = spec["text"]!.AsObject();
        await repo.Stage(id, "downloading", Now, cancellation);
        await storage.Download(audioInput, audio, 1_000_000_000, cancellation);
        await storage.Download(textInput, transcript, 10_000_000, cancellation);
        var duration = await Probe(audio, pilot ? 300 : 3600, cancellation);
        await repo.Stage(id, "aligning", Now, cancellation);
        try
        {
            await AlignmentPipeline.Run(transcript, audio, output,
                new AlignmentSettings(spec.Text("language"), "base", ModelDirectory: model, Guided: true,
                    AllowUntimed: spec["allow_untimed_words"]?.GetValue<bool>() == true), cancellation);
        }
        catch (ForeignLanguageLearner.Cloud.CloudException error)
        {
            var diagnostic = new JsonObject();
            foreach (var name in new[] { "alignment-failed.json", "normalized.txt" })
            {
                var path = Path.Combine(output, name);
                if (File.Exists(path) && new FileInfo(path).Length is > 0 and < 10_000_000)
                    diagnostic[name] = await storage.PublishFile(id, $"diagnostics/{name}", path, cancellation);
            }
            throw new WorkerError(error.Code == "ALIGNMENT_FAILED" ? "INFRASTRUCTURE_FAILURE" : error.Code, diagnostic);
        }

        await repo.Stage(id, "validating", Now, cancellation);
        var files = new Dictionary<string, string> { ["srt"] = "subtitles.srt", ["vtt"] = "subtitles.vtt", ["json"] = "alignment.json" };
        if (files.Values.Any(file => new FileInfo(Path.Combine(output, file)).Length >= 10_000_000)) throw new WorkerError("OUTPUT_TOO_LARGE");
        await using var raw = File.OpenRead(Path.Combine(output, files["json"]));
        var report = (await JsonNode.ParseAsync(raw, cancellationToken: cancellation))!.AsObject();
        var cues = ValidateCues(report["cues"] as JsonArray, duration);
        var words = report["alignment"]?["segments"]?.AsArray().Sum(segment => segment!["words"]!.AsArray().Count)
            ?? throw new WorkerError("INVALID_TIMINGS");
        await repo.Stage(id, "uploading", Now, cancellation);
        var artifacts = new JsonObject();
        foreach (var (kind, file) in files) artifacts[kind] = await storage.PublishFile(id, file, Path.Combine(output, file), cancellation);
        return await storage.PublishJson(id, "manifest.json", new JsonObject
        {
            ["schema_version"] = 1, ["job_id"] = id, ["attempt"] = 1, ["profile_id"] = spec.Copy("profile_id"),
            ["image_digest"] = image, ["language"] = spec.Copy("language"), ["artifacts"] = artifacts,
            ["inputs"] = new JsonObject { ["audio"] = Input(audioInput), ["text"] = Input(textInput) },
            ["requires_review"] = report["requires_review"]?.GetValue<bool>() ?? false,
            ["counts"] = new JsonObject
            {
                ["cues"] = cues, ["words"] = words, ["untimed_words"] = report["untimed_words"]?.AsArray().Count ?? 0,
                ["engine_duplicate_words"] = report["alignment"]?["engine_duplicate_words"]?.AsArray().Count ?? 0,
            },
        }, cancellation);
    }

    internal static int ValidateCues(JsonArray? cues, double duration)
    {
        if (cues is null || cues.Count == 0) throw new WorkerError("INVALID_TIMINGS");
        var previous = 0d;
        foreach (var value in cues)
        {
            if (value is not JsonObject cue || cue["start"] is not JsonValue start || cue["end"] is not JsonValue end ||
                start.GetValueKind() != JsonValueKind.Number || end.GetValueKind() != JsonValueKind.Number ||
                !double.TryParse(start.ToJsonString(), CultureInfo.InvariantCulture, out var from) ||
                !double.TryParse(end.ToJsonString(), CultureInfo.InvariantCulture, out var to) ||
                !double.IsFinite(from) || !double.IsFinite(to) || from < previous || from >= to)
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
        var probe = JsonNode.Parse(raw)!.AsObject();
        var streams = probe["streams"]!.AsArray().Select(stream => stream!.AsObject()).ToArray();
        var audioStreams = streams.Where(stream => stream["codec_type"]?.ToString() == "audio").ToArray();
        if (streams.Any(stream => stream["codec_type"]?.ToString() == "video" && (stream["disposition"]?["attached_pic"]?.GetValue<int>() ?? 0) != 1) ||
            audioStreams.Length == 0 || audioStreams.Any(stream => !Codecs.Contains(stream["codec_name"]?.ToString() ?? "")) ||
            !double.TryParse(probe["format"]?["duration"]?.ToString(), CultureInfo.InvariantCulture, out var duration) ||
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

    private static JsonObject Input(JsonObject source) => new() { ["version_id"] = source.Copy("version_id"), ["sha256"] = source.Copy("sha256") };
    private long Now => clock.GetUtcNow().ToUnixTimeSeconds();

    private static void WriteExit(string id, int status, string? pointer = null, string? key = null, string? version = null, string? code = null)
    {
        var value = new JsonObject { ["job_id"] = id, ["worker_exit_code"] = status };
        if (status == 75) value["duplicate_claim"] = true;
        if (pointer is not null)
        {
            value[$"{pointer}_key"] = key;
            value[$"{pointer}_version_id"] = version;
        }
        if (code is not null) value["safe_error_code"] = code;
        Console.WriteLine(value.ToJsonString());
    }

    private sealed class WorkerDirectory : IDisposable
    {
        public string Path { get; } = Directory.CreateTempSubdirectory("alignment-").FullName;
        public void Dispose() => Directory.Delete(Path, recursive: true);
    }
}
