using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Exams.Packages;

// ---- Read models of package documents (exam.json, audio.json, artifact-manifest.json) for validation and tooling. The documents
// ---- themselves stay as they are stored (their canonical JSON is the revision and manifest digest); these models are read from
// ---- them. Every field is a JsonField<T> because validation reports its own diagnostics for missing and mistyped values, also for
// ---- fields the JSON schema does not constrain (PackageField keeps those diagnostics).

/// <summary><c>exam.json</c>.</summary>
public sealed record PackageExam
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("revision")] public JsonField<string> Revision { get; init; }
    [JsonPropertyName("title")] public JsonField<string> Title { get; init; }
    [JsonPropertyName("interactive_section_ids")] public JsonField<List<JsonField<string>>> InteractiveSectionIds { get; init; }
    [JsonPropertyName("sources")] public JsonField<List<JsonField<PackageSource>>> Sources { get; init; }
    [JsonPropertyName("sections")] public JsonField<List<JsonField<PackageSection>>> Sections { get; init; }

    public static PackageExam Read(JsonObject exam) => ExamJson.Read<PackageExam>(exam);
}

/// <summary>An original source (<c>sources[]</c>).</summary>
public sealed record PackageSource
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("url")] public JsonField<string> Url { get; init; }
    [JsonPropertyName("path")] public JsonField<string> Path { get; init; }
    [JsonPropertyName("sha256")] public JsonField<string> Sha256 { get; init; }
    [JsonPropertyName("bytes")] public JsonField<long> Bytes { get; init; }
    [JsonPropertyName("media_type")] public JsonField<string> MediaType { get; init; }
    [JsonPropertyName("page_count")] public JsonField<int> PageCount { get; init; }
}

public sealed record PackageSection
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("status")] public JsonField<string> Status { get; init; }
    [JsonPropertyName("position")] public JsonField<int> Position { get; init; }
    [JsonPropertyName("max_score_units")] public JsonField<int> MaxScoreUnits { get; init; }
    [JsonPropertyName("selection")] public JsonField<PackageSelection> Selection { get; init; }
    [JsonPropertyName("tasks")] public JsonField<List<JsonField<PackageTask>>> Tasks { get; init; }
}

/// <summary>Alternative task sets of a section: the student answers one of <see cref="TaskIds"/>.</summary>
public sealed record PackageSelection
{
    [JsonPropertyName("mode")] public JsonField<string> Mode { get; init; }
    [JsonPropertyName("task_ids")] public JsonField<List<JsonField<string>>> TaskIds { get; init; }
}

public sealed record PackageTask
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("label")] public JsonField<string> Label { get; init; }
    [JsonPropertyName("position")] public JsonField<int> Position { get; init; }
    [JsonPropertyName("instruction")] public JsonField<string> Instruction { get; init; }
    [JsonPropertyName("interaction_type")] public JsonField<string> InteractionType { get; init; }
    [JsonPropertyName("max_score_units")] public JsonField<int> MaxScoreUnits { get; init; }
    [JsonPropertyName("source_text_raw")] public JsonField<string> SourceTextRaw { get; init; }
    [JsonPropertyName("presentation")] public JsonField<PackagePresentation> Presentation { get; init; }
    [JsonPropertyName("options")] public JsonField<List<JsonField<PackageOption>>> Options { get; init; }
    [JsonPropertyName("blocks")] public JsonField<List<JsonField<PackageBlock>>> Blocks { get; init; }
    [JsonPropertyName("items")] public JsonField<List<JsonField<PackageItem>>> Items { get; init; }
    /// <summary>The compiled assessment contract embedded in the package; compared with the recompiled one as JSON.</summary>
    [JsonPropertyName("ai_assessment")] public JsonField<JsonElement> AiAssessment { get; init; }
}

/// <summary>How a task is shown: layout and the original-to-display option codes.</summary>
public sealed record PackagePresentation
{
    [JsonPropertyName("layout")] public JsonField<string> Layout { get; init; }
    /// <summary>The task is answered on the original page (a JSON <c>true</c>).</summary>
    [JsonPropertyName("source_page_backed")] public JsonField<bool> SourcePageBacked { get; init; }
    /// <summary>Original option ID to the code shown; values are read as text, whatever their JSON type.</summary>
    [JsonPropertyName("display_codes")] public JsonField<Dictionary<string, JsonElement>> DisplayCodes { get; init; }
}

public sealed record PackageOption
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
}

