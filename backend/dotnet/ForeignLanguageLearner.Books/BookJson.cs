using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Books;

/// <summary>Serializer settings for book documents: the book API, queue messages, worker logs and the book tables.</summary>
internal static class BookJson
{
    /// <summary>HTTP bodies, queue messages and log lines: default escaping, explicit nulls kept.</summary>
    public static readonly JsonSerializerOptions Wire = new();

    /// <summary>DynamoDB records: absent optional attributes are not written.</summary>
    public static readonly JsonSerializerOptions Storage = new() { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

    /// <summary>Request bodies whose field set is the contract: every field present, no others, no duplicates.</summary>
    public static readonly JsonSerializerOptions Exact = new()
    {
        AllowDuplicateProperties = false, UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
    };

    public static string Serialize<T>(T value) => JsonSerializer.Serialize(value, Wire);

    /// <summary>Wire name of an enum member, as stored and returned.</summary>
    public static string Name<T>(T value) where T : struct, Enum => JsonSerializer.Serialize(value).Trim('"');
}
