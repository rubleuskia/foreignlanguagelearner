using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Exams;

/// <summary>Application operations; identity is supplied by the authenticated transport.</summary>
public sealed partial class ExamApplicationService(IExamStore store, TimeProvider clock)
{
    private const int MaxRetries = 8;

    public async Task<JsonObject> Catalog(CancellationToken ct = default)
    {
        var rows = await store.GetActiveCatalog(ct);
        return new JsonObject { ["schema_version"] = "1.1", ["exams"] = new JsonArray(rows.Select(row => row.DeepClone()).ToArray()) };
    }

    public async Task<JsonObject> StudentPackage(string examId, string? revision, CancellationToken ct = default)
    {
        examId = ValidateIdentity(examId);
        var catalog = await store.GetActiveCatalogEntry(examId, ct) ?? throw new ExamException("EXAM_NOT_FOUND", 404);
        revision ??= String(catalog, "revision");
        var package = await Revision(examId, revision, ct);
        var projected = StudentProjection.Exam(package.Exam);
        foreach (var source in ((JsonArray)projected["sources"]!).OfType<JsonObject>())
        {
            var download = await store.GetPublicDownload(examId, revision, String(source, "id"), String(source, "media_type"), ct)
                ?? throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
            source.Remove("download_path");
            foreach (var pair in download) source[pair.Key] = pair.Value?.DeepClone();
        }
        return new JsonObject { ["schema_version"] = "1.1", ["exam"] = projected, ["audio"] = StudentProjection.Audio(package.Audio) };
    }

    public async Task<JsonObject> PublicDownload(string examId, string revision, string sourceId, CancellationToken ct = default)
    {
        ValidateIdentity(examId);
        if (sourceId is not ("paper" or "audio")) throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
        await RequireActive(examId, ct);
        var package = await Revision(examId, revision, ct);
        var source = ((JsonArray)package.Exam["sources"]!).OfType<JsonObject>().FirstOrDefault(item => item["id"]?.GetValue<string>() == sourceId)
            ?? throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
        return await store.GetPublicDownload(examId, revision, sourceId, String(source, "media_type"), ct) ?? throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
    }

    public async Task<JsonObject> CreateAttempt(string owner, JsonObject payload, CancellationToken ct = default)
    {
        Owner(owner);
        Fields(payload, ["attempt_id", "exam_id", "revision", "mode", "device_id", "section_ids"], ["attempt_id", "exam_id", "revision", "mode", "device_id"]);
        var id = Uuid(payload, "attempt_id");
        var examId = Identity(payload, "exam_id");
        var device = Identity(payload, "device_id");
        var revision = String(payload, "revision");
        var mode = String(payload, "mode");
        if (mode is not ("exam" or "training")) throw new ExamException("INVALID_EXAM_MODE");
        await RequireActive(examId, ct);
        var package = await Revision(examId, revision, ct);
        var selected = payload["section_ids"] is null && !payload.ContainsKey("section_ids")
            ? StringArray((JsonArray)package.Exam["interactive_section_ids"]!)
            : payload["section_ids"] is JsonArray array ? StringArray(array) : throw new ExamException("INVALID_EXAM_SECTION_SELECTION");
        var fingerprint = Fingerprint(new JsonObject { ["exam_id"] = examId, ["revision"] = revision, ["mode"] = mode, ["section_ids"] = new JsonArray(selected.Select(s => (JsonNode?)JsonValue.Create(s)).ToArray()) });
        var created = AttemptTransitions.New(owner, id, device, package.Exam, selected, mode, fingerprint, clock.GetUtcNow());
        if (await store.TryCreateAttempt(owner, created, ct)) return AttemptTransitions.Snapshot(created, clock.GetUtcNow());
        var prior = await ReadAttempt(owner, id, ct);
        if (String(prior, "creation_fingerprint") != fingerprint) throw new ExamException("EXAM_ATTEMPT_ID_CONFLICT", 409);
        return await GetAttempt(owner, id, ct);
    }

