using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.ExamDigitizer;

/// <summary>First line printed by <c>stable_ts_inference.py</c>.</summary>
internal sealed record EngineMetadata(
    [property: JsonPropertyName("producer")] string? Producer,
    [property: JsonPropertyName("torch_version")] string? TorchVersion);

/// <summary>A request line sent to <c>stable_ts_inference.py</c>.</summary>
internal sealed record TranscriptionRequest([property: JsonPropertyName("path")] string Path, [property: JsonPropertyName("language")] string Language);

/// <summary>A reply line of <c>stable_ts_inference.py</c>: a recognition result or an error.</summary>
internal sealed record TranscriptionReply
{
    /// <summary>The Stable-ts/Whisper result. It is an external open format that is saved unchanged as
    /// <c>rough-transcription.json</c>, so it stays untyped; <see cref="RecognitionView"/> reads the fields the digitizer uses.</summary>
    [JsonPropertyName("result")] public JsonObject? Result { get; init; }

    [JsonPropertyName("error"), JsonConverter(typeof(ScalarTextConverter))] public string? Error { get; init; }
}

/// <summary>The fields of a Stable-ts recognition result that the digitizer reads.</summary>
internal sealed record RecognitionView([property: JsonPropertyName("segments")] IReadOnlyList<RecognitionSegment?>? Segments)
{
    public static RecognitionView Of(JsonObject result) => result.Deserialize<RecognitionView>()!;
}

internal sealed record RecognitionSegment(
    [property: JsonPropertyName("start")] double? Start,
    [property: JsonPropertyName("end")] double? End,
    [property: JsonPropertyName("text")] string? Text,
    [property: JsonPropertyName("words")] IReadOnlyList<RecognitionWord?>? Words);

/// <summary>A word timestamp from Stable-ts or from the forced aligner; times are seconds, as numbers or numeric text.</summary>
internal sealed record RecognitionWord(
    [property: JsonPropertyName("word"), JsonConverter(typeof(ScalarTextConverter))] string? Word,
    [property: JsonPropertyName("start"), JsonConverter(typeof(SecondsConverter))] double? Start,
    [property: JsonPropertyName("end"), JsonConverter(typeof(SecondsConverter))] double? End)
{
    public string Text => Word ?? throw new InvalidDataException("Missing exam field word");

    public double Time(string name) => (name == "start" ? Start : End) is { } time && !double.IsNaN(time)
        ? time : throw new InvalidDataException($"Invalid timestamp {name}");
}

/// <summary><c>rough-transcription.provenance.json</c>. The batch fields after <see cref="ReviewStatus"/> are written by
/// <c>audio-batch</c> only.</summary>
internal sealed record RecognitionProvenance
{
    [JsonPropertyName("model")] public required string Model { get; init; }
    [JsonPropertyName("language")] public required string Language { get; init; }
    [JsonPropertyName("device")] public required string Device { get; init; }
    [JsonPropertyName("producer")] public string? Producer { get; init; }
    [JsonPropertyName("torch_version")] public string? TorchVersion { get; init; }
    [JsonPropertyName("audio_sha256")] public required string AudioSha256 { get; init; }
    [JsonPropertyName("audio_path")] public string? AudioPath { get; init; }
    [JsonPropertyName("audio_url")] public string? AudioUrl { get; init; }
    [JsonPropertyName("source_id")] public string? SourceId { get; init; }
    [JsonPropertyName("transcription_sha256")] public required string TranscriptionSha256 { get; init; }
    [JsonPropertyName("timestamp_unit")] public required string TimestampUnit { get; init; }
    [JsonPropertyName("elapsed_seconds")] public double ElapsedSeconds { get; init; }
    [JsonPropertyName("review_status")] public string? ReviewStatus { get; init; }

