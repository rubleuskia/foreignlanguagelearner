using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Packages;

namespace ForeignLanguageLearner.ExamDigitizer;

/// <summary>An original source file listed in a package's <c>exam.json</c> <c>sources</c>.</summary>
internal sealed record ExamSourceFile
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("url")] public required string Url { get; init; }
    [JsonPropertyName("path")] public required string Path { get; init; }
    [JsonPropertyName("sha256")] public required string Sha256 { get; init; }
    [JsonPropertyName("bytes")] public required long Bytes { get; init; }
    [JsonPropertyName("media_type")] public required string MediaType { get; init; }
    [JsonPropertyName("page_count"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? PageCount { get; init; }

    public SourceRef Reference() => SourceRef.Binding(Id, Url, Sha256);
}

/// <summary>The <c>provenance</c> of a built package's <c>exam.json</c>.</summary>
internal sealed record PackageProvenance(
    [property: JsonPropertyName("profile_sha256")] string ProfileSha256,
    [property: JsonPropertyName("archive_url")] string ArchiveUrl,
    [property: JsonPropertyName("generator")] string Generator);

/// <summary>A package's <c>ai-assessment.json</c>. Contracts and request templates are produced by
/// <c>ForeignLanguageLearner.Exams.AssessmentContract</c> as untyped objects and are written unchanged.</summary>
internal sealed record AiAssessmentFile
{
    [JsonPropertyName("schema_version")] public string SchemaVersion => "1.0";
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("source_refs")] public required IReadOnlyList<SourceRef> SourceRefs { get; init; }
    [JsonPropertyName("contracts")] public required IReadOnlyList<AssessmentContractDocument> Contracts { get; init; }
    [JsonPropertyName("empty_answer_request_templates")] public required IReadOnlyList<AssessmentRequestDocument> EmptyAnswerRequestTemplates { get; init; }
    [JsonPropertyName("network_requests_performed")] public bool NetworkRequestsPerformed => false;
}

/// <summary>A package's <c>quality-report.json</c>, also printed by <c>build</c>; the structure and audio summaries are the reports
/// of <c>ExamPackageValidation</c>.</summary>
internal sealed record PackageQualityReport
{
    private static readonly string[] KnownLimits =
    [
        "AI grading is a stub; pending answers receive no invented score.",
        "Audio acoustic/repetition quality is described in audio.json, not certified by positive timestamps.",
        "Source-missing modules remain explicitly unavailable.",
        "New exams require reviewed structure/key profiles after evidence extraction.",
    ];

    [JsonPropertyName("generator")] public required string Generator { get; init; }
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("status")] public required string Status { get; init; }
    [JsonPropertyName("source_archive")] public required string SourceArchive { get; init; }
    [JsonPropertyName("source_refs")] public required IReadOnlyList<SourceRef> SourceRefs { get; init; }
    [JsonPropertyName("structure")] public required ExamValidationReport Structure { get; init; }
    [JsonPropertyName("audio")] public AudioValidationReport? Audio { get; init; }
    [JsonPropertyName("presentation")] public required PresentationReport Presentation { get; init; }
    [JsonPropertyName("ai_contracts")] public required AiContractsSummary AiContracts { get; init; }
    [JsonPropertyName("content_review")] public ContentReviewSummary? ContentReview { get; init; }
    [JsonPropertyName("pdf_pages")] public required int PdfPages { get; init; }
    [JsonPropertyName("limits")] public IReadOnlyList<string> Limits => KnownLimits;
}

internal sealed record AiContractsSummary([property: JsonPropertyName("task_ids")] IReadOnlyList<string> TaskIds)
{
    [JsonPropertyName("network_requests_performed")] public bool NetworkRequestsPerformed => false;
}

/// <summary>Where the copied content review lives and its curator-written visual checks (an open, reviewer-owned list).</summary>
internal sealed record ContentReviewSummary(
    [property: JsonPropertyName("path")] string Path,
    [property: JsonPropertyName("checks")] JsonNode Checks);

/// <summary>A built package's <c>artifact-manifest.json</c>.</summary>
internal sealed record PackageManifest(
    [property: JsonPropertyName("exam_id")] string ExamId,
    [property: JsonPropertyName("revision")] string Revision,
    [property: JsonPropertyName("source_refs")] IReadOnlyList<SourceRef> SourceRefs,
    [property: JsonPropertyName("artifacts")] IReadOnlyList<ArtifactRecord> Artifacts);

/// <summary>Output of <c>validate</c>: the structure report with the presentation audit and, when the package has audio, the audio
/// report.</summary>
internal sealed record PackageValidationReport
{
    [JsonPropertyName("section_count")] public required int SectionCount { get; init; }
    [JsonPropertyName("task_count")] public required int TaskCount { get; init; }
    [JsonPropertyName("item_count")] public required int ItemCount { get; init; }
    [JsonPropertyName("grading_modes")] public required Dictionary<string, int> GradingModes { get; init; }
    [JsonPropertyName("source_missing_sections")] public required string[] SourceMissingSections { get; init; }
    [JsonPropertyName("presentation")] public required PresentationReport Presentation { get; init; }
    [JsonPropertyName("audio"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public AudioValidationReport? Audio { get; init; }

    public static PackageValidationReport Of(ExamValidationReport structure, PresentationReport presentation, AudioValidationReport? audio) => new()
    {
        SectionCount = structure.SectionCount, TaskCount = structure.TaskCount, ItemCount = structure.ItemCount,
        GradingModes = structure.GradingModes, SourceMissingSections = structure.SourceMissingSections, Presentation = presentation, Audio = audio,
    };
}
