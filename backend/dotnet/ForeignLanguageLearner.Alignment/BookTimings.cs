using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Alignment;

public sealed record AlignedWord(string Word, double Start, double End);

/// <summary>One subtitle cue in milliseconds; also the <c>cues</c> entry of <c>alignment.json</c>.</summary>
public sealed record BookCue(
    [property: JsonPropertyName("start")] long Start,
    [property: JsonPropertyName("end")] long End,
    [property: JsonPropertyName("text")] string Text);

#region Engine and report read models

// Lenient converters reproduce the field rules of the former JsonElement helpers (Child/Text/Integer/Array) on typed models.
// The engine output and the alignment.json report are read leniently, field by field, with the rules the pipeline has always
// applied: a list that is not an array is absent, an element that is not an object is null, and a value of the wrong JSON type is
// null. Validation then turns nulls into INVALID_TIMINGS / TEXT_MISMATCH exactly where it did before.

/// <summary>Read view of the engine's <c>alignment</c> document. The document itself is opaque engine output that is copied
/// verbatim into <c>alignment.json</c>; this view only exposes the fields the pipeline reads.</summary>
public sealed record EngineAlignment
{
    [JsonPropertyName("language"), JsonConverter(typeof(LenientString))] public string? Language { get; init; }
    [JsonPropertyName("segments"), JsonConverter(typeof(LenientList<EngineSegment>))] public IReadOnlyList<EngineSegment?>? Segments { get; init; }
    /// <summary>Records removed by <see cref="AlignmentWordRepair"/>; counted only.</summary>
    [JsonPropertyName("engine_duplicate_words"), JsonConverter(typeof(LenientList<EngineWord>))] public IReadOnlyList<EngineWord?>? EngineDuplicateWords { get; init; }
    /// <summary>Records split by <see cref="AlignmentWordRepair.SplitMergedWords"/>, as the engine returned them.</summary>
    [JsonPropertyName("engine_split_words"), JsonConverter(typeof(LenientList<EngineWord>))] public IReadOnlyList<EngineWord?>? EngineSplitWords { get; init; }
    /// <summary>Whether the engine ran in guided mode: only the presence of a non-null <c>guidance</c> value matters.</summary>
    [JsonPropertyName("guidance"), JsonConverter(typeof(Presence))] public bool HasGuidance { get; init; }

    public static EngineAlignment Read(JsonElement value) => value.ValueKind == JsonValueKind.Object
        ? value.Deserialize<EngineAlignment>() ?? new EngineAlignment() : new EngineAlignment();

    public static EngineAlignment Read(System.Text.Json.Nodes.JsonObject value) => value.Deserialize<EngineAlignment>() ?? new EngineAlignment();
}

public sealed record EngineSegment
{
    [JsonPropertyName("words"), JsonConverter(typeof(LenientList<EngineWord>))] public IReadOnlyList<EngineWord?>? Words { get; init; }
}

/// <summary>One engine word record: the token with its leading space and its times in seconds.</summary>
public sealed record EngineWord
{
    [JsonPropertyName("word"), JsonConverter(typeof(LenientString))] public string? Word { get; init; }
    [JsonPropertyName("start"), JsonConverter(typeof(LenientDouble))] public double? Start { get; init; }
    [JsonPropertyName("end"), JsonConverter(typeof(LenientDouble))] public double? End { get; init; }
}

/// <summary>Read view of a written <c>alignment.json</c> report (see <see cref="AlignmentReport"/>).</summary>
public sealed record AlignmentReportView
{
    [JsonPropertyName("requires_review"), JsonConverter(typeof(LenientTrue))] public bool RequiresReview { get; init; }
    [JsonPropertyName("cues"), JsonConverter(typeof(LenientList<ReportCueView>))] public IReadOnlyList<ReportCueView?>? Cues { get; init; }
    [JsonPropertyName("alignment"), JsonConverter(typeof(LenientObject<EngineAlignment>))] public EngineAlignment? Alignment { get; init; }

    public static AlignmentReportView Read(JsonElement value) => value.ValueKind == JsonValueKind.Object
        ? value.Deserialize<AlignmentReportView>() ?? new AlignmentReportView() : new AlignmentReportView();
}

