using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Exams;

/// <summary>Application operations; identity is supplied by the authenticated transport.</summary>
public sealed partial class ExamApplicationService(IExamStore store, TimeProvider clock)
{
    private const int MaxRetries = 8;

    public async Task<ExamCatalog> Catalog(CancellationToken ct = default) => new() { Exams = await store.GetActiveCatalog(ct) };

    public async Task<StudentPackage> StudentPackage(string examId, string? revision, CancellationToken ct = default)
    {
        examId = ValidateIdentity(examId);
        var catalog = await store.GetActiveCatalogEntry(examId, ct) ?? throw new ExamException("EXAM_NOT_FOUND", 404);
        revision ??= catalog.Revision;
        var package = await Revision(examId, revision, ct);
        var downloads = new Dictionary<string, ExamDownload>(StringComparer.Ordinal);
        foreach (var source in package.Paper.Sources.Where(source => source.IsPublic))
            downloads[source.Id] = await store.GetPublicDownload(examId, revision, source.Id, source.MediaType, ct)
                ?? throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
        return new StudentPackage { Exam = StudentProjection.Exam(package.Exam, downloads), Audio = StudentProjection.Audio(package.Audio) };
    }

    public async Task<ExamDownload> PublicDownload(string examId, string revision, string sourceId, CancellationToken ct = default)
    {
        ValidateIdentity(examId);
        if (sourceId is not ("paper" or "audio")) throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
        await RequireActive(examId, ct);
        var package = await Revision(examId, revision, ct);
        var source = package.Paper.Sources.FirstOrDefault(item => item.Id == sourceId) ?? throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
        return await store.GetPublicDownload(examId, revision, sourceId, source.MediaType, ct) ?? throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
    }

    public async Task<ExamAttempt> CreateAttempt(string owner, CreateAttemptRequest request, CancellationToken ct = default)
    {
        Owner(owner);
        if (request.Extra is { Count: > 0 } || !request.AttemptId.IsPresent || !request.ExamId.IsPresent || !request.Revision.IsPresent ||
            !request.Mode.IsPresent || !request.DeviceId.IsPresent) throw new ExamException("INVALID_EXAM_REQUEST");
        var id = NormalizeUuid(String(request.AttemptId));
        var examId = ValidateIdentity(String(request.ExamId));
        var device = ValidateIdentity(String(request.DeviceId));
        var revision = String(request.Revision);
        var mode = String(request.Mode) switch
        {
            "exam" => ExamMode.Exam,
            "training" => ExamMode.Training,
            _ => throw new ExamException("INVALID_EXAM_MODE"),
        };
        await RequireActive(examId, ct);
        var package = await Revision(examId, revision, ct);
        var selected = !request.SectionIds.IsPresent ? package.Paper.InteractiveSectionIds.ToList()
            : request.SectionIds.TryGet(out var sections) ? sections : throw new ExamException("INVALID_EXAM_SECTION_SELECTION");
        var fingerprint = FingerprintOf(new CreationMaterial(examId, revision, mode, selected));
        var created = AttemptTransitions.New(owner, id, device, package.Paper, selected, mode, fingerprint, clock.GetUtcNow());
        if (await store.TryCreateAttempt(owner, created, ct)) return AttemptTransitions.Snapshot(created, clock.GetUtcNow());
        var prior = await ReadAttempt(owner, id, ct);
        if (prior.CreationFingerprint != fingerprint) throw new ExamException("EXAM_ATTEMPT_ID_CONFLICT", 409);
        return await GetAttempt(owner, id, ct);
    }

    public async Task<ExamAttempt> GetAttempt(string owner, string attemptId, CancellationToken ct = default)
    {
        Owner(owner); attemptId = NormalizeUuid(attemptId);
        for (var i = 0; i < MaxRetries; i++)
        {
            var attempt = await ReadAttempt(owner, attemptId, ct);
            var package = await Revision(attempt.ExamId, attempt.Revision, ct);
            var version = attempt.Version;
            var now = clock.GetUtcNow();
            if (!AttemptTransitions.Expire(attempt, package.Paper, now)) return AttemptTransitions.Snapshot(attempt, now);
            if (await store.TryReplaceAttempt(owner, attempt, version, ct)) return AttemptTransitions.Snapshot(attempt, now);
        }
        throw new ExamException("EXAM_ATTEMPT_CONFLICT", 409);
    }

