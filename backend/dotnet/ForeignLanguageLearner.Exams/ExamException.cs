using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Exams;

/// <summary>A contract error: <c>{"error":{"code":...,"details":...}}</c>. <see cref="Details"/> depends on the code.</summary>
public sealed class ExamException : Exception
{
    public ExamException(string code, int status = 400) : base(code) => (Code, Status) = (code, status);

    public ExamException(string code, int status, ExamErrorDetails details) : this(code, status) => Details = details;

    public string Code { get; }
    public int Status { get; }
    public ExamErrorDetails? Details { get; }
}

/// <summary>
/// Details of an <see cref="ExamException"/>, serialized as the concrete details type (no type discriminator): an attempt conflict, a
/// mismatching package artifact or an invalid package.
/// </summary>
[JsonDerivedType(typeof(AttemptConflictDetails))]
[JsonDerivedType(typeof(ArtifactErrorDetails))]
[JsonDerivedType(typeof(PackageErrorDetails))]
[JsonDerivedType(typeof(FieldErrorDetails))]
[JsonDerivedType(typeof(FilterErrorDetails))]
[JsonDerivedType(typeof(DraftVersionErrorDetails))]
[JsonDerivedType(typeof(RetiredIdErrorDetails))]
[JsonDerivedType(typeof(PatchErrorDetails))]
[JsonDerivedType(typeof(DraftInvalidDetails))]
public abstract record ExamErrorDetails;

/// <summary>A package artifact that is missing or differs from its manifest entry.</summary>
public sealed record ArtifactErrorDetails([property: JsonPropertyName("path")] string Path) : ExamErrorDetails;

/// <summary>Why a package could not be read (at most 500 characters).</summary>
public sealed record PackageErrorDetails([property: JsonPropertyName("issue")] string Issue) : ExamErrorDetails;

/// <summary>An admin request field that is missing its required string value.</summary>
public sealed record FieldErrorDetails([property: JsonPropertyName("field")] string Field) : ExamErrorDetails;

/// <summary>An admin index filter with a value other than true/false/1/0.</summary>
public sealed record FilterErrorDetails([property: JsonPropertyName("filter")] string Filter) : ExamErrorDetails;

/// <summary>The current version of a draft that was edited from another version.</summary>
public sealed record DraftVersionErrorDetails([property: JsonPropertyName("version")] int Version) : ExamErrorDetails;

/// <summary>An element ID that was retired by an earlier publication and cannot be reused.</summary>
public sealed record RetiredIdErrorDetails([property: JsonPropertyName("id")] string Id) : ExamErrorDetails;

/// <summary>The failing JSON Patch operation (its index, -1 for the whole list) and, for malformed operations, why.</summary>
public sealed record PatchErrorDetails(
    [property: JsonPropertyName("operation")] int Operation,
    [property: JsonPropertyName("issue"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Issue = null) : ExamErrorDetails;

/// <summary>Why a draft cannot be published; <c>valid</c> is present when the whole validation report is returned.</summary>
public sealed record DraftInvalidDetails(
    [property: JsonPropertyName("valid"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] bool? Valid,
    [property: JsonPropertyName("errors")] IReadOnlyList<ValidationIssue>? Errors) : ExamErrorDetails;

/// <summary>A draft validation problem; <c>path</c> is the JSON Pointer of the element when it is known.</summary>
public sealed record ValidationIssue(
    [property: JsonPropertyName("path")] string? Path,
    [property: JsonPropertyName("message")] string Message);

/// <summary>The contract's error body, <c>{"error":{"code":...,"details":...}}</c>; <c>details</c> is omitted when there are none.</summary>
public sealed record ExamErrorBody([property: JsonPropertyName("error")] ExamError Error)
{
    public static ExamErrorBody From(string code, ExamErrorDetails? details = null) => new(new ExamError(code, details));
}

public sealed record ExamError(
    [property: JsonPropertyName("code")] string Code,
    [property: JsonPropertyName("details"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] ExamErrorDetails? Details);
