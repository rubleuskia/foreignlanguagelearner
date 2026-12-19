using ForeignLanguageLearner.Alignment;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.AlignmentTools;

/// <summary>A book <c>manifest.json</c> as authored, with a typed view of the fields this tool reads. The format is shared with the
/// app (<c>App/Services/BookManifest.swift</c>, <c>docs/book.schema.json</c>) and may carry fields this tool does not know. Output
/// manifests are this same document with only the tool's fields replaced, so every other field keeps its value and position;
/// that is why the document itself stays an open <see cref="JsonObject"/>.</summary>
internal sealed record BookDocument(JsonObject Document, BookManifest View);

/// <summary>Typed view of a book manifest. Text fields that are missing or not strings read as null, so validation can report
/// them by name.</summary>
internal sealed record BookManifest
{
    [JsonPropertyName("format"), JsonConverter(typeof(StringOnlyConverter))] public string? Format { get; init; }
    [JsonPropertyName("schemaVersion")] public JsonElement? SchemaVersion { get; init; }
    [JsonPropertyName("title"), JsonConverter(typeof(StringOnlyConverter))] public string? Title { get; init; }
    [JsonPropertyName("sourceLanguage"), JsonConverter(typeof(StringOnlyConverter))] public string? SourceLanguage { get; init; }
    [JsonPropertyName("transcript"), JsonConverter(typeof(StringOnlyConverter))] public string? Transcript { get; init; }
    [JsonPropertyName("tracks")] public JsonElement? Tracks { get; init; }
    [JsonPropertyName("textMapping")] public BookTextMapping? TextMapping { get; init; }

    /// <summary>Fields this tool does not know; batch alignment rejects them.</summary>
    [JsonExtensionData] public Dictionary<string, JsonElement>? Unknown { get; init; }

    /// <summary>The schema version when it is an integer (any other value fails the schema-v1 check).</summary>
    public int? Version => SchemaVersion is { ValueKind: JsonValueKind.Number } value && value.TryGetInt32(out var number) ? number : null;
}

internal sealed record BookTrack
{
    [JsonPropertyName("id"), JsonConverter(typeof(StringOnlyConverter))] public string? Id { get; init; }
    [JsonPropertyName("title"), JsonConverter(typeof(StringOnlyConverter))] public string? Title { get; init; }
    [JsonPropertyName("audio"), JsonConverter(typeof(StringOnlyConverter))] public string? Audio { get; init; }
    [JsonPropertyName("alignmentStatus"), JsonConverter(typeof(StringOnlyConverter))] public string? AlignmentStatus { get; init; }
    [JsonPropertyName("subtitle"), JsonConverter(typeof(StringOnlyConverter))] public string? Subtitle { get; init; }
    [JsonPropertyName("textRange")] public BookTextRange? TextRange { get; init; }
    [JsonPropertyName("wordTimings"), JsonConverter(typeof(StringOnlyConverter))] public string? WordTimings { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Unknown { get; init; }
}

[JsonConverter(typeof(BookTextRangeConverter))]
internal sealed record BookTextRange
{
    [JsonPropertyName("startWord")] public int StartWord { get; init; }
    [JsonPropertyName("endWord")] public int EndWord { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Unknown { get; init; }

    /// <summary>The range exactly as authored, copied unchanged into a published manifest.</summary>
    [JsonIgnore] public JsonElement Raw { get; init; }
}

internal sealed record BookTextMapping
{
    [JsonPropertyName("normalization"), JsonConverter(typeof(StringOnlyConverter))] public string? Normalization { get; init; }
    [JsonPropertyName("normalizedSHA256"), JsonConverter(typeof(StringOnlyConverter))] public string? NormalizedSha256 { get; init; }
    [JsonPropertyName("wordCount")] public JsonElement? WordCount { get; init; }
    [JsonExtensionData] public Dictionary<string, JsonElement>? Unknown { get; init; }

    public bool Counts(int words) => WordCount is { ValueKind: JsonValueKind.Number } value && value.TryGetInt32(out var number) && number == words;
}

/// <summary>A track row of a manifest published by batch alignment.</summary>
internal sealed record PublishedTrack(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("title")] string Title,
    [property: JsonPropertyName("audio")] string Audio,
    [property: JsonPropertyName("alignmentStatus")] string? AlignmentStatus,
    [property: JsonPropertyName("subtitle")] string Subtitle,
    [property: JsonPropertyName("textRange")] BookTextRange TextRange,
    [property: JsonPropertyName("wordTimings")] string WordTimings);

/// <summary>Reads a text range keeping its authored form in <see cref="BookTextRange.Raw"/>.</summary>
internal sealed class BookTextRangeConverter : JsonConverter<BookTextRange>
{
    public override BookTextRange Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        var raw = JsonElement.ParseValue(ref reader);
        var fields = raw.Deserialize<Fields>(options)!;
        return new BookTextRange { StartWord = fields.StartWord, EndWord = fields.EndWord, Unknown = fields.Unknown, Raw = raw };
    }

    public override void Write(Utf8JsonWriter writer, BookTextRange value, JsonSerializerOptions options) => value.Raw.WriteTo(writer);

    private sealed record Fields
    {
        [JsonPropertyName("startWord")] public int StartWord { get; init; }
        [JsonPropertyName("endWord")] public int EndWord { get; init; }
        [JsonExtensionData] public Dictionary<string, JsonElement>? Unknown { get; init; }
    }
}

/// <summary>Reads a JSON string; any other value reads as null.</summary>
internal sealed class StringOnlyConverter : JsonConverter<string?>
{
    public override bool HandleNull => true;