    public async Task<AttemptList> ListAttempts(string owner, CancellationToken ct = default)
    {
        Owner(owner);
        var ids = await store.ListAttemptIds(owner, ct);
        var rows = new List<ExamAttempt>();
        foreach (var id in ids) rows.Add(await GetAttempt(owner, id, ct));
        return new AttemptList(rows);
    }

    public async Task<ExamAttempt> Mutate(string owner, string attemptId, AttemptChangeRequest request, bool submit, CancellationToken ct = default)
    {
        Owner(owner); attemptId = NormalizeUuid(attemptId);
        if (!request.HasOnly(submit) || !request.BaseVersion.IsPresent || !request.ChangeId.IsPresent || !request.DeviceId.IsPresent)
            throw new ExamException("INVALID_EXAM_REQUEST");
        var changeId = NormalizeUuid(String(request.ChangeId));
        var device = ValidateIdentity(String(request.DeviceId));
        if (!request.BaseVersion.TryGet(out var baseVersion) || baseVersion < 1) throw new ExamException("INVALID_ATTEMPT_VERSION");
        if (request.Takeover.IsPresent && !request.Takeover.IsValid) throw new ExamException("INVALID_EXAM_TAKEOVER");
        // The change digest covers the client's exact payload (an open document: retries must match it field for field), so it is
        // computed over the raw JSON, as stored digests were.
        string digest;
        try { digest = Fingerprint(new JsonObject { ["operation"] = submit ? "submit" : "update", ["payload"] = request.Payload.DeepClone() }); }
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
            var package = await Revision(data.ExamId, data.Revision, ct);
            var changed = AttemptTransitions.Change(data, package, request, submit, device, clock.GetUtcNow());
            if (await store.TryCommitChange(owner, changed, data.Version, changeId, digest, ct))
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

    private async Task<ExamAttempt> ReadAttempt(string owner, string id, CancellationToken ct) =>
        await store.GetAttempt(owner, id, ct) ?? throw new ExamException("EXAM_ATTEMPT_NOT_FOUND", 404);

    private static void Owner(string owner)
    {
        if (string.IsNullOrWhiteSpace(owner) || owner.EnumerateRunes().Count() > 256) throw new ExamException("UNAUTHORIZED", 401);
    }
    private static string String(JsonField<string> field) => field.TryGet(out var value) ? value : throw new ExamException("INVALID_EXAM_REQUEST");
    private static string ValidateIdentity(string value) => Regex.IsMatch(value, "^[A-Za-z0-9][A-Za-z0-9._:-]{0,159}\\z", RegexOptions.CultureInvariant) ? value : throw new ExamException("INVALID_EXAM_ID");
    private static string NormalizeUuid(string value) => Guid.TryParse(value, out var guid) ? guid.ToString("D") : throw new ExamException("INVALID_EXAM_UUID");

    /// <summary>What identifies an attempt's creation request; its fingerprint is stored as <c>creation_fingerprint</c>.</summary>
    private sealed record CreationMaterial(
        [property: JsonPropertyName("exam_id")] string ExamId,
        [property: JsonPropertyName("revision")] string Revision,
        [property: JsonPropertyName("mode")] ExamMode Mode,
        [property: JsonPropertyName("section_ids")] IReadOnlyList<string> SectionIds);

    /// <summary>
    /// SHA-256 of the canonical JSON (keys sorted by code point, minimal escaping) of a document. Used for package revisions,
    /// contract and request hashes and idempotency digests, so it operates on the exact open document being hashed.
    /// </summary>
    public static string Fingerprint(JsonNode value) =>
        Convert.ToHexStringLower(SHA256.HashData(new UTF8Encoding(false, true).GetBytes(Canonical(value))));

    /// <summary>The fingerprint of a typed document: of the canonical form of its JSON.</summary>
    public static string FingerprintOf<T>(T document) => Fingerprint(JsonSerializer.SerializeToNode(document, ExamJson.Options)!);

    /// <summary>The canonical JSON of a typed document.</summary>
    public static string CanonicalOf<T>(T document) => Canonical(JsonSerializer.SerializeToNode(document, ExamJson.Options)!);

    public static string Canonical(JsonElement value) => Canonical(JsonSerializer.SerializeToNode(value, ExamJson.Options)!);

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
