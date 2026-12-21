using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Cloud;

public sealed record ProductAllowance(int Translations, int Alignments)
{
    public int For(string feature) => feature switch
    {
        "translations" => Translations, "alignments" => Alignments, _ => throw new ArgumentOutOfRangeException(nameof(feature)),
    };
}

public sealed record CloudPolicy(string Version, IReadOnlyDictionary<string, ProductAllowance> Products,
    int DailyLimit, int ConcurrentLimit, int PerUserConcurrent, int PerUserMinute, string Model, int OutputTokens,
    bool Enabled, bool AlignmentEnabled)
{
    private static readonly string[] Required =
        ["version", "products", "daily_limit", "concurrent_limit", "per_user_concurrent", "per_user_minute", "model", "output_tokens"];

    /// <summary>Validates the operator-supplied policy document and its exact field set. The validation reads the raw document because
    /// the policy version is a fingerprint of that document as written.</summary>
    public static CloudPolicy Load(string raw, bool enabled, bool alignmentEnabled)
    {
        using var document = JsonDocument.Parse(raw);
        var data = document.RootElement;
        if (!Fields(data, Required) || data.Text("version") is not { Length: > 0 } version)
            throw new InvalidDataException("Invalid cloud policy");
        var model = data.Text("model");
        if (model is not ("gpt-5-mini" or "gpt-5-nano")) throw new InvalidDataException("Unsupported service model");
        var daily = Limit(data, "daily_limit");
        var concurrent = Limit(data, "concurrent_limit");
        var perUser = Limit(data, "per_user_concurrent");
        var perMinute = Limit(data, "per_user_minute");
        var output = Limit(data, "output_tokens");
        if (output > 4096 || perUser > concurrent) throw new InvalidDataException("Invalid execution limits");
        var productMap = data.Child("products");
        if (productMap.ValueKind != JsonValueKind.Object) throw new InvalidDataException("Invalid product allowances");
        var products = new Dictionary<string, ProductAllowance>(StringComparer.Ordinal);
        foreach (var product in productMap.EnumerateObject())
        {
            var allowances = product.Value;
            if (product.Name.Length == 0 || !Fields(allowances, ["translations", "alignments"]) ||
                !products.TryAdd(product.Name, new ProductAllowance(Limit(allowances, "translations", 0), Limit(allowances, "alignments", 0))))
                throw new InvalidDataException("Invalid product allowances");
        }
        var effective = JsonSerializer.SerializeToElement(new
        {
            policy = data, model_settings = TranslationProtocol.ModelReasoning, context_prompt = TranslationPrompts.Context,
            word_prompt = TranslationPrompts.Word, context_schema = TranslationProtocol.Schema("context"),
            word_schema = TranslationProtocol.Schema("word"), listening_prompt = TranslationPrompts.Listening,
            listening_schema = TranslationProtocol.Schema("listening"),
        });
        var suffix = CanonicalJson.Fingerprint(effective, asciiOnly: true)[..16];
        return new CloudPolicy($"{version}-{suffix}", products, daily, concurrent, perUser, perMinute, model, output, enabled, alignmentEnabled);
    }

    public static (string Id, long Reset) Period(long now)
    {
        var date = DateTimeOffset.FromUnixTimeSeconds(now);
        var start = new DateTimeOffset(date.Year, date.Month, 1, 0, 0, 0, TimeSpan.Zero);
        return (start.ToString("yyyy-MM", CultureInfo.InvariantCulture), start.AddMonths(1).ToUnixTimeSeconds());
    }

    private static bool Fields(JsonElement value, string[] fields) => value.ValueKind == JsonValueKind.Object &&
        value.EnumerateObject().Count() == fields.Length && fields.All(name => value.TryGetProperty(name, out _));

    private static int Limit(JsonElement value, string name, int min = 1) => value.Integer(name) is { } number && number >= min && number <= 100000
        ? (int)number : throw new InvalidDataException("Invalid policy limit");
}

/// <summary>
/// Canonical JSON (keys in code-point order, fixed separators and string escaping) and its SHA-256 fingerprint. It works on a raw
/// <see cref="JsonElement"/> because the canonical form is defined over any JSON value: it fingerprints idempotent request bodies of
/// different shapes and serializes provider requests byte-for-byte; callers serialize their typed model to an element first.
/// </summary>
public static class CanonicalJson
{
    private static readonly UTF8Encoding StrictUtf8 = new(false, true);

    public static string Fingerprint(JsonElement value, bool asciiOnly = false, bool spaced = false) =>
        Convert.ToHexStringLower(SHA256.HashData(StrictUtf8.GetBytes(Serialize(value, asciiOnly, spaced))));

    public static string Serialize(JsonElement value, bool asciiOnly = false, bool spaced = false)
    {
        var output = new StringBuilder();
        Write(value, output, asciiOnly, spaced);
        return output.ToString();
    }

    private static void Write(JsonElement value, StringBuilder output, bool asciiOnly, bool spaced)
    {
        switch (value.ValueKind)
        {
            case JsonValueKind.Object:
                output.Append('{');
                var first = true;
                foreach (var property in value.EnumerateObject().OrderBy(item => item.Name, CodePointOrder.Instance))
                {
                    if (!first) output.Append(spaced ? ", " : ",");
                    first = false;
                    String(property.Name, output, asciiOnly);
                    output.Append(spaced ? ": " : ":");
                    Write(property.Value, output, asciiOnly, spaced);
                }
                output.Append('}');
                break;
            case JsonValueKind.Array:
                output.Append('[');
                for (var index = 0; index < value.GetArrayLength(); index++)
                {
                    if (index != 0) output.Append(spaced ? ", " : ",");
                    Write(value[index], output, asciiOnly, spaced);
                }
                output.Append(']');
                break;
            case JsonValueKind.String:
                String(value.GetString()!, output, asciiOnly);
                break;
            case JsonValueKind.Number when value.TryGetInt64(out var number):
                output.Append(number.ToString(CultureInfo.InvariantCulture));
                break;
            default:
                output.Append(value.GetRawText());
                break;
        }
    }

