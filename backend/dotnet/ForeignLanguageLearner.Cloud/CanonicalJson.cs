using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ForeignLanguageLearner.Cloud;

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