    [JsonPropertyName("schema_version"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? SchemaVersion { get; init; }
    [JsonPropertyName("generator"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Generator { get; init; }
    [JsonPropertyName("threads"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Threads { get; init; }
    [JsonPropertyName("source_refs"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<SourceRef>? SourceRefs { get; init; }
    [JsonPropertyName("forced_alignment_executed"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? ForcedAlignmentExecuted { get; init; }
    [JsonPropertyName("task_occurrences_verified"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? TaskOccurrencesVerified { get; init; }
    [JsonPropertyName("human_review_performed"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? HumanReviewPerformed { get; init; }
}

/// <summary>The fields of a provenance file that bind cached text to its recording.</summary>
internal sealed record ProvenanceBinding(
    [property: JsonPropertyName("audio_sha256"), JsonConverter(typeof(ScalarTextConverter))] string? AudioSha256,
    [property: JsonPropertyName("transcription_sha256"), JsonConverter(typeof(ScalarTextConverter))] string? TranscriptionSha256,
    [property: JsonPropertyName("timestamp_unit"), JsonConverter(typeof(ScalarTextConverter))] string? TimestampUnit);

/// <summary><c>quality-report.json</c> of a rough transcription.</summary>
internal sealed record RecognitionQuality
{
    [JsonPropertyName("segment_count")] public required int SegmentCount { get; init; }
    [JsonPropertyName("word_count")] public required int WordCount { get; init; }
    [JsonPropertyName("duration_seconds")] public required double DurationSeconds { get; init; }
    [JsonPropertyName("timestamp_review_issues")] public required IReadOnlyList<TimestampIssue> TimestampReviewIssues { get; init; }
    [JsonPropertyName("review_status")] public required string ReviewStatus { get; init; }
    [JsonPropertyName("human_review_performed")] public required bool HumanReviewPerformed { get; init; }
    [JsonPropertyName("forced_alignment_executed")] public required bool ForcedAlignmentExecuted { get; init; }
    [JsonPropertyName("task_occurrences_verified")] public required bool TaskOccurrencesVerified { get; init; }
}

internal sealed record TimestampIssue(
    [property: JsonPropertyName("segment_index")] int SegmentIndex,
    [property: JsonPropertyName("start")] double Start,
    [property: JsonPropertyName("end")] double End,
    [property: JsonPropertyName("reason")] string Reason);

/// <summary><c>artifact-manifest.json</c> of a rough transcription.</summary>
internal sealed record RecognitionManifest
{
    [JsonPropertyName("schema_version"), JsonConverter(typeof(ScalarTextConverter))] public string? SchemaVersion { get; init; }
    [JsonPropertyName("generator")] public string? Generator { get; init; }
    [JsonPropertyName("settings")] public Settings? Settings { get; init; }
    [JsonPropertyName("source_refs")] public IReadOnlyList<SourceRef>? SourceRefs { get; init; }
    [JsonPropertyName("artifacts")] public IReadOnlyList<RecognitionArtifact>? Artifacts { get; init; }
}

internal sealed record RecognitionArtifact
{
    [JsonPropertyName("path")] public string? Path { get; init; }
    [JsonPropertyName("bytes")] public long? Bytes { get; init; }
    [JsonPropertyName("sha256"), JsonConverter(typeof(ScalarTextConverter))] public string? Sha256 { get; init; }
    [JsonPropertyName("source_refs")] public IReadOnlyList<SourceRef>? SourceRefs { get; init; }
}

/// <summary><c>audio-run-status.json</c>, rewritten on every change and heartbeat.</summary>
internal sealed record AudioRunStatus
{
    [JsonPropertyName("schema_version")] public string SchemaVersion => "1.0";
    [JsonPropertyName("generator")] public required string Generator { get; init; }
    [JsonPropertyName("pid")] public required int Pid { get; init; }
    [JsonPropertyName("state")] public required string State { get; init; }
    [JsonPropertyName("started_at")] public required string StartedAt { get; init; }
    [JsonPropertyName("settings")] public required Settings Settings { get; init; }
    [JsonPropertyName("completed")] public int Completed { get; init; }
    [JsonPropertyName("cached")] public int Cached { get; init; }
    [JsonPropertyName("existing_reviewed")] public int ExistingReviewed { get; init; }
    [JsonPropertyName("failed")] public int Failed { get; init; }
    [JsonPropertyName("remaining")] public int Remaining { get; init; }
    [JsonPropertyName("current_job")] public string? CurrentJob { get; init; }
    [JsonPropertyName("total")] public int Total { get; init; }
    [JsonPropertyName("updated_at")] public string? UpdatedAt { get; init; }
    [JsonPropertyName("error"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Error { get; init; }
    [JsonPropertyName("ended_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? EndedAt { get; init; }

    /// <summary>Counts one finished job under its outcome (<c>completed</c>, <c>cached</c>, <c>existing_reviewed</c>, <c>failed</c>).</summary>
    public AudioRunStatus Count(string outcome) => outcome switch
    {
        "completed" => this with { Completed = Completed + 1 },
        "cached" => this with { Cached = Cached + 1 },
        "existing_reviewed" => this with { ExistingReviewed = ExistingReviewed + 1 },
        "failed" => this with { Failed = Failed + 1 },
        _ => throw new ArgumentOutOfRangeException(nameof(outcome)),
    };
}

/// <summary><c>audio/status.json</c> and <c>audio/attempts/*.json</c> of one job; fields appear as the job progresses.</summary>
internal sealed record AudioJobStatus
{
    [JsonPropertyName("schema_version")] public string SchemaVersion => "1.0";
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    [JsonPropertyName("state")] public required string State { get; init; }
    [JsonPropertyName("started_at")] public required string StartedAt { get; init; }
    [JsonPropertyName("source_refs")] public required IReadOnlyList<SourceRef> SourceRefs { get; init; }
    [JsonPropertyName("review_status")] public string ReviewStatus => Recognition.Review;
    [JsonPropertyName("forced_alignment_executed")] public bool ForcedAlignmentExecuted => false;
    [JsonPropertyName("task_occurrences_verified")] public bool TaskOccurrencesVerified => false;
    [JsonPropertyName("existing_package"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ExistingPackage { get; init; }
    /// <summary>Copied from an existing reviewed package (null when it lacks them); absent for other jobs.</summary>
    [JsonPropertyName("exam_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] public Field<string?> ExamId { get; init; }
    [JsonPropertyName("revision"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] public Field<string?> Revision { get; init; }
    [JsonPropertyName("quality"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public RecognitionQuality? Quality { get; init; }
    [JsonPropertyName("artifact_directory"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ArtifactDirectory { get; init; }
    [JsonPropertyName("elapsed_seconds"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public double? ElapsedSeconds { get; init; }
    [JsonPropertyName("error"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Error { get; init; }
    [JsonPropertyName("ended_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? EndedAt { get; init; }
    [JsonPropertyName("updated_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? UpdatedAt { get; init; }
    [JsonPropertyName("pid"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Pid { get; init; }
}

/// <summary>One stdout line per finished audio job.</summary>
internal sealed record AudioProgressLine(
    [property: JsonPropertyName("job_id")] string JobId, [property: JsonPropertyName("state")] string State,
    [property: JsonPropertyName("remaining")] int Remaining);
