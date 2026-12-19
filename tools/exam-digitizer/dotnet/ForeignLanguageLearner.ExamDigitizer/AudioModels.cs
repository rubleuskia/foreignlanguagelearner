using System.Text.Json;
using System.Text.Json.Serialization;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

/// <summary>A curated listening reference (<c>reference.json</c>). It is copied verbatim into the evidence directory, and its
/// <c>exam_id</c>, <c>audio</c>, <c>transcript</c> and task <c>source_refs</c> are passed through unchanged into
/// <c>audio.json</c>, so those stay untyped <see cref="JsonElement"/> values.</summary>
internal sealed record ListeningReference
{
    [JsonPropertyName("exam_id")] public JsonElement? ExamId { get; init; }
    [JsonPropertyName("audio")] public JsonElement? Audio { get; init; }
    [JsonPropertyName("transcript")] public JsonElement? Transcript { get; init; }
    [JsonPropertyName("tasks")] public IReadOnlyList<ReferenceTask>? Tasks { get; init; }

    /// <summary>The complete document, for the verbatim evidence copy.</summary>
    [JsonIgnore] public JsonElement Raw { get; init; }

    public static ListeningReference Load(string path)
    {
        var raw = Read<JsonElement>(path);
        if (raw.ValueKind != JsonValueKind.Object) throw new JsonException("Expected a reference object");
        return raw.Deserialize<ListeningReference>(JsonOptions)! with { Raw = raw };
    }

    public IReadOnlyList<ReferenceTask> TaskList => Tasks ?? [];

    /// <summary>The original recording's SHA-256 (<c>audio.sha256</c>).</summary>
    public string AudioSha256 => (Audio is { ValueKind: JsonValueKind.Object } audio ? audio.Deserialize<AudioHash>(JsonOptions)?.Sha256 : null)
        ?? throw new InvalidDataException("Missing exam field sha256");

    private sealed record AudioHash([property: JsonPropertyName("sha256"), JsonConverter(typeof(ScalarTextConverter))] string? Sha256);
}

internal sealed record ReferenceTask
{
    [JsonPropertyName("task_label"), JsonConverter(typeof(ScalarTextConverter))] public string? TaskLabel { get; init; }
    [JsonPropertyName("text"), JsonConverter(typeof(ScalarTextConverter))] public string? Text { get; init; }
    [JsonPropertyName("start_anchor"), JsonConverter(typeof(ScalarTextConverter))] public string? StartAnchor { get; init; }
    [JsonPropertyName("end_anchor"), JsonConverter(typeof(ScalarTextConverter))] public string? EndAnchor { get; init; }
    [JsonPropertyName("expected_occurrences")] public int? ExpectedOccurrences { get; init; }
    [JsonPropertyName("source_refs")] public JsonElement? SourceRefs { get; init; }
    [JsonPropertyName("search_only_normalizations")] public IReadOnlyList<SearchNormalization>? SearchOnlyNormalizations { get; init; }
    [JsonPropertyName("text_corrections")] public JsonElement? TextCorrections { get; init; }

    public string Label => Required(TaskLabel, "task_label");

    /// <summary>The expected number of occurrences, with the exam-field integer rules of <c>ExamPackageValidation.Number</c>.</summary>
    public int Expected => ExpectedOccurrences ?? throw new InvalidDataException("Missing or invalid integer exam field expected_occurrences");

    public static string Required(string? value, string field) => value ?? throw new InvalidDataException($"Missing exam field {field}");
}

internal sealed record SearchNormalization
{
    [JsonPropertyName("type"), JsonConverter(typeof(ScalarTextConverter))] public string? Type { get; init; }
    [JsonPropertyName("source_prefix"), JsonConverter(typeof(ScalarTextConverter))] public string? SourcePrefix { get; init; }
    [JsonPropertyName("search_prefix"), JsonConverter(typeof(ScalarTextConverter))] public string? SearchPrefix { get; init; }
    [JsonPropertyName("source_text_unchanged")] public bool? SourceTextUnchanged { get; init; }
    [JsonPropertyName("raw_recognition_unchanged")] public bool? RawRecognitionUnchanged { get; init; }
}

/// <summary>A rough transcription or a forced alignment, read for its word timestamps.</summary>
internal sealed record WordSegments([property: JsonPropertyName("segments")] IReadOnlyList<WordSegment>? Segments)
{
    public IEnumerable<RecognitionWord> Words => (Segments ?? []).SelectMany(segment => segment.Words ?? []);
}

internal sealed record WordSegment([property: JsonPropertyName("words")] IReadOnlyList<RecognitionWord>? Words);

