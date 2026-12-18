using ForeignLanguageLearner.Cloud;
using System.Diagnostics;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Alignment;

public sealed record AlignmentSettings(string Language = "pl", string Model = "small", string Device = "cpu",
    string? ModelDirectory = null, int TokenStep = 100, bool Guided = false, bool AllowUntimed = false,
    string Format = "both", int MaxChars = 42, double MaxDuration = 6, double MaxGap = .8, double Offset = 0)
{
    public void Validate()
    {
        if (Language is not ("en" or "fr" or "es" or "de" or "it" or "pl") ||
            Language != "en" && Path.GetFileNameWithoutExtension(Model.EndsWith(".pt", StringComparison.Ordinal) ? Model : Model + ".pt").EndsWith(".en", StringComparison.Ordinal))
            throw new CloudException("INVALID_TEXT");
        if (TokenStep is < 1 or > 442 || MaxChars < 1 || Device is not ("cpu" or "cuda") ||
            Format is not ("srt" or "vtt" or "both") || !double.IsFinite(MaxDuration) || MaxDuration <= 0 ||
            !double.IsFinite(MaxGap) || MaxGap < 0 || !double.IsFinite(Offset) || Offset < 0)
            throw new ArgumentException("Invalid alignment settings");
    }
}

/// <summary>One warm Python inference process. The host owns transport, validation, status and output artifacts.</summary>
public sealed class AlignmentInference : IAsyncDisposable
{
    private readonly Process process;
    private readonly Task errors;
    public string? ModelDigest { get; private set; }
    public long PeakMemory => process.HasExited ? 0 : process.PeakWorkingSet64;

    private AlignmentInference(Process process, Stream log)
    {
        this.process = process;
        errors = process.StandardError.BaseStream.CopyToAsync(log);
    }

    public static async Task<AlignmentInference> Start(AlignmentSettings settings, bool fingerprintModel,
        CancellationToken ct, Stream? log = null, string? pythonExecutable = null, string? scriptPath = null, Action<long>? memory = null)
    {
        settings.Validate();
        var script = scriptPath is null ? LocateScript() : Path.GetFullPath(scriptPath);
        var python = pythonExecutable ?? Environment.GetEnvironmentVariable("FLL_ALIGNMENT_PYTHON") ?? "python";
        var start = new ProcessStartInfo(python)
        {
            RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true,
            UseShellExecute = false, StandardInputEncoding = new UTF8Encoding(false), StandardOutputEncoding = Encoding.UTF8,
        };
        start.ArgumentList.Add(script);
        foreach (var key in start.Environment.Keys.Where(key => key.StartsWith("AWS_", StringComparison.Ordinal)).ToArray())
            start.Environment.Remove(key);
        start.Environment.Remove("OPENAI_API_KEY");
        var process = Process.Start(start) ?? throw new IOException("Unable to start alignment inference");
        var inference = new AlignmentInference(process, log ?? Stream.Null);
        try
        {
            var startup = inference.Exchange(new JsonObject
            {
                ["device"] = settings.Device, ["model"] = settings.Model,
                ["model_dir"] = settings.ModelDirectory is { } path ? Path.GetFullPath(path) : null,
                ["fingerprint_model"] = fingerprintModel,
            }, ct);
            if (memory is not null)
                while (!startup.IsCompleted)
                {
                    memory(inference.PeakMemory);
                    await Task.WhenAny(startup, Task.Delay(1000, ct));
                    ct.ThrowIfCancellationRequested();
                }
            var result = await startup;
            inference.ModelDigest = result["model_digest"]?.GetValue<string>();
            if (fingerprintModel && inference.ModelDigest is not { Length: 64 })
                throw new InvalidDataException("Model fingerprint missing");
            return inference;
        }
        catch
        {
            await inference.DisposeAsync();
            throw;
        }
    }

    public async Task<JsonObject> Align(string audio, string text, AlignmentSettings settings, CancellationToken ct)
    {
        var result = await Exchange(new JsonObject
        {
            ["audio"] = Path.GetFullPath(audio), ["text"] = text, ["language"] = settings.Language,
            ["guided"] = settings.Guided, ["token_step"] = settings.TokenStep,
        }, ct);
        return result["alignment"]?.AsObject() ?? throw new InvalidDataException("Inference returned no alignment");
    }

    private async Task<JsonObject> Exchange(JsonObject request, CancellationToken ct)
    {
        await process.StandardInput.WriteLineAsync(request.ToJsonString().AsMemory(), ct);
        await process.StandardInput.FlushAsync(ct);
        var line = await process.StandardOutput.ReadLineAsync(ct);
        if (line is null) throw new IOException("Alignment inference exited without a result");
        var response = JsonNode.Parse(line)?.AsObject() ?? throw new InvalidDataException("Invalid inference response");
        if (response["error"]?.GetValue<string>() is { } error)
        {
            var code = error.Contains("insufficient matching transcript anchors", StringComparison.OrdinalIgnoreCase) ? "INSUFFICIENT_ANCHORS" : "ALIGNMENT_FAILED";
            throw new CloudException(code);
        }
        return response;
    }

    private static string LocateScript()
    {
        foreach (var origin in new[] { Environment.CurrentDirectory, AppContext.BaseDirectory })
            for (var directory = new DirectoryInfo(origin); directory is not null; directory = directory.Parent)
            {
                var path = Path.Combine(directory.FullName, "tools", "subtitle-aligner", "align.py");
                if (File.Exists(path)) return path;
            }
        throw new FileNotFoundException("Cannot locate alignment ML source");
    }

