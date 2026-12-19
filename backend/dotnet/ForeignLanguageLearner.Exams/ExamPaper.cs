using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Exams;

/// <summary>
/// A student answer or an accepted key: a string for text and single-choice items, a list of option IDs for multi-choice items and
/// <c>set</c> keys. Anything else read from a request is kept as <see cref="IsInvalid"/> so validation rejects it at the point the
/// contract defines.
/// </summary>
[JsonConverter(typeof(ExamAnswerConverter))]
public sealed record ExamAnswer
{
    private ExamAnswer(string? text, IReadOnlyList<string>? choices)
    {
        Text = text;
        Choices = choices;
    }

    public string? Text { get; }
    public IReadOnlyList<string>? Choices { get; }
    public bool IsInvalid => Text is null && Choices is null;

    public static ExamAnswer FromText(string text) => new(text, null);
    public static ExamAnswer FromChoices(IReadOnlyList<string> choices) => new(null, choices);
    internal static readonly ExamAnswer Invalid = new(null, null);

    /// <summary>The text of a string answer; any other shape fails as reading a non-string value did before.</summary>
    public string RequireText() => Text ?? throw new InvalidOperationException("The answer is not a string");

    /// <summary>The option IDs of a list answer; a string answer fails as casting it to an array did before.</summary>
    public IReadOnlyList<string> RequireChoices() => Choices ?? throw new InvalidCastException("The answer is not an array");

    public bool Equals(ExamAnswer? other) => other is not null && Text == other.Text &&
        (Choices is null ? other.Choices is null : other.Choices is not null && Choices.SequenceEqual(other.Choices));

    public override int GetHashCode() => Text?.GetHashCode(StringComparison.Ordinal) ?? Choices?.Count ?? 0;
}

internal sealed class ExamAnswerConverter : JsonConverter<ExamAnswer>
{
    public override bool HandleNull => true;

    public override ExamAnswer Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        using var document = JsonDocument.ParseValue(ref reader);
        var value = document.RootElement;
        try
        {
            if (value.ValueKind == JsonValueKind.String) return ExamAnswer.FromText(value.GetString()!);
            if (value.ValueKind == JsonValueKind.Array && value.EnumerateArray().All(choice => choice.ValueKind == JsonValueKind.String))
                return ExamAnswer.FromChoices(value.EnumerateArray().Select(choice => choice.GetString()!).ToArray());
        }
        catch (InvalidOperationException) { }
        return ExamAnswer.Invalid;
    }

    public override void Write(Utf8JsonWriter writer, ExamAnswer value, JsonSerializerOptions options)
    {
        if (value.Text is not null) writer.WriteStringValue(value.Text);
        else if (value.Choices is not null) JsonSerializer.Serialize(writer, value.Choices, options);
        else throw new InvalidOperationException("Invalid answers are never stored");
    }
}

/// <summary>
/// Typed read model of the private exam package (<c>exam.json</c>) used by attempts and grading. The package itself stays the
/// content-addressed <see cref="JsonObject"/> in <see cref="ExamRevision.Exam"/>: its revision is the hash of its exact canonical
/// JSON and the student projection copies its open presentation fields verbatim. Fields not needed here are ignored.
/// </summary>
public sealed record ExamPaper
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("interactive_section_ids")] public IReadOnlyList<string> InteractiveSectionIds { get; init; } = [];
    [JsonPropertyName("sources")] public IReadOnlyList<ExamSource> Sources { get; init; } = [];
    [JsonPropertyName("sections")] public required IReadOnlyList<ExamSection> Sections { get; init; }

    public static ExamPaper Read(JsonObject exam) => ExamJson.Read<ExamPaper>(exam);

    public ExamSection Section(string id) => Sections.First(section => section.Id == id);
}

/// <summary>An original source (<c>paper</c>, <c>keys</c>, <c>audio</c>) listed by the package.</summary>
public sealed record ExamSource
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("path")] public required string Path { get; init; }
    [JsonPropertyName("sha256")] public required string Sha256 { get; init; }
    [JsonPropertyName("bytes")] public required long Bytes { get; init; }
    [JsonPropertyName("media_type")] public required string MediaType { get; init; }

    /// <summary>The sources a student may download; <c>keys</c> stays private.</summary>
    public bool IsPublic => Id is "paper" or "audio";
}

public sealed record ExamSection
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("max_score_units")] public int MaxScoreUnits { get; init; }
    [JsonPropertyName("time_limit_seconds")] public int? TimeLimitSeconds { get; init; }
    [JsonPropertyName("tasks")] public IReadOnlyList<ExamTask> Tasks { get; init; } = [];
}

public sealed record ExamTask
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("items")] public IReadOnlyList<ExamItem> Items { get; init; } = [];
}

public sealed record ExamItem
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("response_type")] public required string ResponseType { get; init; }
    [JsonPropertyName("option_ids")] public IReadOnlyList<string>? OptionIds { get; init; }
    [JsonPropertyName("max_score_units")] public int? MaxScoreUnits { get; init; }
    [JsonPropertyName("selection")] public ItemSelection? Selection { get; init; }
    [JsonPropertyName("grading")] public required ItemGrading Grading { get; init; }

    public bool IsMultiChoice => ResponseType == "multi_choice";
}

public sealed record ItemSelection
{
    [JsonPropertyName("max")] public int? Max { get; init; }
}

public sealed record ItemGrading
{
    [JsonPropertyName("mode")] public required string Mode { get; init; }
    [JsonPropertyName("accepted_answers")] public required IReadOnlyList<ExamAnswer> AcceptedAnswers { get; init; }
    [JsonPropertyName("ignore_case")] public bool? IgnoreCase { get; init; }
    [JsonPropertyName("token_pattern")] public string? TokenPattern { get; init; }
    [JsonPropertyName("max_tokens")] public int? MaxTokens { get; init; }
}

/// <summary>Timing facts the attempt needs from the package's <c>audio.json</c>.</summary>
public sealed record ExamAudioTiming
{
    [JsonPropertyName("source")] public required AudioSourceTiming Source { get; init; }

    public static int DurationMs(JsonObject? audio) => audio is null ? 0 : ExamJson.Read<ExamAudioTiming>(audio).Source.DurationMs ?? 0;
}

public sealed record AudioSourceTiming
{
    [JsonPropertyName("duration_ms")] public int? DurationMs { get; init; }
}

/// <summary>
/// One immutable package revision. <see cref="Exam"/> and <see cref="Audio"/> are the content-addressed package documents (open
/// shape, hashed and projected verbatim); <see cref="Paper"/> is their typed read model.
/// </summary>
public sealed record ExamRevision(JsonObject Exam, JsonObject? Audio)
{
    public ExamPaper Paper { get; } = ExamPaper.Read(Exam);
    public int AudioDurationMs { get; } = ExamAudioTiming.DurationMs(Audio);

    /// <summary>The revision of a package: the fingerprint of its exam (without <c>revision</c>) and audio documents.</summary>
    public static string ContentFingerprint(JsonObject exam, JsonObject? audio)
    {
        var material = exam.DeepClone().AsObject();
        material.Remove("revision");
        return ExamApplicationService.Fingerprint(new JsonObject { ["exam"] = material, ["audio"] = audio?.DeepClone() });
    }
}
