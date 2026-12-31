using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Cloud;

/// <summary>Server-owned model settings and output schemas of the translation kinds.</summary>
public static class TranslationProtocol
{
    public static readonly IReadOnlyDictionary<string, string[]> ModelReasoning = new Dictionary<string, string[]>
    {
        ["gpt-6-luna"] = ["none", "low", "medium", "high", "xhigh", "max"],
        ["gpt-6.1-terra"] = ["none", "low", "medium", "high", "xhigh", "max"],
        ["gpt-6.1-sol"] = ["low", "medium", "high", "xhigh", "max"],
    };

    /// <summary>The reasoning effort a server-chosen model runs with: the cheapest one it supports.</summary>
    public static string DefaultEffort(string model) => model switch
    {
        "gpt-6-luna" or "gpt-6.1-terra" => "none", _ => "low",
    };

    /// <summary>The strict JSON schema of the model output for a translation kind: <c>context</c>, <c>precise</c>, <c>word</c>,
    /// <c>listening</c> or <c>question</c>. Any other kind is a programming error.</summary>
    public static JsonSchemaNode Schema(string kind) => kind switch
    {
        "listening" => JsonSchemaNode.Object(("distractors", JsonSchemaNode.Array(JsonSchemaNode.String, minItems: 4, maxItems: 4))),
        "context" or "precise" => JsonSchemaNode.Object(
            ("phrase_translation", JsonSchemaNode.String),
            ("word_explanations", JsonSchemaNode.Array(JsonSchemaNode.Strings("source_word", "lemma", "meaning")))),
        "word" => JsonSchemaNode.Object(
            ("definition", JsonSchemaNode.String), ("meaningInContext", JsonSchemaNode.String),
            ("examples", JsonSchemaNode.Array(JsonSchemaNode.Strings("phrase", "translation"), minItems: 1, maxItems: 2))),
        "question" => JsonSchemaNode.Strings("answer"),
        _ => throw new ArgumentException($"Unknown translation kind {kind}", nameof(kind)),
    };

    /// <summary>The strict JSON schema of a <c>page</c> output: exactly one translation for each of the <paramref name="sentences"/>.</summary>
    public static JsonSchemaNode PageSchema(int sentences) =>
        JsonSchemaNode.Object(("translations", JsonSchemaNode.Array(JsonSchemaNode.String, minItems: sentences, maxItems: sentences)));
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
