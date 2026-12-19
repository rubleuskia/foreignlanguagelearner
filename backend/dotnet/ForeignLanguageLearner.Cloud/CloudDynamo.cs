using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2.Model;
using Attributes = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Cloud;

public static class CloudDynamo
{
    /// <summary>Maps a typed record to DynamoDB attributes through its JSON shape: numbers become N, strings S, booleans BOOL,
    /// objects M and arrays L. Null properties are written as NULL unless the options omit them.</summary>
    public static Attributes Item<T>(T value, JsonSerializerOptions options) =>
        JsonSerializer.SerializeToNode(value, options) is JsonObject row ? Attributes(row) : throw new InvalidDataException("DynamoDB items must be objects");

    /// <summary>Reads a DynamoDB item into a typed record; attributes without a matching property are ignored.</summary>
    public static T Item<T>(Attributes data, JsonSerializerOptions options) =>
        Row(data).Deserialize<T>(options) ?? throw new InvalidDataException("Empty DynamoDB item");

    /// <summary>Encodes one typed value as a DynamoDB attribute value.</summary>
    public static AttributeValue Value<T>(T value, JsonSerializerOptions options) => Encode(JsonSerializer.SerializeToNode(value, options));

    // The JSON tree is only the intermediate form between a typed record and DynamoDB attributes; it never leaves this class.
    private static Attributes Attributes(JsonObject row) => row.ToDictionary(item => item.Key, item => Encode(item.Value));

    private static JsonObject Row(Attributes data) => new(data.Select(pair => KeyValuePair.Create(pair.Key, Decode(pair.Value))));

    private static AttributeValue Encode(JsonNode? value)
    {
        return value?.GetValueKind() switch
        {
            null or JsonValueKind.Null => new AttributeValue { NULL = true },
            JsonValueKind.String => new AttributeValue { S = value.GetValue<string>() },
            JsonValueKind.Number => new AttributeValue { N = value.ToJsonString() },
            JsonValueKind.True or JsonValueKind.False => new AttributeValue { BOOL = value.GetValue<bool>() },
            JsonValueKind.Array => new AttributeValue { L = value.AsArray().Select(Encode).ToList() },
            JsonValueKind.Object => new AttributeValue { M = Attributes(value.AsObject()) },
            _ => throw new InvalidDataException("Invalid DynamoDB value"),
        };
    }

    private static JsonNode? Decode(AttributeValue value)
    {
        if (value.NULL == true) return null;
        if (value.S is not null) return JsonValue.Create(value.S);
        if (value.N is not null) return JsonNode.Parse(value.N);
        if (value.BOOL is not null) return JsonValue.Create(value.BOOL.Value);
        if (value.M is not null) return Row(value.M);
        if (value.L is not null) return new JsonArray(value.L.Select(Decode).ToArray());
        if (value.SS is not null) return new JsonArray(value.SS.Select(text => (JsonNode?)JsonValue.Create(text)).ToArray());
        throw new InvalidDataException("Unexpected DynamoDB value");
    }
}
