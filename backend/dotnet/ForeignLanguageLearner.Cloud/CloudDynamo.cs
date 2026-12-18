using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2.Model;
using Attributes = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Cloud;

public static class CloudDynamo
{
    public static Attributes Attributes(JsonObject row) => row.ToDictionary(item => item.Key, item => Encode(item.Value));

    public static JsonObject Row(Attributes data) => new(data.Select(pair => KeyValuePair.Create(pair.Key, Decode(pair.Value))));

    public static JsonNode? Copy(this JsonObject row, string key) => row[key]?.DeepClone();
    public static string Text(this JsonObject row, string key) => row[key]?.GetValue<string>() ?? throw new InvalidDataException($"Missing DynamoDB record field {key}");
    public static long Number(this JsonObject row, string key) => row[key] is { } value && long.TryParse(value.ToString(),
        NumberStyles.Integer, CultureInfo.InvariantCulture, out var number) ? number : throw new InvalidDataException($"Invalid DynamoDB record field {key}");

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
