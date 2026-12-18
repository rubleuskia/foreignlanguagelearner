using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ForeignLanguageLearner.Cloud;

public class CloudException(string code, int status = 400) : Exception(code)
{
    public string Code { get; } = code;
    public int Status { get; } = status;
}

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
    public string? Route => gatewayEvent.Text("routeKey");
    public string? RequestId => gatewayEvent.Child("requestContext").Text("requestId");
    public JsonElement Claims => gatewayEvent.Child("requestContext").Child("authorizer").Child("jwt").Child("claims");
    public string? Path(string field) => gatewayEvent.Child("pathParameters").Text(field);
    public string? Query(string field) => gatewayEvent.Child("queryStringParameters").Text(field);

    public string? Header(string name)
    {
        var headers = gatewayEvent.Child("headers");
        if (headers.ValueKind != JsonValueKind.Object) return null;
        foreach (var header in headers.EnumerateObject())
            if (string.Equals(header.Name, name, StringComparison.OrdinalIgnoreCase) && header.Value.ValueKind == JsonValueKind.String)
                return header.Value.GetString();
        return null;
    }

    public JsonElement Body(int maximumBytes, string empty = "")
    {
        try
        {
            var raw = gatewayEvent.Text("body");
            if (string.IsNullOrEmpty(raw)) raw = empty;
            if (gatewayEvent.Child("isBase64Encoded").ValueKind == JsonValueKind.True)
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