public sealed record PackageBlock
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("type")] public JsonField<string> Type { get; init; }
    [JsonPropertyName("text")] public JsonField<string> Text { get; init; }
    [JsonPropertyName("item_id")] public JsonField<string> ItemId { get; init; }
    [JsonPropertyName("is_scored")] public JsonField<bool> IsScored { get; init; }
    [JsonPropertyName("image_region")] public JsonField<List<JsonElement>> ImageRegion { get; init; }
    /// <summary>Fragments of <see cref="Text"/> underlined in the original (each must be a nonempty string found once).</summary>
    [JsonPropertyName("underlined_texts")] public JsonField<List<JsonElement>> UnderlinedTexts { get; init; }
}

public sealed record PackageItem
{
    [JsonPropertyName("id")] public JsonField<string> Id { get; init; }
    [JsonPropertyName("label")] public JsonField<string> Label { get; init; }
    [JsonPropertyName("position")] public JsonField<int> Position { get; init; }
    [JsonPropertyName("prompt")] public JsonField<string> Prompt { get; init; }
    [JsonPropertyName("prompt_origin")] public JsonField<string> PromptOrigin { get; init; }
    [JsonPropertyName("response_type")] public JsonField<string> ResponseType { get; init; }
    [JsonPropertyName("option_ids")] public JsonField<List<JsonField<string>>> OptionIds { get; init; }
    [JsonPropertyName("max_score_units")] public JsonField<int> MaxScoreUnits { get; init; }
    [JsonPropertyName("grading")] public JsonField<PackageGrading> Grading { get; init; }
}

public sealed record PackageGrading
{
    [JsonPropertyName("mode")] public JsonField<string> Mode { get; init; }
    /// <summary>Accepted answers: strings, or option sets (arrays) for <c>set</c> grading.</summary>
    [JsonPropertyName("accepted_answers")] public JsonField<List<JsonElement>> AcceptedAnswers { get; init; }
    [JsonPropertyName("source_accepted_option_ids")] public JsonField<List<JsonField<string>>> SourceAcceptedOptionIds { get; init; }
}

/// <summary><c>audio.json</c>: the alignment of the original recording to the listening tasks.</summary>
public sealed record PackageAudio
{
    [JsonPropertyName("source")] public JsonField<PackageAudioSource> Source { get; init; }
    [JsonPropertyName("tasks")] public JsonField<List<JsonField<PackageAudioTask>>> Tasks { get; init; }
    [JsonPropertyName("review_status")] public JsonField<string> ReviewStatus { get; init; }
    [JsonPropertyName("report")] public JsonField<PackageAudioReport> Report { get; init; }

    public static PackageAudio Read(JsonObject audio) => ExamJson.Read<PackageAudio>(audio);
}

public sealed record PackageAudioSource
{
    [JsonPropertyName("sha256")] public JsonField<string> Sha256 { get; init; }
    [JsonPropertyName("duration_ms")] public JsonField<int> DurationMs { get; init; }
}

public sealed record PackageAudioTask
{
    [JsonPropertyName("task_label")] public JsonField<string> TaskLabel { get; init; }
    [JsonPropertyName("occurrences")] public JsonField<List<JsonField<PackageAudioOccurrence>>> Occurrences { get; init; }
}

public sealed record PackageAudioOccurrence
{
    [JsonPropertyName("start_ms")] public JsonField<int> StartMs { get; init; }
    [JsonPropertyName("end_ms")] public JsonField<int> EndMs { get; init; }
}

public sealed record PackageAudioReport
{
    /// <summary>The audio tooling's own quality summary (its shape belongs to that tooling).</summary>
    [JsonPropertyName("quality_summary")] public JsonField<JsonElement> QualitySummary { get; init; }
}

/// <summary><c>artifact-manifest.json</c>.</summary>
public sealed record PackageManifestDocument
{
    [JsonPropertyName("exam_id")] public JsonField<string> ExamId { get; init; }
    [JsonPropertyName("revision")] public JsonField<string> Revision { get; init; }
    [JsonPropertyName("artifacts")] public JsonField<List<JsonField<ManifestArtifact>>> Artifacts { get; init; }

    public static PackageManifestDocument Read(JsonObject manifest) => ExamJson.Read<PackageManifestDocument>(manifest);
}

public sealed record ManifestArtifact
{
    [JsonPropertyName("path")] public JsonField<string> Path { get; init; }
    [JsonPropertyName("sha256")] public JsonField<string> Sha256 { get; init; }
    [JsonPropertyName("bytes")] public JsonField<long> Bytes { get; init; }
    [JsonPropertyName("source_refs")] public JsonField<List<JsonField<ManifestSourceRef>>> SourceRefs { get; init; }
}

