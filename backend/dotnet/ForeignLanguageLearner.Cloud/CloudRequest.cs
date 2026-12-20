using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Cloud;

public class CloudException(string code, int status = 400) : Exception(code)
{
    public string Code { get; } = code;
    public int Status { get; } = status;
}

/// <summary>
/// Field-by-field access to a raw JSON document, for validation whose exact error codes are a public contract (request bodies, the
/// operator policy, model output). Read any other JSON into a typed model, using the loose converters of
/// <see cref="LooseStringConverter"/> and its siblings where the former accessors' tolerance of wrong JSON types matters.
/// </summary>
public static class CloudJson
{
    public static JsonElement Child(this JsonElement value, string name) =>
        value.ValueKind == JsonValueKind.Object && value.TryGetProperty(name, out var result) ? result : default;

    public static string? Text(this JsonElement value, string name) =>
        value.Child(name) is { ValueKind: JsonValueKind.String } text ? text.GetString() : null;

    public static long? Integer(this JsonElement value, string name) =>
        value.Child(name) is { ValueKind: JsonValueKind.Number } number && number.TryGetInt64(out var result) ? result : null;

    public static IEnumerable<JsonElement> Array(this JsonElement value, string name) =>
        value.Child(name) is { ValueKind: JsonValueKind.Array } array ? array.EnumerateArray() : [];

    /// <summary>Deserializes a JSON document whose root must be an object; a well-formed document with another root reads as
    /// <c>null</c>. Malformed JSON throws <see cref="JsonException"/>.</summary>
    public static T? ReadObject<T>(ReadOnlySpan<byte> json, JsonSerializerOptions? options = null) where T : class
    {
        var reader = new Utf8JsonReader(json);
        if (!reader.Read()) throw new JsonException("Empty JSON document");
        T? value = null;
        if (reader.TokenType == JsonTokenType.StartObject) value = JsonSerializer.Deserialize<T>(ref reader, options ?? CloudJsonOptions.Wire);
        else reader.Skip();
        // Reject trailing content, as parsing the whole document does.
        if (reader.Read()) throw new JsonException("Unexpected content after the JSON document");
        return value;
    }

    public static Guid UrlUuid(string name)
    {
        var ns = new Guid("6ba7b811-9dad-11d1-80b4-00c04fd430c8");
        var hash = SHA1.HashData([.. ns.ToByteArray(bigEndian: true), .. Encoding.UTF8.GetBytes(name)]);
        hash[6] = (byte)((hash[6] & 0x0F) | 0x50);
        hash[8] = (byte)((hash[8] & 0x3F) | 0x80);
        return new Guid(hash.AsSpan(0, 16), bigEndian: true);
    }
}

public sealed class CloudRequest(JsonElement gatewayEvent)
{
    private static readonly UTF8Encoding StrictUtf8 = new(false, true);
    private ApiGatewayEvent? parsed;

    /// <summary>The event, deserialized once on first use.</summary>
    private ApiGatewayEvent Event => parsed ??= gatewayEvent.ValueKind == JsonValueKind.Object
        ? gatewayEvent.Deserialize<ApiGatewayEvent>(CloudJsonOptions.Wire) ?? new ApiGatewayEvent() : new ApiGatewayEvent();

    public string? Route => Event.RouteKey;
    public string? RequestId => Event.RequestContext?.RequestId;

    /// <summary>The JWT authorizer claims read by the services.</summary>
    public GatewayJwtClaims? JwtClaims => Event.RequestContext?.Authorizer?.Jwt?.Claims;

    public string? Method => Event.RequestContext?.Http?.Method;
    public string? RawPath => Event.RequestContext?.Http?.Path;
    public string? Path(string field) => Event.PathParameters.Lookup(field);
    public string? Query(string field) => Event.QueryStringParameters.Lookup(field);

    public string? Header(string name)
    {
        foreach (var (header, value) in Event.Headers ?? [])
            if (string.Equals(header, name, StringComparison.OrdinalIgnoreCase) && value is not null) return value;
        return null;
    }

    /// <summary>The JSON request body, bounded to <paramref name="maximumBytes"/>. It is returned as a document because each route
    /// validates its own body with route-specific error codes, and exam routes pass open-shaped bodies to the exam contracts.</summary>
    public JsonElement Body(int maximumBytes, string empty = "")
    {
        try
        {
            var raw = Event.Body;
            if (string.IsNullOrEmpty(raw)) raw = empty;
            if (Event.IsBase64Encoded.Kind == JsonValueKind.True)
            {
                // Bound encoded data before decoding and reject whitespace accepted by Convert.
                if (raw.Length > ((maximumBytes + 2L) / 3) * 4) throw new CloudException("BODY_TOO_LARGE", 413);
                if (raw.Any(char.IsWhiteSpace)) throw new FormatException();
                raw = StrictUtf8.GetString(Convert.FromBase64String(raw));
            }
            if (StrictUtf8.GetByteCount(raw) > maximumBytes) throw new CloudException("BODY_TOO_LARGE", 413);
            using var json = JsonDocument.Parse(raw);
            return json.RootElement.Clone();
        }
        catch (Exception error) when (error is JsonException or FormatException or DecoderFallbackException or EncoderFallbackException)
        {
            throw new CloudException("INVALID_JSON");
        }
    }

