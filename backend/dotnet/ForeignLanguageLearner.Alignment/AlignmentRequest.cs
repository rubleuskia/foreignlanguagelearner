using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Alignment;

internal sealed class AlignmentError(string code, string message, int status = 400, int? retry = null) : CloudException(code, status)
{
    public string Explanation { get; } = message;
    public int? RetryAfter { get; } = retry;
}

internal static partial class AlignmentRequest
{
    public const int PartSize = 16 * 1024 * 1024;
    public const int UploadLifetime = 86400;
    public const int RecordLifetime = 604800;
    public const int SignedLifetime = 900;

    public static string Capability(string? auth)
    {
        if (auth?.StartsWith("Bearer ", StringComparison.Ordinal) == true)
        {
            var value = auth[7..];
            if (value.Length == 43 && Base64Url().IsMatch(value))
            {
                var bytes = Convert.FromBase64String(value.Replace('-', '+').Replace('_', '/') + "=");
                var canonical = Convert.ToBase64String(bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_');
                if (value == canonical) return Convert.ToHexStringLower(SHA256.HashData(bytes));
            }
        }
        throw new AlignmentError("UNAUTHORIZED", "A valid job capability is required.", 401);
    }

    public static bool Matches(string first, string second) =>
        CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(first), Encoding.UTF8.GetBytes(second));

    public static string Idempotency(string? input)
    {
        if (!Guid.TryParse(input, out var guid)) throw Invalid("Idempotency-Key must be a UUID.");
        if (!string.Equals(guid.ToString("D"), input, StringComparison.OrdinalIgnoreCase)) throw Invalid("Idempotency-Key must use canonical UUID form.");
        return guid.ToString("D");
    }

    // The request parsers below are the deserialization boundary of the HTTP API. They validate the raw body by hand instead of
    // through JsonSerializer because the exact error messages (missing/unknown field lists, per-field messages) are part of the
    // public error contract, and return typed requests; nothing untyped is passed on.

    public static AlignmentCreateRequest Create(JsonElement source, bool pilot)
    {
        if (source.ValueKind != JsonValueKind.Object) throw Invalid("Request body must be a JSON object.");
        RequireFields(source, ["language", "profile_id", "allow_untimed_words", "audio", "text"], "request");
        var language = source.Text("language");
        if (pilot ? language != "pl" : language is not ("en" or "fr" or "es" or "de" or "it" or "pl"))
            throw Invalid(pilot ? "This audio pilot supports Polish only." : "Unsupported language.");
        if (source.Text("profile_id") != "base-guided-v1") throw Invalid("Unsupported alignment profile.");
        if (source.Child("allow_untimed_words").ValueKind is not (JsonValueKind.True or JsonValueKind.False))
            throw Invalid("allow_untimed_words must be a boolean.");
        var audio = source.Child("audio");
        var text = source.Child("text");
        var audioSize = Size(audio, "audio", ["extension", "size_bytes", "sha256"]);
        var textSize = Size(text, "text", ["size_bytes", "sha256"]);
        if (audio.Text("extension") is not ("mp3" or "m4a" or "wav")) throw Invalid("Unsupported audio extension.");
        if (audioSize > 1_000_000_000 || textSize > 10_000_000)
            throw new AlignmentError("INPUT_TOO_LARGE", "Declared input exceeds the public-test limit.", 413);
        return new AlignmentCreateRequest
        {
            Language = language!, ProfileId = source.Text("profile_id")!, AllowUntimedWords = source.Child("allow_untimed_words").GetBoolean(),
            Audio = new DeclaredAudio { Extension = audio.Text("extension")!, SizeBytes = audioSize, Sha256 = audio.Text("sha256")! },
            Text = new DeclaredText { SizeBytes = textSize, Sha256 = text.Text("sha256")! },
        };
    }

