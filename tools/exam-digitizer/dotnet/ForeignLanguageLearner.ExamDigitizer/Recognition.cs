using System.Text.Json.Nodes;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

internal sealed record Settings(string Model, string Language, int Threads, string Device = "cpu");
internal sealed record AudioSource(string Path, string Url, long Bytes, string Sha256)
{
    public JsonNode SourceRefs() => Node(new[] { new { source_id = "audio", Url, Sha256 } });

    public string Verify(string root)
    {
        var path = Inside(root, Path);
        var file = new FileInfo(path);
        if (!file.Exists || file.Length != Bytes || Digest(path) != Sha256)
            throw new InvalidDataException("Original audio differs from the download manifest");
        return path;
    }
}

internal sealed record Segment(double Start, double End, string Text, int WordCount);

internal sealed class Recognition(JsonObject result)
{
    public const string Review = "machine_transcript_requires_review";
    public const string TimestampUnit = "seconds_relative_to_original_audio";
    public const string ResultFile = "rough-transcription.json";
    public const string ProvenanceFile = "rough-transcription.provenance.json";
    public const string TextFile = "rough-transcription.txt";
    public const string QualityFile = "quality-report.json";
    public const string ManifestFile = "artifact-manifest.json";
    private static readonly string[] Required = [ResultFile, ProvenanceFile, TextFile, QualityFile];

    public JsonObject Result { get; } = result;

    public JsonObject Provenance(Settings settings, ITranscriptionEngine engine, string path, string url, string hash,
        string resultHash, TimeSpan elapsed) => new()
    {
        ["model"] = settings.Model, ["language"] = settings.Language, ["device"] = settings.Device,
        ["producer"] = engine.Metadata["producer"]?.DeepClone(), ["torch_version"] = engine.Metadata["torch_version"]?.DeepClone(),
        ["audio_sha256"] = hash, ["audio_path"] = path, ["audio_url"] = url, ["source_id"] = "audio",
        ["transcription_sha256"] = resultHash, ["timestamp_unit"] = TimestampUnit,
        ["elapsed_seconds"] = Math.Round(elapsed.TotalSeconds, 3), ["review_status"] = Review,
    };

    public JsonObject Quality(double duration, out Segment[] segments)
    {
        if (Result["segments"] is not JsonArray { Count: > 0 } list)
            throw new InvalidDataException("Recognition returned no segments");
        segments = list.Select(segment => new Segment(
            FiniteNumber(segment?["start"]), FiniteNumber(segment?["end"]),
            segment?["text"]?.GetValue<string>() ?? throw new InvalidDataException("Malformed recognition segment"),
            (segment["words"] as JsonArray)?.Count ?? 0)).ToArray();
        if (!segments.Any(segment => !string.IsNullOrWhiteSpace(segment.Text)))
            throw new InvalidDataException("Recognition returned only blank text");

        var issues = new JsonArray();
        var previousStart = -1d;
        for (var index = 0; index < segments.Length; index++)
        {
            var (start, end, _, _) = segments[index];
            if (start < 0 || end <= start || end > duration + 0.5 || start < previousStart)
                issues.Add(Node(new { segment_index = index, start, end, reason = "bounds_or_order_requires_review" }));
            previousStart = start;
        }
        return new JsonObject
        {
            ["segment_count"] = segments.Length, ["word_count"] = segments.Sum(segment => segment.WordCount),
            ["duration_seconds"] = duration, ["timestamp_review_issues"] = issues, ["review_status"] = Review,
            ["human_review_performed"] = false, ["forced_alignment_executed"] = false, ["task_occurrences_verified"] = false,
        };
    }

    private static double FiniteNumber(JsonNode? value) =>
        value is JsonValue json && json.TryGetValue<double>(out var number) && double.IsFinite(number)
            ? number : throw new InvalidDataException("Recognition timestamps must be finite numbers");

    public static string Subtitles(Segment[] segments) => string.Join("\n\n", segments.Select((segment, index) =>
        $"{index + 1}\n{Timestamp(segment.Start)} --> {Timestamp(segment.End)}\n{segment.Text.Trim()}")) + "\n";

    private static string Timestamp(double seconds)
    {
        var time = TimeSpan.FromMilliseconds(Math.Round(seconds * 1000));
        return FormattableString.Invariant($"{(long)time.TotalHours:00}:{time.Minutes:00}:{time.Seconds:00},{time.Milliseconds:000}");
    }

    public static JsonObject ValidateCache(string folder, AudioSource source, Settings settings)
    {
        var manifestPath = Path.Combine(folder, ManifestFile);
        if (Directory.ResolveLinkTarget(folder, false) is not null || File.ResolveLinkTarget(manifestPath, false) is not null)
            throw new InvalidDataException("Existing ASR folders and manifests must not be symlinks");
        var manifest = Read<JsonObject>(manifestPath);
        if (manifest["schema_version"]?.ToString() != "1.0" || !JsonNode.DeepEquals(manifest["source_refs"], source.SourceRefs()) ||
            !JsonNode.DeepEquals(manifest["settings"], Node(settings)))
            throw new InvalidDataException("Existing ASR identity/settings differ; outputs were retained");
        if (manifest["artifacts"] is not JsonArray { Count: > 0 } artifacts)
            throw new InvalidDataException("Existing ASR manifest is empty");
        var names = new HashSet<string>(StringComparer.Ordinal);
        foreach (var row in artifacts)
        {
            var name = row?["path"]?.GetValue<string>() ?? throw new InvalidDataException("Missing artifact path");
            var file = new FileInfo(Inside(folder, name));
            if (!names.Add(name) || !JsonNode.DeepEquals(row!["source_refs"], source.SourceRefs()) ||
                !file.Exists || row["bytes"]?.GetValue<long>() != file.Length || row["sha256"]?.ToString() != Digest(file.FullName))
                throw new InvalidDataException("Existing ASR artifact differs; outputs were retained");
        }
        if (!Required.All(names.Contains)) throw new InvalidDataException("Existing ASR is incomplete");
        names.Add(ManifestFile);
        var entries = Directory.EnumerateFiles(folder, "*", new EnumerationOptions
        {
            RecurseSubdirectories = true, AttributesToSkip = FileAttributes.ReparsePoint,
        }).Select(file => Path.GetRelativePath(folder, file).Replace(Path.DirectorySeparatorChar, '/'));
        if (!names.SetEquals(entries)) throw new InvalidDataException("Existing ASR contains unlisted files; outputs were retained");
        var provenance = Read<JsonObject>(Path.Combine(folder, ProvenanceFile));
        if (provenance["audio_sha256"]?.ToString() != source.Sha256 ||
            provenance["transcription_sha256"]?.ToString() != Digest(Path.Combine(folder, ResultFile)) ||
            provenance["timestamp_unit"]?.ToString() != TimestampUnit)
            throw new InvalidDataException("Existing ASR provenance does not bind the original recording");
        return Read<JsonObject>(Path.Combine(folder, QualityFile));
    }
}