    public async Task<JsonObject> GetAttempt(string owner, string attemptId, CancellationToken ct = default)
    {
        Owner(owner); attemptId = NormalizeUuid(attemptId);
        for (var i = 0; i < MaxRetries; i++)
        {
            var attempt = await ReadAttempt(owner, attemptId, ct);
            var package = await Revision(String(attempt, "exam_id"), String(attempt, "revision"), ct);
            var version = attempt["version"]!.GetValue<int>();
            var now = clock.GetUtcNow();
            if (!AttemptTransitions.Expire(attempt, package.Exam, now)) return AttemptTransitions.Snapshot(attempt, now);
            if (await store.TryReplaceAttempt(owner, attempt, version, ct)) return AttemptTransitions.Snapshot(attempt, now);
        }
        throw new ExamException("EXAM_ATTEMPT_CONFLICT", 409);
    }

    public async Task<JsonObject> ListAttempts(string owner, CancellationToken ct = default)
    {
        Owner(owner);
        var ids = await store.ListAttemptIds(owner, ct);
        var rows = new JsonArray();
        foreach (var id in ids) rows.Add(await GetAttempt(owner, id, ct));
        return new JsonObject { ["attempts"] = rows };
    }

    public async Task<JsonObject> Mutate(string owner, string attemptId, JsonObject payload, bool submit, CancellationToken ct = default)
    {
        Owner(owner); attemptId = NormalizeUuid(attemptId);
        Fields(payload, submit ? ["base_version", "change_id", "device_id", "section_id", "takeover"] : ["base_version", "change_id", "device_id", "responses", "progress", "state", "takeover"], ["base_version", "change_id", "device_id"]);
        var changeId = Uuid(payload, "change_id");
        var device = Identity(payload, "device_id");
        if (payload["base_version"] is not JsonValue v || !v.TryGetValue<int>(out var baseVersion) || baseVersion < 1)
            throw new ExamException("INVALID_ATTEMPT_VERSION");
        if (payload.ContainsKey("takeover") && (payload["takeover"] is not JsonValue takeover || !takeover.TryGetValue<bool>(out _)))
            throw new ExamException("INVALID_EXAM_TAKEOVER");
        string digest;
        try { digest = Fingerprint(new JsonObject { ["operation"] = submit ? "submit" : "update", ["payload"] = payload.DeepClone() }); }
        catch (EncoderFallbackException) { throw new ExamException("INVALID_EXAM_REQUEST"); }
        for (var i = 0; i < MaxRetries; i++)
        {
            // Persist expired deadlines before even a stale/invalid mutation is rejected.
            await GetAttempt(owner, attemptId, ct);
            var data = await ReadAttempt(owner, attemptId, ct);
            var prior = await store.GetChangeDigest(owner, attemptId, changeId, ct);
            if (prior is not null)
            {
                if (prior != digest) throw new ExamException("EXAM_CHANGE_ID_CONFLICT", 409);
                return await GetAttempt(owner, attemptId, ct);
            }
            var package = await Revision(String(data, "exam_id"), String(data, "revision"), ct);
            var changed = AttemptTransitions.Change(data, package.Exam, package.Audio, payload, submit, device, clock.GetUtcNow());
            if (await store.TryCommitChange(owner, changed, data["version"]!.GetValue<int>(), changeId, digest, ct))
                return AttemptTransitions.Snapshot(changed, clock.GetUtcNow());
        }
        throw new ExamException("EXAM_ATTEMPT_CONFLICT", 409);
    }

    private async Task RequireActive(string id, CancellationToken ct)
    {
        var entry = await store.GetActiveCatalogEntry(id, ct);
        if (entry is null) throw new ExamException("EXAM_NOT_FOUND", 404);
    }

    private async Task<ExamRevision> Revision(string id, string revision, CancellationToken ct)
    {
        if (!Regex.IsMatch(revision, "^[a-f0-9]{64}\\z", RegexOptions.CultureInvariant)) throw new ExamException("INVALID_EXAM_REVISION");
        return await store.GetRevision(id, revision, ct) ?? throw new ExamException("EXAM_NOT_FOUND", 404);
    }

    private async Task<JsonObject> ReadAttempt(string owner, string id, CancellationToken ct) =>
        await store.GetAttempt(owner, id, ct) ?? throw new ExamException("EXAM_ATTEMPT_NOT_FOUND", 404);