    public string SingleStringField(string field, int maximumBytes, int maximumCharacters)
    {
        var body = Body(maximumBytes);
        if (body.ValueKind != JsonValueKind.Object || body.EnumerateObject().Count() != 1 ||
            body.Text(field) is not { Length: > 0 } text || text.EnumerateRunes().Count() > maximumCharacters)
            throw new CloudException("INVALID_REQUEST");
        return text;
    }
}

/// <summary>API Gateway HTTP API (payload 2.0) request event: the fields the services read.</summary>
internal sealed record ApiGatewayEvent
{
    [JsonPropertyName("routeKey"), JsonConverter(typeof(LooseStringConverter))] public string? RouteKey { get; init; }
    [JsonPropertyName("requestContext"), JsonConverter(typeof(LooseObjectConverter<ApiGatewayContext>))] public ApiGatewayContext? RequestContext { get; init; }
    [JsonPropertyName("pathParameters"), JsonConverter(typeof(LooseStringPairsConverter))] public IReadOnlyList<KeyValuePair<string, string?>>? PathParameters { get; init; }
    [JsonPropertyName("queryStringParameters"), JsonConverter(typeof(LooseStringPairsConverter))] public IReadOnlyList<KeyValuePair<string, string?>>? QueryStringParameters { get; init; }
    /// <summary>Headers in document order; names are matched case-insensitively.</summary>
    [JsonPropertyName("headers"), JsonConverter(typeof(LooseStringPairsConverter))] public IReadOnlyList<KeyValuePair<string, string?>>? Headers { get; init; }
    [JsonPropertyName("body"), JsonConverter(typeof(LooseStringConverter))] public string? Body { get; init; }
    [JsonPropertyName("isBase64Encoded")] public JsonScalar IsBase64Encoded { get; init; }
}

internal sealed record ApiGatewayContext
{
    [JsonPropertyName("requestId"), JsonConverter(typeof(LooseStringConverter))] public string? RequestId { get; init; }
    [JsonPropertyName("http"), JsonConverter(typeof(LooseObjectConverter<ApiGatewayHttp>))] public ApiGatewayHttp? Http { get; init; }
    [JsonPropertyName("authorizer"), JsonConverter(typeof(LooseObjectConverter<ApiGatewayAuthorizer>))] public ApiGatewayAuthorizer? Authorizer { get; init; }
}

internal sealed record ApiGatewayHttp
{
    [JsonPropertyName("method"), JsonConverter(typeof(LooseStringConverter))] public string? Method { get; init; }
    [JsonPropertyName("path"), JsonConverter(typeof(LooseStringConverter))] public string? Path { get; init; }
}

internal sealed record ApiGatewayAuthorizer
{
    [JsonPropertyName("jwt"), JsonConverter(typeof(LooseObjectConverter<ApiGatewayJwt>))] public ApiGatewayJwt? Jwt { get; init; }
}

internal sealed record ApiGatewayJwt
{
    [JsonPropertyName("claims"), JsonConverter(typeof(LooseObjectConverter<GatewayJwtClaims>))] public GatewayJwtClaims? Claims { get; init; }
}

/// <summary>Cognito access token claims passed by the API Gateway JWT authorizer.</summary>
public sealed record GatewayJwtClaims
{
    [JsonPropertyName("sub"), JsonConverter(typeof(LooseStringConverter))] public string? Subject { get; init; }
    [JsonPropertyName("iss"), JsonConverter(typeof(LooseStringConverter))] public string? Issuer { get; init; }
    [JsonPropertyName("client_id"), JsonConverter(typeof(LooseStringConverter))] public string? ClientId { get; init; }
    [JsonPropertyName("token_use"), JsonConverter(typeof(LooseStringConverter))] public string? TokenUse { get; init; }
    /// <summary>Space-separated scopes.</summary>
    [JsonPropertyName("scope"), JsonConverter(typeof(LooseStringConverter))] public string? Scope { get; init; }
    /// <summary>Cognito groups of the user when the token was issued.</summary>
    [JsonPropertyName("cognito:groups"), JsonConverter(typeof(GatewayListClaimConverter))] public IReadOnlyList<string> Groups { get; init; } = [];
    /// <summary>Authentication time in Unix seconds; the authorizer passes claims as strings.</summary>
    [JsonPropertyName("auth_time")] public JsonScalar AuthTime { get; init; }
}
