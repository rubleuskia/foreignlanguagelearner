using ForeignLanguageLearner.Cloud;
using System.Diagnostics;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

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
            var startup = inference.Exchange(new InferenceStartRequest(settings.Device, settings.Model,
                settings.ModelDirectory is { } path ? Path.GetFullPath(path) : null, fingerprintModel), ct);
            if (memory is not null)
                while (!startup.IsCompleted)
                {
                    memory(inference.PeakMemory);
                    await Task.WhenAny(startup, Task.Delay(1000, ct));
                    ct.ThrowIfCancellationRequested();
                }
            var result = await startup;
            inference.ModelDigest = result.ModelDigest;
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

    /// <summary>Aligns one track and returns the engine's <c>alignment</c> document, which stays opaque (see <see cref="EngineAlignment"/>).</summary>
    public async Task<JsonObject> Align(string audio, string text, AlignmentSettings settings, CancellationToken ct)
    {
        var result = await Exchange(new InferenceAlignRequest(Path.GetFullPath(audio), text, settings.Language, settings.Guided, settings.TokenStep), ct);
        return result.Alignment ?? throw new InvalidDataException("Inference returned no alignment");
    }

    private async Task<InferenceResponse> Exchange<T>(T request, CancellationToken ct)
    {
        await process.StandardInput.WriteLineAsync(JsonSerializer.Serialize(request).AsMemory(), ct);
        await process.StandardInput.FlushAsync(ct);
        var line = await process.StandardOutput.ReadLineAsync(ct);
        if (line is null) throw new IOException("Alignment inference exited without a result");
        var response = JsonSerializer.Deserialize<InferenceResponse>(line) ?? throw new InvalidDataException("Invalid inference response");
        if (response.Error is { } error)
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

#region Engine protocol

// One JSON line per request and per response on the engine's stdin/stdout (tools/subtitle-aligner/align.py).

internal sealed record InferenceStartRequest(
    [property: JsonPropertyName("device")] string Device,
    [property: JsonPropertyName("model")] string Model,
    [property: JsonPropertyName("model_dir")] string? ModelDirectory,
    [property: JsonPropertyName("fingerprint_model")] bool FingerprintModel);

internal sealed record InferenceAlignRequest(
    [property: JsonPropertyName("audio")] string Audio,
    [property: JsonPropertyName("text")] string Text,
    [property: JsonPropertyName("language")] string Language,
    [property: JsonPropertyName("guided")] bool Guided,
    [property: JsonPropertyName("token_step")] int TokenStep);

internal sealed record InferenceResponse
{
    [JsonPropertyName("error")] public string? Error { get; init; }
    [JsonPropertyName("model_digest")] public string? ModelDigest { get; init; }
    /// <summary>Opaque engine output, copied verbatim into <c>alignment.json</c>: segment and word records carry engine-specific
    /// fields (ids, probabilities, guidance) whose number formatting must survive unchanged.</summary>
    [JsonPropertyName("alignment")] public JsonObject? Alignment { get; init; }
}

#endregion

#region Report

/// <summary><c>alignment.json</c> written by <see cref="AlignmentPipeline"/>. Property order is part of the file format.</summary>
public record AlignmentReport
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("language")] public required string Language { get; init; }
    [JsonPropertyName("model")] public required string Model { get; init; }
    [JsonPropertyName("token_step")] public required int TokenStep { get; init; }
    [JsonPropertyName("guided")] public required bool Guided { get; init; }
    [JsonPropertyName("reused_alignment")] public required string? ReusedAlignment { get; init; }
    [JsonPropertyName("requires_review")] public required bool RequiresReview { get; init; }
    [JsonPropertyName("untimed_words")] public required IReadOnlyList<UntimedWord> UntimedWords { get; init; }
    [JsonPropertyName("offset_seconds")] public required double OffsetSeconds { get; init; }
    [JsonPropertyName("word_timestamps")] public string WordTimestamps { get; init; } = "relative to input audio";
    [JsonPropertyName("cue_timestamps")] public required string CueTimestamps { get; init; }
    [JsonPropertyName("cues")] public required IReadOnlyList<BookCue> Cues { get; init; }
    /// <summary>The engine document after duplicate repair, verbatim (see <see cref="InferenceResponse.Alignment"/>).</summary>
    [JsonPropertyName("alignment")] public required JsonObject Alignment { get; init; }

    /// <summary>The engine view of <see cref="Alignment"/>.</summary>
    [JsonIgnore] public EngineAlignment Engine => field ??= EngineAlignment.Read(Alignment);
}

/// <summary>Report of one track of a batch: adds the track identity, the review status and the reuse fingerprint.</summary>
public sealed record TrackAlignmentReport : AlignmentReport
{
    [JsonPropertyName("track_id"), JsonPropertyOrder(1)] public required string TrackId { get; init; }
    [JsonPropertyName("status"), JsonPropertyOrder(1)] public required string Status { get; init; }
    [JsonPropertyName("fingerprint"), JsonPropertyOrder(1)] public required TrackFingerprint? Fingerprint { get; init; }
}