    private static void Fields(JsonObject value, string[] allowed, string[] required)
    {
        if (value.Any(entry => !allowed.Contains(entry.Key, StringComparer.Ordinal)) || required.Any(key => !value.ContainsKey(key))) throw new ExamException("INVALID_EXAM_REQUEST");
    }
    private static void Owner(string owner)
    {
        if (string.IsNullOrWhiteSpace(owner) || owner.EnumerateRunes().Count() > 256) throw new ExamException("UNAUTHORIZED", 401);
    }
    private static string String(JsonObject obj, string key) => obj[key] is JsonValue value && value.TryGetValue<string>(out var result) ? result : throw new ExamException("INVALID_EXAM_REQUEST");
    private static string Identity(JsonObject obj, string key)
    {
        return ValidateIdentity(String(obj, key));
    }
    private static string ValidateIdentity(string value) => Regex.IsMatch(value, "^[A-Za-z0-9][A-Za-z0-9._:-]{0,159}\\z", RegexOptions.CultureInvariant) ? value : throw new ExamException("INVALID_EXAM_ID");
    private static string Uuid(JsonObject obj, string key) => NormalizeUuid(String(obj, key));
    private static string NormalizeUuid(string value) => Guid.TryParse(value, out var guid) ? guid.ToString("D") : throw new ExamException("INVALID_EXAM_UUID");
    private static string[] StringArray(JsonArray values) => values.Select(v => v is JsonValue j && j.TryGetValue<string>(out var s) ? s : throw new ExamException("INVALID_EXAM_SECTION_SELECTION")).ToArray();

    public static string Fingerprint(JsonNode value) =>
        Convert.ToHexStringLower(SHA256.HashData(new UTF8Encoding(false, true).GetBytes(Canonical(value))));

    public static string Canonical(JsonNode value)
    {
        var json = new StringBuilder();
        WriteCanonical(value, json);
        return json.ToString();
    }

    private static void WriteCanonical(JsonNode? value, StringBuilder output)
    {
        if (value is null) { output.Append("null"); return; }
        if (value is JsonObject obj)
        {
            output.Append('{');
            var first = true;
            foreach (var pair in obj.OrderBy(pair => pair.Key, UnicodeCodePointComparer.Instance))
            {
                if (!first) output.Append(',');
                first = false;
                WriteString(pair.Key, output);
                output.Append(':');
                WriteCanonical(pair.Value, output);
            }
            output.Append('}');
        }
        else if (value is JsonArray array)
        {
            output.Append('[');
            for (var i = 0; i < array.Count; i++)
            {
                if (i != 0) output.Append(',');
                WriteCanonical(array[i], output);
            }
            output.Append(']');
        }
        else if (value.GetValueKind() == JsonValueKind.String) WriteString(value.GetValue<string>(), output);
        else output.Append(value.ToJsonString());
    }

    private static void WriteString(string value, StringBuilder output)
    {
        output.Append('"');
        foreach (var c in value)
            switch (c)
            {
                case '"': output.Append("\\\""); break;
                case '\\': output.Append("\\\\"); break;
                case '\b': output.Append("\\b"); break;
                case '\f': output.Append("\\f"); break;
                case '\n': output.Append("\\n"); break;
                case '\r': output.Append("\\r"); break;
                case '\t': output.Append("\\t"); break;
                default:
                    if (c < 32) output.Append("\\u").Append(((int)c).ToString("x4"));
                    else output.Append(c);
                    break;
            }
        output.Append('"');
    }

    private sealed class UnicodeCodePointComparer : IComparer<string>
    {
        public static readonly UnicodeCodePointComparer Instance = new();
        public int Compare(string? a, string? b)
        {
            if (ReferenceEquals(a, b)) return 0;
            if (a is null) return -1;
            if (b is null) return 1;
            using var left = a.EnumerateRunes().GetEnumerator();
            using var right = b.EnumerateRunes().GetEnumerator();
            while (true)
            {
                var hasLeft = left.MoveNext();
                var hasRight = right.MoveNext();
                if (!hasLeft || !hasRight) return hasLeft.CompareTo(hasRight);
                var comparison = left.Current.Value.CompareTo(right.Current.Value);
                if (comparison != 0) return comparison;
            }
        }
    }
}
