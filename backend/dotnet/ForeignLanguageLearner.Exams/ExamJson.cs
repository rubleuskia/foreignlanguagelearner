using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Exams;

/// <summary>Serializer settings for exam documents.</summary>
public static class ExamJson
{
    /// <summary>
    /// Public wire and storage format (HTTP bodies, attempt <c>data_json</c>, catalog <c>summary_json</c>, import receipts):
    /// default escaping, explicit nulls kept unless a property says otherwise.
    /// </summary>
    public static readonly JsonSerializerOptions Options = new();

    /// <summary>Admin CLI output: the same model, indented, as <c>JsonNode.ToString()</c> prints it.</summary>
    public static readonly JsonSerializerOptions Indented = new() { WriteIndented = true };

    public static string Serialize<T>(T value) => JsonSerializer.Serialize(value, Options);

    public static T Read<T>(JsonNode node) => node.Deserialize<T>(Options) ?? throw new JsonException($"Empty {typeof(T).Name}");

    /// <summary>
    /// Reads an HTTP request body. Text that is not valid Unicode (an escaped lone UTF-16 surrogate) cannot be read as a string;
    /// such a body is an invalid request, like any other malformed one.
    /// </summary>
    internal static T ReadRequest<T>(JsonNode body)
    {
        try { return Read<T>(body); }
        catch (InvalidOperationException) { throw new ExamException("INVALID_EXAM_REQUEST"); }
    }

    public static T Read<T>(string json) => JsonSerializer.Deserialize<T>(json, Options) ?? throw new JsonException($"Empty {typeof(T).Name}");

    public static T Read<T>(JsonElement element) => element.Deserialize<T>(Options) ?? throw new JsonException($"Empty {typeof(T).Name}");

    /// <summary>The text <see cref="JsonNode.ToString()"/> gives for a value: a string itself, any other value as indented JSON.</summary>
    public static string Display(JsonElement value) => value.ValueKind == JsonValueKind.String ? value.GetString()! : JsonSerializer.Serialize(value, Indented);

    public static JsonElement ToElement<T>(T value) => JsonSerializer.SerializeToElement(value, Options);
}

/// <summary>
/// A request field read without failing deserialization: absence, an invalid JSON type and a valid value are distinguished
/// so that validation can report the field-specific error codes of the HTTP contract in their established order.
/// </summary>
[JsonConverter(typeof(JsonFieldConverterFactory))]
public readonly struct JsonField<T>
{
    internal JsonField(JsonElement raw, T? value, bool valid)
    {
        IsPresent = true;
        Raw = raw;
        IsValid = valid;
        this.value = value;
    }

    private readonly T? value;

    public bool IsPresent { get; }
    public bool IsValid { get; }

    /// <summary>The JSON <c>null</c> literal was supplied.</summary>
    public bool IsNull => IsPresent && Raw.ValueKind == JsonValueKind.Null;

    /// <summary>The supplied JSON value, for validators outside this project that take a <see cref="JsonElement"/>.</summary>
    public JsonElement Raw { get; }

    public T Value => IsValid ? value! : throw new InvalidOperationException("The field has no valid value");

    public bool TryGet(out T result)
    {
        result = value!;
        return IsValid;
    }
}

internal sealed class JsonFieldConverterFactory : JsonConverterFactory
{
    public override bool CanConvert(Type typeToConvert) => typeToConvert.IsGenericType && typeToConvert.GetGenericTypeDefinition() == typeof(JsonField<>);

    public override JsonConverter CreateConverter(Type typeToConvert, JsonSerializerOptions options) =>
        (JsonConverter)Activator.CreateInstance(typeof(JsonFieldConverter<>).MakeGenericType(typeToConvert.GetGenericArguments()[0]))!;
}

internal sealed class JsonFieldConverter<T> : JsonConverter<JsonField<T>>
{
    public override bool HandleNull => true;

    public override JsonField<T> Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        using var document = JsonDocument.ParseValue(ref reader);
        var raw = document.RootElement.Clone();
        try
        {
            var value = raw.Deserialize<T>(options);
            return new JsonField<T>(raw, value, value is not null);
        }
        catch (Exception error) when (error is JsonException or InvalidOperationException or FormatException)
        {
            return new JsonField<T>(raw, default, false);
        }
    }

    public override void Write(Utf8JsonWriter writer, JsonField<T> value, JsonSerializerOptions options) =>
        throw new NotSupportedException("Request fields are read-only");
}

/// <summary>
/// An optional output field that distinguishes an absent key from an explicit <c>null</c>, for documents copied from the exam
/// package where the schema allows both (<c>time_limit_seconds</c>). Declare it with
/// <c>[JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)]</c>.
/// </summary>
[JsonConverter(typeof(JsonOptionalConverterFactory))]
public readonly record struct JsonOptional<T>(bool IsPresent, T? Value)
{
    public static implicit operator JsonOptional<T>(T? value) => new(true, value);
}

internal sealed class JsonOptionalConverterFactory : JsonConverterFactory
{
    public override bool CanConvert(Type typeToConvert) => typeToConvert.IsGenericType && typeToConvert.GetGenericTypeDefinition() == typeof(JsonOptional<>);

    public override JsonConverter CreateConverter(Type typeToConvert, JsonSerializerOptions options) =>
        (JsonConverter)Activator.CreateInstance(typeof(JsonOptionalConverter<>).MakeGenericType(typeToConvert.GetGenericArguments()[0]))!;
}

internal sealed class JsonOptionalConverter<T> : JsonConverter<JsonOptional<T>>
{
    public override bool HandleNull => true;

    public override JsonOptional<T> Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options) =>
        new(true, JsonSerializer.Deserialize<T>(ref reader, options));

    public override void Write(Utf8JsonWriter writer, JsonOptional<T> value, JsonSerializerOptions options) =>
        JsonSerializer.Serialize(writer, value.Value, options);
}
