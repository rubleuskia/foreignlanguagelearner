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
public abstract record ExamErrorDetails;

/// <summary>A package artifact that is missing or differs from its manifest entry.</summary>
public sealed record ArtifactErrorDetails([property: JsonPropertyName("path")] string Path) : ExamErrorDetails;

/// <summary>Why a package could not be read (at most 500 characters).</summary>
public sealed record PackageErrorDetails([property: JsonPropertyName("issue")] string Issue) : ExamErrorDetails;

/// <summary>The contract's error body, <c>{"error":{"code":...,"details":...}}</c>; <c>details</c> is omitted when there are none.</summary>
public sealed record ExamErrorBody([property: JsonPropertyName("error")] ExamError Error)
{
    public static ExamErrorBody From(string code, ExamErrorDetails? details = null) => new(new ExamError(code, details));
}

public sealed record ExamError(
    [property: JsonPropertyName("code")] string Code,
    [property: JsonPropertyName("details"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] ExamErrorDetails? Details);