    public override string? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.String) return reader.GetString();
        reader.Skip();
        return null;
    }

    public override void Write(Utf8JsonWriter writer, string? value, JsonSerializerOptions options)
    {
        if (value is null) writer.WriteNullValue(); else writer.WriteStringValue(value);
    }
}

/// <summary>Alignment parameters hashed into <see cref="TrackFingerprint.ParametersSha256"/>; the compact JSON is the hash input.</summary>
internal sealed record AlignmentParameters(
    [property: JsonPropertyName("language")] string Language,
    [property: JsonPropertyName("model")] string Model,
    [property: JsonPropertyName("token_step")] int TokenStep,
    [property: JsonPropertyName("guided")] bool Guided,
    [property: JsonPropertyName("allow_untimed_words")] bool AllowUntimedWords,
    [property: JsonPropertyName("format")] string Format,
    [property: JsonPropertyName("max_chars")] int MaxChars,
    [property: JsonPropertyName("max_duration")] double MaxDuration,
    [property: JsonPropertyName("max_gap")] double MaxGap);

/// <summary>The fields of a backend <c>alignment.json</c> report (<see cref="AlignmentReport"/> or <see cref="TrackAlignmentReport"/>)
/// that the book tools read. The engine document is read leniently, as the backend pipeline reads it.</summary>
internal sealed record TrackReportView
{
    [JsonPropertyName("status")] public string? Status { get; init; }
    [JsonPropertyName("track_id")] public string? TrackId { get; init; }
    [JsonPropertyName("fingerprint")] public AudioIdentity? Fingerprint { get; init; }
    [JsonPropertyName("offset_seconds")] public double? OffsetSeconds { get; init; }
    [JsonPropertyName("alignment"), JsonConverter(typeof(LenientObject<EngineAlignment>))] public EngineAlignment? Alignment { get; init; }

    public static TrackReportView Of(TrackAlignmentReport report) => new()
    {
        Status = report.Status, TrackId = report.TrackId, Fingerprint = report.Fingerprint is { } value ? new AudioIdentity(value.AudioSha256) : null,
        OffsetSeconds = report.OffsetSeconds, Alignment = report.Engine,
    };
}

internal sealed record AudioIdentity([property: JsonPropertyName("audio_sha256")] string? AudioSha256);

/// <summary><c>alignment-failed.json</c> written for a track whose alignment failed.</summary>
internal sealed record TrackFailure
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("track_id")] public required string TrackId { get; init; }
    [JsonPropertyName("status")] public string Status { get; init; } = "failed";
    [JsonPropertyName("error")] public required string Error { get; init; }
    [JsonPropertyName("fingerprint")] public required TrackFingerprint Fingerprint { get; init; }
}

/// <summary><c>batch-report.json</c>.</summary>
internal sealed record BatchReport
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("manifest_sha256")] public required string ManifestSha256 { get; init; }

    /// <summary>One entry per track: its <see cref="TrackAlignmentReport"/>, or its <see cref="TrackFailure"/>. Declared as
    /// <see cref="object"/> so that each entry is written with all fields of its own type.</summary>
    [JsonPropertyName("tracks")] public required IReadOnlyList<object> Tracks { get; init; }

    [JsonPropertyName("failed_track_ids")] public required IReadOnlyList<string> FailedTrackIds { get; init; }
}

/// <summary>Word-timing file produced by <c>BookTimings.EncodeWords</c>; only the timestamps are read back.</summary>
internal sealed record WordTimingFile([property: JsonPropertyName("words"), JsonRequired] IReadOnlyList<WordTimingEntry> Words);

internal sealed record WordTimingEntry(
    [property: JsonPropertyName("start"), JsonRequired] double Start, [property: JsonPropertyName("end"), JsonRequired] double End);

/// <summary>Summary printed by <c>word-timings</c>.</summary>
internal sealed record WordTimingSummary(
    [property: JsonPropertyName("tracks")] int Tracks,
    [property: JsonPropertyName("words")] int Words,
    [property: JsonPropertyName("zero_duration_words")] int ZeroDurationWords,
    [property: JsonPropertyName("timing_bytes")] int TimingBytes,
    [property: JsonPropertyName("output")] string Output)
{
    private static readonly JsonSerializerOptions Printed = new() { WriteIndented = true };
    public override string ToString() => JsonSerializer.Serialize(this, Printed);
}

/// <summary><c>epub-index.json</c> written by <c>epub-text</c>.</summary>
internal sealed record EpubIndex(
    [property: JsonPropertyName("title")] string Title,
    [property: JsonPropertyName("language")] string Language,
    [property: JsonPropertyName("creators")] IReadOnlyList<string> Creators,
    [property: JsonPropertyName("profile")] string Profile,
    [property: JsonPropertyName("epub_sha256")] string EpubSha256,
    [property: JsonPropertyName("sections")] IReadOnlyList<EpubIndexSection> Sections,
    [property: JsonPropertyName("skipped")] IReadOnlyList<EpubIndexSkipped> Skipped);

internal sealed record EpubIndexSection(
    [property: JsonPropertyName("href")] string Href,
    [property: JsonPropertyName("headings")] IReadOnlyList<string> Headings,
    [property: JsonPropertyName("word_count")] int WordCount,
    [property: JsonPropertyName("file")] string File);

internal sealed record EpubIndexSkipped([property: JsonPropertyName("href")] string Href, [property: JsonPropertyName("reason")] string Reason);
