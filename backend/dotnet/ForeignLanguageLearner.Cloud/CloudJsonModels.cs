using System.Buffers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Cloud;

/// <summary>Serializer settings shared by the cloud services.</summary>
public static class CloudJsonOptions
{
    /// <summary>Public wire format (HTTP bodies, queue messages): default escaping, explicit nulls kept, case-sensitive names.</summary>
    public static readonly JsonSerializerOptions Wire = new();

    /// <summary>DynamoDB records: absent optional attributes are not written.</summary>
    public static readonly JsonSerializerOptions Storage = new() { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };
}

#region Loose reading

// External payloads (API Gateway events, Cognito attributes, Apple and OpenAI responses) are validated field by field with their own
// error codes. These converters let a typed model read such a payload without failing on a field of an unexpected JSON type:
// the field reads as null, exactly as the former untyped accessors (Text, Integer, Child, Array) did, and the validation that
// follows reports it.

/// <summary>Reads a JSON string; any other value reads as <c>null</c>.</summary>
public sealed class LooseStringConverter : JsonConverter<string?>
{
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

/// <summary>Reads a list claim. The HTTP API JWT authorizer passes it as a string such as <c>[a b]</c>; a JSON array of strings is
/// also accepted. Any other value reads as an empty list.</summary>
public sealed class GatewayListClaimConverter : JsonConverter<IReadOnlyList<string>>
{
    public override IReadOnlyList<string> Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.String)
        {
            var text = reader.GetString()!.Trim();
            if (text.StartsWith('[') && text.EndsWith(']')) text = text[1..^1];
            return text.Split([' ', ','], StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        }
        if (reader.TokenType != JsonTokenType.StartArray) { reader.Skip(); return []; }
        var values = new List<string>();
        while (reader.Read() && reader.TokenType != JsonTokenType.EndArray)
        {
            if (reader.TokenType == JsonTokenType.String) values.Add(reader.GetString()!);
            else reader.Skip();
        }
        return values;
    }

    public override void Write(Utf8JsonWriter writer, IReadOnlyList<string> value, JsonSerializerOptions options)
    {
        writer.WriteStartArray();
        foreach (var item in value) writer.WriteStringValue(item);
        writer.WriteEndArray();
    }
}

/// <summary>Reads a JSON number that fits a 64-bit integer; any other value reads as <c>null</c>.</summary>
public sealed class LooseInt64Converter : JsonConverter<long?>
{
    public override long? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.Number && reader.TryGetInt64(out var value)) return value;
        reader.Skip();
        return null;
    }

    public override void Write(Utf8JsonWriter writer, long? value, JsonSerializerOptions options)
    {
        if (value is { } number) writer.WriteNumberValue(number);
        else writer.WriteNullValue();
    }
}

/// <summary>Reads a JSON object into <typeparamref name="T"/>; any other value reads as <c>null</c>.</summary>
public sealed class LooseObjectConverter<T> : JsonConverter<T?> where T : class
{
    public override T? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.StartObject) return JsonSerializer.Deserialize<T>(ref reader, options);
        reader.Skip();
        return null;
    }

    public override void Write(Utf8JsonWriter writer, T? value, JsonSerializerOptions options) => JsonSerializer.Serialize(writer, value, options);
}

/// <summary>Reads a JSON array of objects; a non-array reads as <c>null</c> and a non-object element as a <c>null</c> element.</summary>
public sealed class LooseListConverter<T> : JsonConverter<IReadOnlyList<T?>?> where T : class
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

/// <summary>Reads a JSON array of strings; a non-array reads as <c>null</c> and a non-string element as a <c>null</c> element.</summary>
public sealed class LooseStringListConverter : JsonConverter<IReadOnlyList<string?>?>
{
    public override IReadOnlyList<string?>? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType != JsonTokenType.StartArray)
        {
            reader.Skip();
            return null;
        }
        var items = new List<string?>();
        while (reader.Read() && reader.TokenType != JsonTokenType.EndArray)
        {
            if (reader.TokenType == JsonTokenType.String) items.Add(reader.GetString());
            else
            {
                reader.Skip();
                items.Add(null);
            }
        }
        return items;
    }

    public override void Write(Utf8JsonWriter writer, IReadOnlyList<string?>? value, JsonSerializerOptions options) =>
        JsonSerializer.Serialize(writer, value, options);
}

