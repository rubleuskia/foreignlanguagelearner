using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

/// <summary>Typed reads and writes of the digitizer's JSON files, with the package formatting of <c>PackageFiles</c>.</summary>
internal static class ExamJson
{
    /// <summary>Atomically writes <paramref name="value"/> exactly as <c>PackageFiles.WriteJson</c> writes a node.</summary>
    public static void Write<T>(string output, T value)
    {
        var directory = Path.GetDirectoryName(output)!;
        Directory.CreateDirectory(directory);
        var temp = Path.Combine(directory, $".{Guid.NewGuid():N}.tmp");
        try
        {
            using (var stream = new FileStream(temp, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            {
                JsonSerializer.Serialize(stream, value, JsonOptions);
                stream.WriteByte((byte)'\n');
                stream.Flush(flushToDisk: true);
            }
            File.Move(temp, output, overwrite: true);
        }
        finally
        {
            File.Delete(temp);
        }
    }

    /// <summary>Text printed to stdout by the CLI commands (indented, package encoder).</summary>
    public static string Print<T>(T value) => JsonSerializer.Serialize(value, JsonOptions);

    /// <summary>A JSON <c>null</c>, for pass-through fields that must be written as null rather than omitted.</summary>
    public static JsonElement Null { get; } = JsonSerializer.SerializeToElement<object?>(null);

    public static JsonElement OrNull(JsonElement? value) => value ?? Null;
}

/// <summary>Reads a string or a number as its text, as the archive manifest stores <c>year</c> as a number.</summary>
internal sealed class ScalarTextConverter : JsonConverter<string>
{
    public override string? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options) => reader.TokenType switch
    {
        JsonTokenType.String => reader.GetString(),
        JsonTokenType.Number => JsonDocument.ParseValue(ref reader).RootElement.GetRawText(),
        JsonTokenType.True => "true",
        JsonTokenType.False => "false",
        _ => throw new JsonException("Expected a string or a number"),
    };

    public override void Write(Utf8JsonWriter writer, string value, JsonSerializerOptions options) => writer.WriteStringValue(value);
}

/// <summary>Reads a timestamp stored as a number or as numeric text.</summary>
internal sealed class SecondsConverter : JsonConverter<double?>
{
    public override bool HandleNull => true;

    public override double? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.Null) return null;
        var text = reader.TokenType switch
        {
            JsonTokenType.String => reader.GetString(),
            JsonTokenType.Number => JsonDocument.ParseValue(ref reader).RootElement.GetRawText(),
            _ => null,
        };
        if (reader.TokenType is JsonTokenType.StartObject or JsonTokenType.StartArray) reader.Skip();
        return double.TryParse(text, CultureInfo.InvariantCulture, out var value) ? value : double.NaN;
    }

    public override void Write(Utf8JsonWriter writer, double? value, JsonSerializerOptions options)
    {
        if (value is { } number) writer.WriteNumberValue(number);
        else writer.WriteNullValue();
    }
}

/// <summary>An output field that is either absent (the default, not written when the property carries
/// <c>JsonIgnoreCondition.WhenWritingDefault</c>) or present, possibly as an explicit <c>null</c>.</summary>
[JsonConverter(typeof(FieldConverterFactory))]
internal readonly record struct Field<T>
{
    public Field(T? value) { Value = value; IsSet = true; }

    public T? Value { get; }
    public bool IsSet { get; }

    public static implicit operator Field<T>(T? value) => new(value);
}

internal sealed class FieldConverterFactory : JsonConverterFactory
{
    public override bool CanConvert(Type typeToConvert) => typeToConvert.IsGenericType && typeToConvert.GetGenericTypeDefinition() == typeof(Field<>);

    public override JsonConverter CreateConverter(Type typeToConvert, JsonSerializerOptions options) =>
        (JsonConverter)Activator.CreateInstance(typeof(FieldConverter<>).MakeGenericType(typeToConvert.GetGenericArguments()[0]))!;

    private sealed class FieldConverter<T> : JsonConverter<Field<T>>
    {
        public override bool HandleNull => true;

        public override Field<T> Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options) =>
            new(JsonSerializer.Deserialize<T>(ref reader, options));

        public override void Write(Utf8JsonWriter writer, Field<T> value, JsonSerializerOptions options) =>
            JsonSerializer.Serialize(writer, value.Value, options);
    }
}