    private static void String(string value, StringBuilder output, bool asciiOnly)
    {
        output.Append('"');
        foreach (var character in value)
        {
            switch (character)
            {
                case '"': output.Append("\\\""); break;
                case '\\': output.Append("\\\\"); break;
                case '\b': output.Append("\\b"); break;
                case '\f': output.Append("\\f"); break;
                case '\n': output.Append("\\n"); break;
                case '\r': output.Append("\\r"); break;
                case '\t': output.Append("\\t"); break;
                default:
                    if (character < 32 || (asciiOnly && character >= 127))
                        output.Append("\\u").Append(((int)character).ToString("x4", CultureInfo.InvariantCulture));
                    else output.Append(character);
                    break;
            }
        }
        output.Append('"');
    }

    private sealed class CodePointOrder : IComparer<string>
    {
        public static readonly CodePointOrder Instance = new();
        public int Compare(string? left, string? right)
        {
            using var a = (left ?? "").EnumerateRunes().GetEnumerator();
            using var b = (right ?? "").EnumerateRunes().GetEnumerator();
            while (true)
            {
                var hasA = a.MoveNext();
                var hasB = b.MoveNext();
                if (!hasA || !hasB) return hasA.CompareTo(hasB);
                var comparison = a.Current.Value.CompareTo(b.Current.Value);
                if (comparison != 0) return comparison;
            }
        }
    }
}

public static class TranslationProtocol
{
    public static readonly IReadOnlyDictionary<string, string[]> ModelReasoning = new Dictionary<string, string[]>
    {
        ["gpt-5-mini"] = ["minimal", "low", "medium", "high"],
        ["gpt-5-nano"] = ["minimal", "low", "medium", "high"],
        ["gpt-6-luna"] = ["none", "low", "medium", "high", "xhigh", "max"],
        ["gpt-6.1-terra"] = ["none", "low", "medium", "high", "xhigh", "max"],
        ["gpt-6.1-sol"] = ["low", "medium", "high", "xhigh", "max"],
    };

    /// <summary>The reasoning effort a server-chosen model runs with: the cheapest one it supports.</summary>
    public static string DefaultEffort(string model) => model switch
    {
        "gpt-5-mini" or "gpt-5-nano" => "minimal", "gpt-6-luna" or "gpt-6.1-terra" => "none", _ => "low",
    };

    /// <summary>The strict JSON schema of the model output for a translation kind: <c>context</c>, <c>listening</c>, otherwise <c>word</c>.</summary>
    public static JsonSchemaNode Schema(string kind)
    {
        if (kind == "listening")
            return JsonSchemaNode.Object(("distractors", JsonSchemaNode.Array(JsonSchemaNode.String, minItems: 4, maxItems: 4)));
        if (kind == "context")
            return JsonSchemaNode.Object(
                ("phrase_translation", JsonSchemaNode.String),
                ("word_explanations", JsonSchemaNode.Array(JsonSchemaNode.Strings("source_word", "lemma", "meaning"))));
        return JsonSchemaNode.Object(
            ("definition", JsonSchemaNode.String), ("meaningInContext", JsonSchemaNode.String),
            ("examples", JsonSchemaNode.Array(JsonSchemaNode.Strings("phrase", "translation"), minItems: 1, maxItems: 2)));
    }
}

/// <summary>A node of a strict JSON schema for structured model output.</summary>
public sealed record JsonSchemaNode
{
    public static readonly JsonSchemaNode String = new() { Type = "string" };

    [JsonPropertyName("type")] public required string Type { get; init; }
    [JsonPropertyName("minItems"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MinItems { get; init; }
    [JsonPropertyName("maxItems"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MaxItems { get; init; }
    [JsonPropertyName("items"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public JsonSchemaNode? Items { get; init; }
    [JsonPropertyName("additionalProperties"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? AdditionalProperties { get; init; }
    [JsonPropertyName("properties"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyDictionary<string, JsonSchemaNode>? Properties { get; init; }
    [JsonPropertyName("required"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<string>? Required { get; init; }

    /// <summary>A closed object whose properties, in order, are all required.</summary>
    public static JsonSchemaNode Object(params (string Name, JsonSchemaNode Schema)[] properties)
    {
        var map = new Dictionary<string, JsonSchemaNode>(StringComparer.Ordinal);
        foreach (var (name, schema) in properties) map.Add(name, schema);
        return new() { Type = "object", AdditionalProperties = false, Properties = map, Required = properties.Select(item => item.Name).ToArray() };
    }

    /// <summary>A closed object of required string properties.</summary>
    public static JsonSchemaNode Strings(params string[] names) => Object(names.Select(name => (name, String)).ToArray());

    public static JsonSchemaNode Array(JsonSchemaNode items, int? minItems = null, int? maxItems = null) =>
        new() { Type = "array", MinItems = minItems, MaxItems = maxItems, Items = items };
}