    public async ValueTask DisposeAsync()
    {
        if (!process.HasExited)
        {
            try { process.Kill(entireProcessTree: true); }
            catch (InvalidOperationException) { }
        }
        await process.WaitForExitAsync();
        await errors;
        process.Dispose();
    }
}

public static class AlignmentPipeline
{
    private static readonly JsonSerializerOptions OutputJson = new() { WriteIndented = true, Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    public static string ReadTranscript(string path)
    {
        if (Path.GetExtension(path).ToLowerInvariant() != ".txt" || !File.Exists(path) || new FileInfo(path).Length is <= 0 or > 10_000_000)
            throw new CloudException("INVALID_TEXT");
        string normalized;
        try { normalized = BookTimings.Clean(new UTF8Encoding(false, true).GetString(File.ReadAllBytes(path))); }
        catch (DecoderFallbackException) { throw new CloudException("INVALID_TEXT"); }
        return normalized.Length > 0 ? normalized : throw new CloudException("INVALID_TEXT");
    }

    public static async Task<JsonObject> Run(string transcript, string audio, string output, AlignmentSettings settings,
        CancellationToken ct, string? savedAlignment = null, Stream? log = null, Action<long>? memory = null)
    {
        settings.Validate();
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("Output directory already exists");
        if (!File.Exists(audio) || new FileInfo(audio).Length == 0) throw new CloudException("INVALID_AUDIO");
        var text = ReadTranscript(transcript);
        JsonObject raw;
        if (savedAlignment is not null)
        {
            var saved = JsonNode.Parse(await File.ReadAllTextAsync(savedAlignment, ct))!.AsObject();
            raw = saved["alignment"] as JsonObject ?? saved;
            if ((saved["language"] ?? raw["language"])?.GetValue<string>() is { } language && language != settings.Language)
                throw new CloudException("INVALID_TEXT");
        }
        else
        {
            await using var inference = await AlignmentInference.Start(settings, false, ct, log, memory: memory);
            var operation = inference.Align(audio, text, settings, ct);
            if (memory is not null)
                while (!operation.IsCompleted)
                {
                    memory(inference.PeakMemory);
                    await Task.WhenAny(operation, Task.Delay(1000, ct));
                    ct.ThrowIfCancellationRequested();
                }
            raw = await operation;
        }
        return WriteOutput(output, text, raw, settings, savedAlignment);
    }

    public static JsonObject WriteOutput(string output, string text, JsonObject raw, AlignmentSettings settings,
        string? savedAlignment = null, string? trackId = null, JsonObject? fingerprint = null)
    {
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("Output directory already exists");
        raw = AlignmentWordRepair.RemoveEngineDuplicates(raw, text);
        AlignedWord[] words;
        try { words = BookTimings.ValidateWords(JsonSerializer.SerializeToElement(raw), text, settings.AllowUntimed); }
        catch (CloudException)
        {
            Directory.CreateDirectory(output);
            File.WriteAllText(Path.Combine(output, "alignment-failed.json"), raw.ToJsonString(OutputJson) + "\n");
            File.WriteAllText(Path.Combine(output, "normalized.txt"), text + "\n");
            throw;
        }
        var cues = BookTimings.Cues(words, settings.MaxChars, settings.MaxDuration, settings.MaxGap, settings.Offset);
        var untimed = new JsonArray(words.Select((word, index) => (word, index)).Where(value => BookTimings.ToMs(value.word.Start) == BookTimings.ToMs(value.word.End))
            .Select(value => (JsonNode)new JsonObject { ["index"] = value.index, ["word"] = value.word.Word, ["time"] = value.word.Start }).ToArray());
        var review = untimed.Count > 0 || raw["engine_duplicate_words"] is JsonArray duplicates && duplicates.Count > 0;
        var report = new JsonObject
        {
            ["schema_version"] = 1, ["language"] = settings.Language, ["model"] = settings.Model, ["token_step"] = settings.TokenStep,
            ["guided"] = settings.Guided || raw["guidance"] is not null, ["reused_alignment"] = savedAlignment, ["requires_review"] = review,
            ["untimed_words"] = untimed, ["offset_seconds"] = settings.Offset, ["word_timestamps"] = "relative to input audio",
            ["cue_timestamps"] = trackId is null ? "milliseconds including offset" : "local milliseconds",
            ["cues"] = new JsonArray(cues.Select(cue => (JsonNode)new JsonObject { ["start"] = cue.Start, ["end"] = cue.End, ["text"] = cue.Text }).ToArray()),
            ["alignment"] = raw.DeepClone(),
        };
        if (trackId is not null)
        {
            report["track_id"] = trackId;
            report["status"] = review ? "review-required" : "aligned";
            report["fingerprint"] = fingerprint?.DeepClone();
        }
        var outputs = new Dictionary<string, string>();
        if (settings.Format is "srt" or "both") outputs["subtitles.srt"] = BookTimings.Subtitle(cues);
        if (settings.Format is "vtt" or "both") outputs["subtitles.vtt"] = BookTimings.Subtitle(cues, true);
        if (outputs.Values.Any(value => Encoding.UTF8.GetByteCount(value) >= 10_000_000)) throw new CloudException("OUTPUT_TOO_LARGE");
        outputs["alignment.json"] = report.ToJsonString(OutputJson) + "\n";
        outputs["normalized.txt"] = text + "\n";
        Directory.CreateDirectory(output);
        foreach (var (name, value) in outputs) File.WriteAllText(Path.Combine(output, name), value);
        return report;
    }
}