public sealed record ReportCueView
{
    [JsonPropertyName("start"), JsonConverter(typeof(LenientLong))] public long? Start { get; init; }
    [JsonPropertyName("end"), JsonConverter(typeof(LenientLong))] public long? End { get; init; }
    [JsonPropertyName("text"), JsonConverter(typeof(LenientString))] public string? Text { get; init; }
}

/// <summary>An array whose non-object elements read as null; any other value reads as absent.</summary>
public sealed class LenientList<T> : JsonConverter<IReadOnlyList<T?>?> where T : class
{
    public override IReadOnlyList<T?>? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType != JsonTokenType.StartArray)
        {
            reader.Skip();
            return null;
        }
        var items = new List<T?>();
        while (reader.Read() && reader.TokenType != JsonTokenType.EndArray)
        {
            if (reader.TokenType == JsonTokenType.StartObject) items.Add(JsonSerializer.Deserialize<T>(ref reader, options));
            else
            {
                reader.Skip();
                items.Add(null);
            }
        }
        return items;
    }

    public override void Write(Utf8JsonWriter writer, IReadOnlyList<T?>? value, JsonSerializerOptions options) =>
        JsonSerializer.Serialize(writer, value, options);
}

/// <summary>An object, or absent for any other value.</summary>
public sealed class LenientObject<T> : JsonConverter<T?> where T : class
{
    public override T? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.StartObject) return JsonSerializer.Deserialize<T>(ref reader, options);
        reader.Skip();
        return null;
    }

    public override void Write(Utf8JsonWriter writer, T? value, JsonSerializerOptions options) => JsonSerializer.Serialize(writer, value, options);
}

public sealed class LenientString : JsonConverter<string?>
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
        if (value is null) writer.WriteNullValue();
        else writer.WriteStringValue(value);
    }
}

public sealed class LenientDouble : JsonConverter<double?>
{
    public override bool HandleNull => true;
    public override double? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options) =>
        reader.TokenType == JsonTokenType.Number && reader.TryGetDouble(out var value) ? value : Skip(ref reader);

    private static double? Skip(ref Utf8JsonReader reader)
    {
        reader.Skip();
        return null;
    }

    public override void Write(Utf8JsonWriter writer, double? value, JsonSerializerOptions options)
    {
        if (value is { } number) writer.WriteNumberValue(number);
        else writer.WriteNullValue();
    }
}

public sealed class LenientLong : JsonConverter<long?>
{
    public override bool HandleNull => true;
    public override long? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options) =>
        reader.TokenType == JsonTokenType.Number && reader.TryGetInt64(out var value) ? value : Skip(ref reader);

    private static long? Skip(ref Utf8JsonReader reader)
    {
        reader.Skip();
        return null;
    }

    public override void Write(Utf8JsonWriter writer, long? value, JsonSerializerOptions options)
    {
        if (value is { } number) writer.WriteNumberValue(number);
        else writer.WriteNullValue();
    }
}

/// <summary>True only for the JSON literal <c>true</c>.</summary>
public sealed class LenientTrue : JsonConverter<bool>
{
    public override bool HandleNull => true;
    public override bool Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        var value = reader.TokenType == JsonTokenType.True;
        reader.Skip();
        return value;
    }

    public override void Write(Utf8JsonWriter writer, bool value, JsonSerializerOptions options) => writer.WriteBooleanValue(value);
}

/// <summary>True when the property holds any value other than <c>null</c>.</summary>
public sealed class Presence : JsonConverter<bool>
{
    public override bool HandleNull => true;
    public override bool Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        var value = reader.TokenType != JsonTokenType.Null;
        reader.Skip();
        return value;
    }

    public override void Write(Utf8JsonWriter writer, bool value, JsonSerializerOptions options) => throw new NotSupportedException();
}

#endregion

#region Word timings document

/// <summary><c>words.json</c> of a book track, written in canonical JSON for the app.</summary>
internal sealed record WordTimingsDocument(
    [property: JsonPropertyName("schemaVersion")] int SchemaVersion,
    [property: JsonPropertyName("trackID")] string TrackId,
    [property: JsonPropertyName("audioSHA256")] string AudioSha256,
    [property: JsonPropertyName("textSHA256")] string TextSha256,
    [property: JsonPropertyName("words")] IReadOnlyList<WordTiming> Words);