/// <summary>The members of a JSON object of strings in document order, duplicates included; a non-string member reads as a
/// <c>null</c> value and a non-object as <c>null</c>.</summary>
public sealed class LooseStringPairsConverter : JsonConverter<IReadOnlyList<KeyValuePair<string, string?>>?>
{
    public override IReadOnlyList<KeyValuePair<string, string?>>? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType != JsonTokenType.StartObject)
        {
            reader.Skip();
            return null;
        }
        var items = new List<KeyValuePair<string, string?>>();
        while (reader.Read() && reader.TokenType != JsonTokenType.EndObject)
        {
            var name = reader.GetString()!;
            reader.Read();
            string? value = null;
            if (reader.TokenType == JsonTokenType.String) value = reader.GetString();
            else reader.Skip();
            items.Add(KeyValuePair.Create(name, value));
        }
        return items;
    }

    public override void Write(Utf8JsonWriter writer, IReadOnlyList<KeyValuePair<string, string?>>? value, JsonSerializerOptions options)
    {
        if (value is null)
        {
            writer.WriteNullValue();
            return;
        }
        writer.WriteStartObject();
        foreach (var (name, text) in value) writer.WriteString(name, text);
        writer.WriteEndObject();
    }
}

/// <summary>Helpers for <see cref="LooseStringPairsConverter"/> values.</summary>
public static class LooseStringPairs
{
    /// <summary>The value of the last member named <paramref name="name"/> (ordinal), as a JSON property lookup returns it.</summary>
    public static string? Lookup(this IReadOnlyList<KeyValuePair<string, string?>>? pairs, string name)
    {
        if (pairs is null) return null;
        for (var index = pairs.Count - 1; index >= 0; index--)
            if (pairs[index].Key == name) return pairs[index].Value;
        return null;
    }
}

/// <summary>A JSON scalar read without failing on its type, for fields whose presence, kind and value are validated separately:
/// absent (<see cref="Present"/> is false), <c>null</c>, a string, a number or a boolean. Objects and arrays are recorded by kind only.</summary>
[JsonConverter(typeof(JsonScalarConverter))]
public readonly record struct JsonScalar
{
    /// <summary>Whether the property was present in the document, even with a <c>null</c> value.</summary>
    public bool Present { get; init; }

    /// <summary>The JSON kind of the value; <see cref="JsonValueKind.Undefined"/> when absent.</summary>
    public JsonValueKind Kind { get; init; }

    /// <summary>The value of a string.</summary>
    public string? String { get; init; }

    /// <summary>The value of a number that fits a 64-bit integer.</summary>
    public long? Integer { get; init; }

    /// <summary>A string's value or a number's text as written; <c>null</c> for other kinds.</summary>
    public string? Text { get; init; }
}

public sealed class JsonScalarConverter : JsonConverter<JsonScalar>
{
    public override JsonScalar Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        switch (reader.TokenType)
        {
            case JsonTokenType.String:
                var text = reader.GetString();
                return new JsonScalar { Present = true, Kind = JsonValueKind.String, String = text, Text = text };
            case JsonTokenType.Number:
                var raw = Encoding.UTF8.GetString(reader.HasValueSequence ? reader.ValueSequence.ToArray() : reader.ValueSpan);
                return new JsonScalar
                {
                    Present = true, Kind = JsonValueKind.Number, Text = raw, Integer = reader.TryGetInt64(out var number) ? number : null,
                };
            case JsonTokenType.True: return new JsonScalar { Present = true, Kind = JsonValueKind.True };
            case JsonTokenType.False: return new JsonScalar { Present = true, Kind = JsonValueKind.False };
            case JsonTokenType.Null: return new JsonScalar { Present = true, Kind = JsonValueKind.Null };
            case JsonTokenType.StartObject:
                reader.Skip();
                return new JsonScalar { Present = true, Kind = JsonValueKind.Object };
            default:
                reader.Skip();
                return new JsonScalar { Present = true, Kind = JsonValueKind.Array };
        }
    }

    public override void Write(Utf8JsonWriter writer, JsonScalar value, JsonSerializerOptions options)
    {
        switch (value.Kind)
        {
            case JsonValueKind.String: writer.WriteStringValue(value.String); break;
            case JsonValueKind.Number: writer.WriteRawValue(value.Text!); break;
            case JsonValueKind.True: writer.WriteBooleanValue(true); break;
            case JsonValueKind.False: writer.WriteBooleanValue(false); break;
            case JsonValueKind.Null or JsonValueKind.Undefined: writer.WriteNullValue(); break;
            default: throw new NotSupportedException("Only scalar values are written");
        }
    }
}

#endregion
