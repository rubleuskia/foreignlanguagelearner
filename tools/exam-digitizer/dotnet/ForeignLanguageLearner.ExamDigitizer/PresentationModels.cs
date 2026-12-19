using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.ExamDigitizer;

/// <summary>Native-presentation audit of one exam package.</summary>
internal sealed record PresentationReport
{
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public string? Revision { get; init; }
    [JsonPropertyName("task_count")] public required int TaskCount { get; init; }
    [JsonPropertyName("item_count")] public required int ItemCount { get; init; }
    [JsonPropertyName("tasks_requiring_curation")] public required int TasksRequiringCuration { get; init; }
    [JsonPropertyName("tasks")] public required IReadOnlyList<TaskPresentation> Tasks { get; init; }

    /// <summary>Package directory; set by <c>presentation-audit</c> inventories only.</summary>
    [JsonPropertyName("package"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Package { get; init; }
}

internal sealed record TaskPresentation(
    [property: JsonPropertyName("task_id")] string TaskId,
    [property: JsonPropertyName("item_count")] int ItemCount,
    [property: JsonPropertyName("issues")] IReadOnlyList<string> Issues,
    [property: JsonPropertyName("requires_curation")] bool RequiresCuration);

/// <summary><c>presentation-audit</c> report across a packages directory.</summary>
internal sealed record PresentationInventory
{
    [JsonPropertyName("scope")] public string Scope => "local immutable packages; does not inspect the live catalog";
    [JsonPropertyName("semantic_review_performed")] public bool SemanticReviewPerformed => false;
    [JsonPropertyName("exam_count")] public required int ExamCount { get; init; }
    [JsonPropertyName("package_count")] public required int PackageCount { get; init; }
    [JsonPropertyName("exams")] public required IReadOnlyList<ExamPresentation> Exams { get; init; }
}

internal sealed record ExamPresentation(
    [property: JsonPropertyName("exam_id")] string ExamId,
    [property: JsonPropertyName("minimum_remaining_tasks")] int MinimumRemainingTasks,
    [property: JsonPropertyName("packages")] IReadOnlyList<PresentationReport> Packages);

/// <summary>stdout summary of <c>presentation-audit</c>.</summary>
internal sealed record PresentationAuditSummary(
    [property: JsonPropertyName("exams")] int Exams,
    [property: JsonPropertyName("packages")] int Packages,
    [property: JsonPropertyName("exams_requiring_curation")] int ExamsRequiringCuration,
    [property: JsonPropertyName("minimum_remaining_tasks")] int MinimumRemainingTasks,
    [property: JsonPropertyName("report")] string Report);

/// <summary><c>native-gaps</c> output.</summary>
internal sealed record NativeGapReport(
    [property: JsonPropertyName("exam_id")] string ExamId,
    [property: JsonPropertyName("converted")] IReadOnlyList<string> Converted,
    [property: JsonPropertyName("pending")] IReadOnlyList<PendingGapTask> Pending)
{
    [JsonPropertyName("semantic_review_performed")] public bool SemanticReviewPerformed => false;
    [JsonPropertyName("ready_for_publication")] public bool ReadyForPublication => false;
}

internal sealed record PendingGapTask([property: JsonPropertyName("task_id")] string TaskId, [property: JsonPropertyName("reason")] string Reason);