/// <summary>The original an artifact derives from; <c>sha256</c> and <c>url</c>, when present, must match the original's.</summary>
public sealed record ManifestSourceRef
{
    [JsonPropertyName("source_id")] public JsonField<string> SourceId { get; init; }
    [JsonPropertyName("sha256")] public JsonField<string> Sha256 { get; init; }
    [JsonPropertyName("url")] public JsonField<string> Url { get; init; }
}

/// <summary>
/// Reads package fields with the diagnostics package validation has always reported: a missing text field is
/// <c>Missing exam field X</c>, a missing or non-integer count <c>Missing or invalid integer exam field X</c>, and a value of an
/// unexpected JSON type fails as JSON conversion fails (<see cref="InvalidOperationException"/>, which the importer reports as an
/// invalid package).
/// </summary>
public static class PackageField
{
    /// <summary>The members of a list; anything but an array is empty. Each member must be an object.</summary>
    public static IEnumerable<T> Objects<T>(JsonField<List<JsonField<T>>> field) => Members(field).Select(member => Object(member).Value);

    /// <summary>The members of a list as read, with their JSON (<see cref="JsonField{T}.Raw"/>); each member must be an object.</summary>
    public static IEnumerable<JsonField<T>> Members<T>(JsonField<List<JsonField<T>>> field) =>
        (field.IsValid ? field.Value : []).Select(Object);

    /// <summary>The strings of a list; anything but an array is empty, and every member must be a string.</summary>
    public static IEnumerable<string> Strings(JsonField<List<JsonField<string>>> field) =>
        (field.IsValid ? field.Value : []).Select(member => Value<string>(member.Raw));

    /// <summary>The field's text: a string itself, any other value as its JSON; absent and <c>null</c> give <c>null</c>.</summary>
    public static string? Optional<T>(JsonField<T> field) => field.IsPresent ? Optional(field.Raw) : null;

    public static string? Optional(JsonElement value) => value.ValueKind == JsonValueKind.Null ? null : ExamJson.Display(value);

    public static string Text<T>(JsonField<T> field, string name) => Optional(field) ?? throw new InvalidDataException($"Missing exam field {name}");

    public static int Number(JsonField<int> field, string name) => field.TryGet(out var number)
        ? number : throw new InvalidDataException($"Missing or invalid integer exam field {name}");

    /// <summary>The value, if one is given: absent and <c>null</c> give <c>null</c>; a value of another type fails.</summary>
    public static T? Value<T>(JsonField<T> field) where T : struct =>
        !field.IsPresent || field.IsNull ? null : field.TryGet(out var value) ? value : Value<T>(field.Raw);

    /// <summary>The value of a JSON value; <c>null</c> and values of another JSON type fail as JSON conversion does.</summary>
    public static T Value<T>(JsonElement value)
    {
        object? result = value.ValueKind switch
        {
            JsonValueKind.Null => throw new NullReferenceException(),
            JsonValueKind.Object or JsonValueKind.Array => throw new InvalidOperationException("The node must be of type 'JsonValue'."),
            JsonValueKind.String when typeof(T) == typeof(string) => value.GetString(),
            JsonValueKind.True or JsonValueKind.False when typeof(T) == typeof(bool) => value.GetBoolean(),
            JsonValueKind.Number when typeof(T) == typeof(int) && value.TryGetInt32(out var number) => number,
            JsonValueKind.Number when typeof(T) == typeof(long) && value.TryGetInt64(out var number) => number,
            JsonValueKind.Number when typeof(T) == typeof(double) && value.TryGetDouble(out var number) => number,
            _ => null,
        };
        return result is T typed ? typed
            : throw new InvalidOperationException($"An element of type '{value.ValueKind}' cannot be converted to a '{typeof(T)}'.");
    }

    /// <summary>An object field: absent and <c>null</c> fail as a missing value, any other non-object as a JSON type mismatch.</summary>
    public static JsonField<T> Object<T>(JsonField<T> field) => field.IsValid ? field
        : !field.IsPresent || field.IsNull ? throw new NullReferenceException()
        : throw new InvalidOperationException("The node must be of type 'JsonObject'.");

    /// <summary>An optional object field: absent and <c>null</c> give <c>null</c>; any other non-object fails.</summary>
    public static T? OptionalObject<T>(JsonField<T> field) where T : class => !field.IsPresent || field.IsNull ? null : Object(field).Value;
}