internal sealed record WordTiming(
    [property: JsonPropertyName("text")] string Text,
    [property: JsonPropertyName("start")] double Start,
    [property: JsonPropertyName("end")] double End);

#endregion

public static partial class BookTimings
{
    public static string Clean(string text) => Whitespace().Replace(text.Replace("\ufeff", "", StringComparison.Ordinal).Normalize(NormalizationForm.FormC), " ").Trim(' ');

    public static AlignedWord[] Read(JsonElement report) => Read(AlignmentReportView.Read(report));

    public static AlignedWord[] Read(AlignmentReportView report) => Words(report.Alignment ?? new EngineAlignment());

    public static void Validate(IEnumerable<BookCue> cues, double duration)
    {
        var previous = 0L;
        var any = false;
        foreach (var cue in cues)
        {
            if (cue.Start < previous || cue.End <= cue.Start || cue.End > duration * 1000 + 100) throw Bad();
            previous = cue.End;
            any = true;
        }
        if (!any) throw Bad();
    }

    public static BookCue[] ReadCues(JsonElement report) => ReadCues(AlignmentReportView.Read(report));

    public static BookCue[] ReadCues(AlignmentReportView report) => (report.Cues ?? []).Select(item =>
        new BookCue(item?.Start ?? throw Bad(), item.End ?? throw Bad(), item.Text ?? throw Bad())).ToArray();

    public static List<BookCue> Cues(IReadOnlyList<AlignedWord> words, int maximumChars = 42, double maximumDuration = 6, double maximumGap = .8, double offset = 0)
    {
        var cues = new List<BookCue>();
        var group = new List<AlignedWord>();
        foreach (var word in words)
        {
            if (group.Count > 0 && (word.End - group[0].Start > maximumDuration || word.Start - group[^1].End > maximumGap || Lines(group.Append(word), maximumChars).Count > 2))
                Flush(false);
            group.Add(word);
            if (SentenceEnd().IsMatch(word.Word.Trim())) Flush(false);
        }
        Flush(true);
        return cues;

        void Flush(bool final)
        {
            if (group.Count == 0) return;
            var start = ToMs(group[0].Start + offset);
            var end = ToMs(group[^1].End + offset);
            if (ToMs(group[^1].End) <= ToMs(group[0].Start))
            {
                if (!final) return;
                if (cues.Count == 0) throw Bad();
                cues[^1] = cues[^1] with { Text = cues[^1].Text + " " + string.Concat(group.Select(word => word.Word)).Trim(), End = Math.Max(cues[^1].End, end) };
            }
            else cues.Add(new BookCue(start, end, string.Join('\n', Lines(group, maximumChars))));
            group.Clear();
        }
    }

    public static string Subtitle(IReadOnlyList<BookCue> cues, bool vtt = false) =>
        (vtt ? "WEBVTT\n\n" : "") + string.Join("\n\n", cues.Select((cue, index) =>
            FormattableString.Invariant($"{index + 1}\n{Timestamp(cue.Start, vtt)} --> {Timestamp(cue.End, vtt)}\n{Escape(cue.Text)}"))) + "\n";

    public static AlignedWord[] ValidateWords(JsonElement raw, string text, bool allowUntimed) =>
        ValidateWords(EngineAlignment.Read(raw), text, allowUntimed);

    public static AlignedWord[] ValidateWords(EngineAlignment raw, string text, bool allowUntimed)
    {
        var words = Words(raw);
        if (words.Length == 0 || Clean(string.Concat(words.Select(word => word.Word))) != text)
            throw new CloudException("TEXT_MISMATCH");
        var previous = 0L;
        var positive = false;
        foreach (var word in words)
        {
            var start = ToMs(word.Start);
            var end = ToMs(word.End);
            if (word.Start < 0 || word.End < word.Start || start < previous || !allowUntimed && start == end) throw Bad();
            positive |= end > start;
            previous = end;
        }
        if (!positive) throw Bad();
        return words;
    }