    public static UploadUrlsRequest PresignParts(JsonElement body, int count)
    {
        if (body.ValueKind != JsonValueKind.Object) throw Invalid("Request body must be a JSON object.");
        if (!body.TryGetProperty("part_numbers", out var parts) || body.EnumerateObject().Any(field => field.Name is not ("part_numbers" or "include_text")))
            throw Invalid("Expected part_numbers and optional include_text only.");
        if (parts.ValueKind != JsonValueKind.Array || parts.GetArrayLength() is < 1 or > 20)
            throw Invalid("part_numbers must contain 1 to 20 values.");
        var values = new List<int>();
        foreach (var part in parts.EnumerateArray())
        {
            if (part.ValueKind != JsonValueKind.Number || !part.TryGetInt32(out var value) || value < 1 || value > count)
                throw Invalid("Part number is outside the declared audio size.");
            values.Add(value);
        }
        if (values.Distinct().Count() != values.Count) throw Invalid("part_numbers must be unique.");
        var include = body.Child("include_text").ValueKind;
        if (include is not (JsonValueKind.Undefined or JsonValueKind.True or JsonValueKind.False))
            throw Invalid("include_text must be a boolean.");
        return new UploadUrlsRequest(values.ToArray(), include == JsonValueKind.True);
    }

    public static SubmittedPart[] CompletedParts(JsonElement body, int count)
    {
        if (body.ValueKind != JsonValueKind.Object || body.EnumerateObject().Count() != 1 || body.Child("parts").ValueKind != JsonValueKind.Array)
            throw Invalid("Expected a parts array.");
        var parts = body.Child("parts").EnumerateArray().ToArray();
        if (parts.Length != count) throw Invalid("Every declared audio part is required.");
        return parts.Select((item, index) =>
        {
            if (item.ValueKind != JsonValueKind.Object || item.EnumerateObject().Count() != 2 || !item.TryGetProperty("part_number", out _) || !item.TryGetProperty("etag", out _))
                throw Invalid("Each part requires part_number and etag.");
            if (item.Integer("part_number") != index + 1 || item.Text("etag")?.Trim() is not { Length: > 0 } etag)
                throw Invalid("Parts must be sorted, complete, and have an ETag.");
            return new SubmittedPart(index + 1, etag);
        }).ToArray();
    }

    public static int Parts(long bytes) => (int)((bytes + PartSize - 1) / PartSize);
    public static long ExpectedPart(long bytes, int number)
    {
        var count = Parts(bytes);
        if (number < 1 || number > count) throw Invalid("Part number is outside the declared audio size.");
        return number == count ? bytes - (long)PartSize * (count - 1) : PartSize;
    }

    public static string Day(long seconds) => DateTimeOffset.FromUnixTimeSeconds(seconds).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
    public static int UntilTomorrow(long seconds) => (int)(86400 - seconds % 86400);
    public static string? Iso(long? seconds) => seconds is { } time
        ? DateTimeOffset.FromUnixTimeSeconds(time).ToString("yyyy-MM-ddTHH:mm:ss'Z'", CultureInfo.InvariantCulture) : null;
    public static AlignmentError Invalid(string message) => new("INVALID_PARAMETER", message);
    public static AlignmentError Gone(string message) => new("RESOURCE_EXPIRED", message, 410);
    public static AlignmentError NotFound() => new("NOT_FOUND", "Alignment job was not found.", 404);
    public static AlignmentError Conflict(string code, string message) => new(code, message, 409);

    private static long Size(JsonElement value, string name, string[] fields)
    {
        if (value.ValueKind != JsonValueKind.Object) throw Invalid($"{name} must be an object.");
        RequireFields(value, fields, name);
        if (value.Integer("size_bytes") is not { } length || length <= 0) throw Invalid($"{name}.size_bytes must be a positive integer.");
        if (value.Text("sha256") is not { } sha || !Digest().IsMatch(sha)) throw Invalid($"{name}.sha256 must be 64 lowercase hex characters.");
        return length;
    }

    private static void RequireFields(JsonElement source, string[] fields, string label)
    {
        var actual = source.EnumerateObject().Select(property => property.Name).ToArray();
        var missing = fields.Except(actual, StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray();
        var unknown = actual.Except(fields, StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray();
        if (missing.Length == 0 && unknown.Length == 0 && actual.Length == fields.Length) return;
        var details = new List<string>();
        if (missing.Length > 0) details.Add("missing " + string.Join(", ", missing));
        if (unknown.Length > 0) details.Add("unknown " + string.Join(", ", unknown));
        if (details.Count == 0) details.Add("duplicate fields");
        throw Invalid($"Invalid {label}: {string.Join("; ", details)}.");
    }

    [GeneratedRegex(@"\A[a-zA-Z0-9_-]+\z")]
    private static partial Regex Base64Url();
    [GeneratedRegex(@"\A[0-9a-f]{64}\z")]
    private static partial Regex Digest();
}
