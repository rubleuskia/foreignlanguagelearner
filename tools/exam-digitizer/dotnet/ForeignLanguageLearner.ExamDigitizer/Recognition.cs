using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

/// <summary>Recognition settings; recorded in run status and in the ASR manifest, where they must match exactly for reuse.</summary>
[JsonUnmappedMemberHandling(JsonUnmappedMemberHandling.Disallow)]
internal sealed record Settings(
    [property: JsonPropertyName("model"), JsonRequired] string Model,
    [property: JsonPropertyName("language"), JsonRequired] string Language,
    [property: JsonPropertyName("threads"), JsonRequired] int Threads,
    [property: JsonPropertyName("device"), JsonRequired] string Device = "cpu");

/// <summary>The audio entry of a batch job, as stored in <c>batch-index.json</c>.</summary>
internal sealed record AudioSource(
    [property: JsonPropertyName("path")] string Path,
    [property: JsonPropertyName("url")] string Url,
    [property: JsonPropertyName("bytes")] long Bytes,
    [property: JsonPropertyName("sha256")] string Sha256)
{
    public IReadOnlyList<SourceRef> SourceRefs() => [SourceRef.Binding("audio", Url, Sha256)];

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

    /// <summary>The Stable-ts result, saved unchanged as <see cref="ResultFile"/> (see <see cref="TranscriptionReply.Result"/>).</summary>
    public JsonObject Result { get; } = result;

    public IReadOnlyList<RecognitionSegment?>? Segments { get; } = RecognitionView.Of(result).Segments;

    public RecognitionProvenance Provenance(Settings settings, ITranscriptionEngine engine, string path, string url, string hash,
        string resultHash, TimeSpan elapsed) => new()
    {
        Model = settings.Model, Language = settings.Language, Device = settings.Device,
        Producer = engine.Metadata.Producer, TorchVersion = engine.Metadata.TorchVersion,
        AudioSha256 = hash, AudioPath = path, AudioUrl = url, SourceId = "audio",
        TranscriptionSha256 = resultHash, TimestampUnit = TimestampUnit,
        ElapsedSeconds = Math.Round(elapsed.TotalSeconds, 3), ReviewStatus = Review,
    };

    public RecognitionQuality Quality(double duration, out Segment[] segments)
    {
        if (Segments is not { Count: > 0 } list)
            throw new InvalidDataException("Recognition returned no segments");
        segments = list.Select(segment => new Segment(
            FiniteNumber(segment?.Start), FiniteNumber(segment?.End),
            segment?.Text ?? throw new InvalidDataException("Malformed recognition segment"),
            segment.Words?.Count ?? 0)).ToArray();
        if (!segments.Any(segment => !string.IsNullOrWhiteSpace(segment.Text)))
            throw new InvalidDataException("Recognition returned only blank text");

        var issues = new List<TimestampIssue>();
        var previousStart = -1d;
        for (var index = 0; index < segments.Length; index++)
        {
            var (start, end, _, _) = segments[index];
            if (start < 0 || end <= start || end > duration + 0.5 || start < previousStart)
                issues.Add(new TimestampIssue(index, start, end, "bounds_or_order_requires_review"));
            previousStart = start;
        }
        return new RecognitionQuality
        {
            SegmentCount = segments.Length, WordCount = segments.Sum(segment => segment.WordCount), DurationSeconds = duration,
            TimestampReviewIssues = issues, ReviewStatus = Review, HumanReviewPerformed = false, ForcedAlignmentExecuted = false,
            TaskOccurrencesVerified = false,
        };
    }

    private static double FiniteNumber(double? value) =>
        value is { } number && double.IsFinite(number) ? number : throw new InvalidDataException("Recognition timestamps must be finite numbers");

    public static string Subtitles(Segment[] segments) => string.Join("\n\n", segments.Select((segment, index) =>
        $"{index + 1}\n{Timestamp(segment.Start)} --> {Timestamp(segment.End)}\n{segment.Text.Trim()}")) + "\n";

    private static string Timestamp(double seconds)
    {
        var time = TimeSpan.FromMilliseconds(Math.Round(seconds * 1000));
        return FormattableString.Invariant($"{(long)time.TotalHours:00}:{time.Minutes:00}:{time.Seconds:00},{time.Milliseconds:000}");
    }

    public static RecognitionQuality ValidateCache(string folder, AudioSource source, Settings settings)
    {
        var manifestPath = Path.Combine(folder, ManifestFile);
        if (Directory.ResolveLinkTarget(folder, false) is not null || File.ResolveLinkTarget(manifestPath, false) is not null)
            throw new InvalidDataException("Existing ASR folders and manifests must not be symlinks");
        RecognitionManifest manifest;
        try { manifest = Read<RecognitionManifest>(manifestPath); }
        catch (JsonException error) { throw new InvalidDataException("Existing ASR identity/settings differ; outputs were retained", error); }
        var refs = source.SourceRefs();
        if (manifest.SchemaVersion != "1.0" || manifest.SourceRefs?.SequenceEqual(refs) != true || manifest.Settings != settings)
            throw new InvalidDataException("Existing ASR identity/settings differ; outputs were retained");
        if (manifest.Artifacts is not { Count: > 0 } artifacts)
            throw new InvalidDataException("Existing ASR manifest is empty");
        var names = new HashSet<string>(StringComparer.Ordinal);
        foreach (var row in artifacts)
        {
            var name = row.Path ?? throw new InvalidDataException("Missing artifact path");
            var file = new FileInfo(Inside(folder, name));
            if (!names.Add(name) || row.SourceRefs?.SequenceEqual(refs) != true ||
                !file.Exists || row.Bytes != file.Length || row.Sha256 != Digest(file.FullName))
                throw new InvalidDataException("Existing ASR artifact differs; outputs were retained");
        }
        if (!Required.All(names.Contains)) throw new InvalidDataException("Existing ASR is incomplete");
        names.Add(ManifestFile);
        var entries = Directory.EnumerateFiles(folder, "*", new EnumerationOptions
        {
            RecurseSubdirectories = true, AttributesToSkip = FileAttributes.ReparsePoint,
        }).Select(file => Path.GetRelativePath(folder, file).Replace(Path.DirectorySeparatorChar, '/'));
        if (!names.SetEquals(entries)) throw new InvalidDataException("Existing ASR contains unlisted files; outputs were retained");
        var provenance = Read<ProvenanceBinding>(Path.Combine(folder, ProvenanceFile));
        if (provenance.AudioSha256 != source.Sha256 ||
            provenance.TranscriptionSha256 != Digest(Path.Combine(folder, ResultFile)) ||
            provenance.TimestampUnit != TimestampUnit)
            throw new InvalidDataException("Existing ASR provenance does not bind the original recording");
        return Read<RecognitionQuality>(Path.Combine(folder, QualityFile));
    }
}