/// <summary>Identity of one batch-aligned track: a previous report is reused only when its fingerprint is exactly this.</summary>
[JsonUnmappedMemberHandling(JsonUnmappedMemberHandling.Disallow)]
public sealed record TrackFingerprint
{
    [JsonPropertyName("audio_sha256"), JsonRequired] public required string AudioSha256 { get; init; }
    [JsonPropertyName("normalized_slice_sha256"), JsonRequired] public required string NormalizedSliceSha256 { get; init; }
    [JsonPropertyName("language"), JsonRequired] public required string Language { get; init; }
    [JsonPropertyName("model_weights_digest"), JsonRequired] public required string ModelWeightsDigest { get; init; }
    [JsonPropertyName("core_version"), JsonRequired] public required string CoreVersion { get; init; }
    [JsonPropertyName("parameters_sha256"), JsonRequired] public required string ParametersSha256 { get; init; }
}

/// <summary>A word whose start and end round to the same millisecond.</summary>
public sealed record UntimedWord(
    [property: JsonPropertyName("index")] int Index,
    [property: JsonPropertyName("word")] string Word,
    [property: JsonPropertyName("time")] double Time);

/// <summary>A saved <c>alignment.json</c> report or raw engine output passed back to the pipeline.</summary>
internal sealed record SavedAlignment
{
    [JsonPropertyName("language")] public string? Language { get; init; }
}

#endregion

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

    public static async Task<AlignmentReport> Align(string transcript, string audio, string output, AlignmentSettings settings,
        CancellationToken ct, string? savedAlignment = null, Stream? log = null, Action<long>? memory = null)
    {
        settings.Validate();
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("Output directory already exists");
        if (!File.Exists(audio) || new FileInfo(audio).Length == 0) throw new CloudException("INVALID_AUDIO");
        var text = ReadTranscript(transcript);
        JsonObject raw;
        if (savedAlignment is not null)
        {
            // Either a previous alignment.json (engine output under "alignment") or the engine output itself.
            var saved = JsonNode.Parse(await File.ReadAllTextAsync(savedAlignment, ct))!.AsObject();
            raw = saved["alignment"] as JsonObject ?? saved;
            if ((saved.Deserialize<SavedAlignment>()!.Language ?? raw.Deserialize<SavedAlignment>()!.Language) is { } language &&
                language != settings.Language)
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
        return Write(output, text, raw, settings, savedAlignment);
    }

    public static AlignmentReport Write(string output, string text, JsonObject raw, AlignmentSettings settings,
        string? savedAlignment = null, string? trackId = null, TrackFingerprint? fingerprint = null)
    {
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("Output directory already exists");
        raw = AlignmentWordRepair.SplitMergedWords(AlignmentWordRepair.RemoveEngineDuplicates(raw, text));
        var engine = EngineAlignment.Read(raw);
        AlignedWord[] words;
        try { words = BookTimings.ValidateWords(engine, text, settings.AllowUntimed); }
        catch (CloudException)
        {
            Directory.CreateDirectory(output);
            File.WriteAllText(Path.Combine(output, "alignment-failed.json"), raw.ToJsonString(OutputJson) + "\n");
            File.WriteAllText(Path.Combine(output, "normalized.txt"), text + "\n");
            throw;
        }
        var cues = BookTimings.Cues(words, settings.MaxChars, settings.MaxDuration, settings.MaxGap, settings.Offset);
        var untimed = words.Select((word, index) => (word, index)).Where(value => BookTimings.ToMs(value.word.Start) == BookTimings.ToMs(value.word.End))
            .Select(value => new UntimedWord(value.index, value.word.Word, value.word.Start)).ToArray();
        var review = untimed.Length > 0 || engine.EngineDuplicateWords is { Count: > 0 };
        var report = new AlignmentReport
        {
            Language = settings.Language, Model = settings.Model, TokenStep = settings.TokenStep,
            Guided = settings.Guided || engine.HasGuidance, ReusedAlignment = savedAlignment, RequiresReview = review,
            UntimedWords = untimed, OffsetSeconds = settings.Offset,
            CueTimestamps = trackId is null ? "milliseconds including offset" : "local milliseconds",
            Cues = cues, Alignment = raw,
        };
        if (trackId is not null)
            report = new TrackAlignmentReport
            {
                Language = report.Language, Model = report.Model, TokenStep = report.TokenStep, Guided = report.Guided,
                ReusedAlignment = report.ReusedAlignment, RequiresReview = review, UntimedWords = untimed, OffsetSeconds = report.OffsetSeconds,
                CueTimestamps = report.CueTimestamps, Cues = cues, Alignment = raw,
                TrackId = trackId, Status = review ? "review-required" : "aligned", Fingerprint = fingerprint,
            };
        var outputs = new Dictionary<string, string>();
        if (settings.Format is "srt" or "both") outputs["subtitles.srt"] = BookTimings.Subtitle(cues);
        if (settings.Format is "vtt" or "both") outputs["subtitles.vtt"] = BookTimings.Subtitle(cues, true);
        if (outputs.Values.Any(value => Encoding.UTF8.GetByteCount(value) >= 10_000_000)) throw new CloudException("OUTPUT_TOO_LARGE");
        outputs["alignment.json"] = JsonSerializer.Serialize(report, report.GetType(), OutputJson) + "\n";
        outputs["normalized.txt"] = text + "\n";
        Directory.CreateDirectory(output);
        foreach (var (name, value) in outputs) File.WriteAllText(Path.Combine(output, name), value);
        return report;
    }
}