/// <summary>The fields of a backend <c>alignment.json</c> report read by the audio tools.</summary>
internal sealed record AlignmentReport
{
    [JsonPropertyName("alignment"), JsonRequired] public required WordSegments Alignment { get; init; }
    [JsonPropertyName("untimed_words")] public IReadOnlyList<JsonElement>? UntimedWords { get; init; }
    [JsonPropertyName("requires_review")] public bool? RequiresReview { get; init; }
}

/// <summary><c>audio.json</c>: listening-task occurrences in the original recording.</summary>
internal sealed record AudioDocument
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;

    /// <summary>Copied from the reference; null when the reference has none.</summary>
    [JsonPropertyName("exam_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] public JsonElement ExamId { get; init; }

    /// <summary>The reference's original-audio identity, passed through unchanged, with the measured <c>duration_ms</c>. Packaging
    /// adds the bound <c>source_id</c>, <c>path</c> and <c>url</c>.</summary>
    [JsonPropertyName("source")] public required JsonElement Source { get; init; }

    /// <summary>The reference's transcript identity, passed through unchanged; null when the reference has none.</summary>
    [JsonPropertyName("reference_source"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] public JsonElement ReferenceSource { get; init; }

    [JsonPropertyName("timestamp_unit")] public string TimestampUnit { get; init; } = "milliseconds_relative_to_original_audio";
    [JsonPropertyName("review_status")] public string ReviewStatus { get; init; } = "requires_listening_review";
    [JsonPropertyName("tasks")] public required IReadOnlyList<AudioTask> Tasks { get; init; }
    [JsonPropertyName("report")] public required AudioReport Report { get; init; }

    [JsonIgnore] public int DurationMs => Source.Deserialize<SourceDuration>(JsonOptions)?.DurationMs
        ?? throw new InvalidDataException("Missing or invalid integer exam field duration_ms");

    private sealed record SourceDuration([property: JsonPropertyName("duration_ms")] int? DurationMs);
}

/// <summary>What verification reads from <c>audio.json</c>; the report and any other fields are left to the open document.</summary>
internal sealed record AudioDocumentView
{
    [JsonPropertyName("source")] public JsonElement? Source { get; init; }
    [JsonPropertyName("reference_source")] public JsonElement? ReferenceSource { get; init; }
    [JsonPropertyName("tasks")] public IReadOnlyList<AudioTask> Tasks { get; init; } = [];

    public int DurationMs => (Source is { ValueKind: JsonValueKind.Object } source ? source.Deserialize<SourceDuration>(JsonOptions)?.DurationMs : null)
        ?? throw new InvalidDataException("Missing or invalid integer exam field duration_ms");

    private sealed record SourceDuration([property: JsonPropertyName("duration_ms")] int? DurationMs);
}

internal sealed record AudioTask
{
    [JsonPropertyName("task_label")] public required string TaskLabel { get; init; }

    /// <summary>The reference task's source references, passed through unchanged; null when it has none.</summary>
    [JsonPropertyName("source_refs"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] public JsonElement SourceRefs { get; init; }

    [JsonPropertyName("occurrences")] public required IReadOnlyList<AudioOccurrence> Occurrences { get; init; }
}

internal sealed record AudioOccurrence
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("source_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? SourceId { get; init; }
    [JsonPropertyName("start_ms")] public required int StartMs { get; init; }
    [JsonPropertyName("end_ms")] public required int EndMs { get; init; }
    [JsonPropertyName("role")] public required string Role { get; init; }
    [JsonPropertyName("coverage"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Coverage { get; init; }
    [JsonPropertyName("method"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Method { get; init; }
    [JsonPropertyName("review_status"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ReviewStatus { get; init; }
    [JsonPropertyName("evidence")] public required OccurrenceEvidence Evidence { get; init; }

    [JsonPropertyName("aligned_speech_start_ms"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public int? AlignedSpeechStartMs { get; init; }

    [JsonPropertyName("aligned_speech_end_ms"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public int? AlignedSpeechEndMs { get; init; }
}

/// <summary>How an occurrence was located and checked; alignment, clip and quality appear after forced alignment, the waveform
/// comparison after verification.</summary>
internal sealed record OccurrenceEvidence
{
    [JsonPropertyName("start_anchor"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public AudioAnchors.Match? StartAnchor { get; init; }
    [JsonPropertyName("end_anchor"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public AudioAnchors.Match? EndAnchor { get; init; }

    [JsonPropertyName("alignment_path"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? AlignmentPath { get; init; }
    [JsonPropertyName("alignment_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? AlignmentSha256 { get; init; }
    [JsonPropertyName("clip"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public ClipEvidence? Clip { get; init; }
    [JsonPropertyName("quality"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public OccurrenceQuality? Quality { get; init; }
    [JsonPropertyName("repeat_waveform"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public WaveformComparison? RepeatWaveform { get; init; }
}

internal sealed record ClipEvidence
{
    [JsonPropertyName("derived_clip_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? DerivedClipSha256 { get; init; }
    [JsonPropertyName("original_source_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? OriginalSourceId { get; init; }
    [JsonPropertyName("original_source_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? OriginalSourceSha256 { get; init; }
    [JsonPropertyName("original_start_ms"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? OriginalStartMs { get; init; }
    [JsonPropertyName("original_end_ms"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? OriginalEndMs { get; init; }
}

internal sealed record OccurrenceQuality(
    [property: JsonPropertyName("word_count")] int WordCount,
    [property: JsonPropertyName("untimed_word_count")] int UntimedWordCount,
    [property: JsonPropertyName("requires_review")] bool RequiresReview,
    [property: JsonPropertyName("text_matches_reference")] bool TextMatchesReference,
    [property: JsonPropertyName("positive_word_fraction")] double PositiveWordFraction);

/// <summary>The <c>report</c> of <c>audio.json</c>: what <c>audio-markup</c> did, and the verification it later received.</summary>
internal sealed record AudioReport
{
    [JsonPropertyName("task_count"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? TaskCount { get; init; }
    [JsonPropertyName("occurrence_count"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? OccurrenceCount { get; init; }
    [JsonPropertyName("aligner"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Aligner { get; init; }
    [JsonPropertyName("aligner_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? AlignerSha256 { get; init; }
    [JsonPropertyName("forced_alignment_executed"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? ForcedAlignmentExecuted { get; init; }
    [JsonPropertyName("rough_transcription_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? RoughTranscriptionSha256 { get; init; }
    [JsonPropertyName("reference_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ReferenceSha256 { get; init; }
    [JsonPropertyName("human_listening_review_performed"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? HumanListeningReviewPerformed { get; init; }
    [JsonPropertyName("limits"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<string>? Limits { get; init; }
    [JsonPropertyName("verification_path"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? VerificationPath { get; init; }
    [JsonPropertyName("verification_sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? VerificationSha256 { get; init; }
    [JsonPropertyName("quality_summary"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public VerificationSummary? QualitySummary { get; init; }
}

/// <summary><c>evidence/&lt;occurrence&gt;/provenance.json</c> as written by <c>audio-markup</c>; verification later adds <c>reference_source</c> and <c>generated_artifacts</c> to the file as an open document.</summary>
internal sealed record OccurrenceProvenance
{
    /// <summary>The reference's original-audio identity, passed through unchanged.</summary>
    [JsonPropertyName("original_source"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] public JsonElement OriginalSource { get; init; }

    /// <summary>The reference task's source references, passed through unchanged.</summary>
    [JsonPropertyName("source_refs"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] public JsonElement SourceRefs { get; init; }

    [JsonPropertyName("original_interval_ms")] public required IReadOnlyList<int> OriginalIntervalMs { get; init; }
    [JsonPropertyName("reference_sha256")] public required string ReferenceSha256 { get; init; }
    [JsonPropertyName("timestamp_coordinates")] public required string TimestampCoordinates { get; init; }
}

internal sealed record GeneratedArtifact([property: JsonPropertyName("path")] string Path, [property: JsonPropertyName("sha256")] string Sha256);

/// <summary><c>evidence/task-&lt;label&gt;.provenance.json</c>: where the forced-alignment input text came from.</summary>
internal sealed record TaskTextProvenance(
    [property: JsonPropertyName("source")] JsonElement Source,
    [property: JsonPropertyName("source_refs")] JsonElement SourceRefs,
    [property: JsonPropertyName("artifact_path")] string ArtifactPath,
    [property: JsonPropertyName("artifact_sha256")] string ArtifactSha256,
    [property: JsonPropertyName("text_corrections")] JsonElement TextCorrections)
{
    [JsonPropertyName("note")] public string Note => "Speaker labels, item numbers and PDF decoration are excluded from forced-alignment input.";
}

/// <summary>Waveform comparison of a repeated passage with its first playback.</summary>
internal sealed record WaveformComparison
{
    [JsonPropertyName("status")] public required string Status { get; init; }
    [JsonPropertyName("probes")] public required IReadOnlyList<WaveformProbe> Probes { get; init; }
    [JsonPropertyName("offset_consistent_within_25ms")] public required bool OffsetConsistentWithin25ms { get; init; }
    [JsonPropertyName("reason"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Reason { get; init; }
}

internal sealed record WaveformProbe
{
    [JsonPropertyName("correlation")] public required double Correlation { get; init; }
    [JsonPropertyName("primary_local_start_ms")] public required int PrimaryLocalStartMs { get; init; }
    [JsonPropertyName("repeat_local_start_ms")] public required int RepeatLocalStartMs { get; init; }
    [JsonPropertyName("duration_ms")] public required int DurationMs { get; init; }
    [JsonPropertyName("primary_original_start_ms"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? PrimaryOriginalStartMs { get; init; }
    [JsonPropertyName("repeat_original_start_ms"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? RepeatOriginalStartMs { get; init; }
    [JsonPropertyName("repeat_offset_ms"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? RepeatOffsetMs { get; init; }
}

/// <summary><c>evidence/verification.json</c>.</summary>
internal sealed record VerificationReport
{
    [JsonPropertyName("schema_version")] public int SchemaVersion => 1;
    [JsonPropertyName("source")] public required JsonElement Source { get; init; }
    [JsonPropertyName("reference_source")] public required JsonElement ReferenceSource { get; init; }
    [JsonPropertyName("review_status")] public string ReviewStatus => "requires_listening_review";
    [JsonPropertyName("human_listening_review_performed")] public bool HumanListeningReviewPerformed => false;
    [JsonPropertyName("summary")] public required VerificationSummary Summary { get; init; }
    [JsonPropertyName("tasks")] public required IReadOnlyList<VerifiedTask> Tasks { get; init; }
    [JsonPropertyName("method")] public VerificationMethod Method { get; } = new();
}

internal sealed record VerificationMethod
{
    [JsonPropertyName("repeat_probes_per_passage")] public int RepeatProbesPerPassage => 2;
    [JsonPropertyName("probe_duration_ms")] public int ProbeDurationMs => 8000;
    [JsonPropertyName("minimum_waveform_correlation")] public double MinimumWaveformCorrelation => 0.98;
    [JsonPropertyName("maximum_repeat_offset_drift_ms")] public int MaximumRepeatOffsetDriftMs => 25;
    [JsonPropertyName("search_normalization")] public string SearchNormalization => "ASR anchors only: lowercase and diacritic folding; official text retained.";
}

internal sealed record VerificationSummary
{
    [JsonPropertyName("task_count")] public required int TaskCount { get; init; }
    [JsonPropertyName("occurrence_count")] public required int OccurrenceCount { get; init; }
    [JsonPropertyName("all_official_text_matches")] public bool AllOfficialTextMatches { get; init; } = true;
    [JsonPropertyName("all_bounds_valid")] public bool AllBoundsValid { get; init; } = true;
    [JsonPropertyName("no_overlaps")] public bool NoOverlaps { get; init; } = true;
    [JsonPropertyName("word_count")] public required int WordCount { get; init; }
    [JsonPropertyName("untimed_word_count")] public required int UntimedWordCount { get; init; }
    [JsonPropertyName("untimed_percentage")] public required double UntimedPercentage { get; init; }
    [JsonPropertyName("repeated_passages_checked")] public required int RepeatedPassagesChecked { get; init; }
    [JsonPropertyName("repeated_passages_waveform_passed")] public required int RepeatedPassagesWaveformPassed { get; init; }
}

internal sealed record VerifiedTask(
    [property: JsonPropertyName("task_label")] string TaskLabel,
    [property: JsonPropertyName("source_refs")] JsonElement SourceRefs,
    [property: JsonPropertyName("expected_occurrences")] int ExpectedOccurrences,
    [property: JsonPropertyName("observed_occurrences")] int ObservedOccurrences,
    [property: JsonPropertyName("occurrences")] IReadOnlyList<VerifiedOccurrence> Occurrences);

internal sealed record VerifiedOccurrence
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("start_ms")] public required int StartMs { get; init; }
    [JsonPropertyName("end_ms")] public required int EndMs { get; init; }
    [JsonPropertyName("official_text_matches")] public bool OfficialTextMatches => true;
    [JsonPropertyName("word_count")] public required int WordCount { get; init; }
    [JsonPropertyName("untimed_word_count")] public required int UntimedWordCount { get; init; }
    [JsonPropertyName("untimed_percentage")] public required double UntimedPercentage { get; init; }
    [JsonPropertyName("start_anchor_score")] public double? StartAnchorScore { get; init; }
    [JsonPropertyName("end_anchor_score")] public double? EndAnchorScore { get; init; }
    [JsonPropertyName("repeat_waveform"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public WaveformComparison? RepeatWaveform { get; init; }
}