    public static async Task WriteWords(string path, IReadOnlyList<AlignedWord> words, IReadOnlyList<BookCue> cues, string track,
        string audio, double duration, CancellationToken cancellation)
    {
        await using var input = File.OpenRead(audio);
        var audioHash = Convert.ToHexStringLower(await SHA256.HashDataAsync(input, cancellation));
        var expectedText = Clean(string.Join("\n\n", cues.Select(cue => cue.Text)));
        await File.WriteAllBytesAsync(path, EncodeWords(words, expectedText, track, audioHash, duration), cancellation);
    }

    public static byte[] EncodeWords(IReadOnlyList<AlignedWord> words, string expectedText, string track, string audioHash, double duration)
    {
        if (!double.IsFinite(duration) || duration <= 0 || !Regex.IsMatch(audioHash, "^[a-f0-9]{64}\\z"))
            throw Bad();
        expectedText = Clean(expectedText);
        var expected = expectedText.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        if (expected.Length != words.Count) throw Bad();
        var previous = 0.0;
        var output = new List<WordTiming>(words.Count);
        for (var index = 0; index < words.Count; index++)
        {
            var word = words[index];
            var token = Clean(word.Word);
            // ValidateWords compares whole milliseconds, so a start up to a millisecond before the previous end passed it: such
            // sub-millisecond overlaps (from rounding in the engine) start at the previous end instead of failing the whole book.
            var start = word.Start < previous && previous - word.Start <= .001 ? previous : word.Start;
            var end = Math.Max(word.End, start);
            if (token.Length == 0 || token.Contains(' ') || token != expected[index] || start < 0 ||
                word.End < word.Start || start + .000001 < previous || end > duration) throw Bad();
            previous = end;
            output.Add(new WordTiming(token, start, end));
        }
        var textHash = Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(expectedText)));
        var encoded = Encoding.UTF8.GetBytes(CanonicalJson.Serialize(JsonSerializer.SerializeToElement(
            new WordTimingsDocument(1, track, audioHash, textHash, output))));
        if (encoded.Length > 10_000_000) throw Bad();
        return encoded;
    }

    private static List<string> Lines(IEnumerable<AlignedWord> group, int maximumChars)
    {
        var lines = new List<string>();
        var line = new StringBuilder();
        var length = 0;
        foreach (var token in Clean(string.Concat(group.Select(word => word.Word))).Split(' ', StringSplitOptions.RemoveEmptyEntries))
        {
            var size = token.EnumerateRunes().Count();
            if (length > 0 && length + size + 1 > maximumChars) { lines.Add(line.ToString()); line.Clear(); length = 0; }
            if (length > 0) { line.Append(' '); length++; }
            line.Append(token);
            length += size;
        }
        if (length > 0) lines.Add(line.ToString());
        return lines;
    }

    private static string Escape(string text) => text.Replace("&", "&amp;", StringComparison.Ordinal)
        .Replace("<", "&lt;", StringComparison.Ordinal).Replace(">", "&gt;", StringComparison.Ordinal);
    public static long ToMs(double seconds) => (long)Math.Round(seconds * 1000);
    private static string Timestamp(long ms, bool vtt) => FormattableString.Invariant($"{ms / 3_600_000:00}:{ms / 60_000 % 60:00}:{ms / 1000 % 60:00}{(vtt ? '.' : ',')}{ms % 1000:000}");
    /// <summary>All words in order; segments that are not objects contribute none, malformed words are INVALID_TIMINGS.</summary>
    private static AlignedWord[] Words(EngineAlignment raw) => (raw.Segments ?? []).SelectMany(segment => segment?.Words ?? [])
        .Select(word => new AlignedWord(word?.Word ?? throw Bad(), Seconds(word.Start), Seconds(word.End))).ToArray();

    private static double Seconds(double? value) => value is { } number && double.IsFinite(number) ? number : throw Bad();
    private static CloudException Bad() => new("INVALID_TIMINGS");

    [GeneratedRegex(@"[\u0009-\u000d\u001c-\u001f\u0020\u0085\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+")]
    private static partial Regex Whitespace();
    [GeneratedRegex("""[.!?…][”’"»)]*$""")]
    private static partial Regex SentenceEnd();
}
