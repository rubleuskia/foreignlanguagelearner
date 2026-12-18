using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams;

// Test-only adapter; never registered by a deployable application.
internal sealed class MemoryExamStore(JsonObject exam, JsonObject? audio) : IExamStore
{
    private readonly Dictionary<string, JsonObject> attempts = new();
    private readonly Dictionary<string, string> changes = new();
    private static string Key(string owner, string id) => owner + "#" + id;
    private static JsonObject Clone(JsonObject value) => (JsonObject)value.DeepClone();
    public Task<JsonObject?> GetActiveCatalogEntry(string examId, CancellationToken ct) => Task.FromResult<JsonObject?>(examId == exam["id"]!.GetValue<string>() ? new JsonObject { ["id"] = examId, ["revision"] = exam["revision"]!.DeepClone() } : null);
    public async Task<IReadOnlyList<JsonObject>> GetActiveCatalog(CancellationToken ct) => [await GetActiveCatalogEntry(exam["id"]!.GetValue<string>(), ct) ?? throw new InvalidOperationException()];
    public Task<ExamRevision?> GetRevision(string examId, string revision, CancellationToken ct) => Task.FromResult<ExamRevision?>(examId == exam["id"]!.GetValue<string>() && revision == exam["revision"]!.GetValue<string>() ? new(Clone(exam), audio is null ? null : Clone(audio)) : null);
    public Task<JsonObject?> GetPublicDownload(string examId, string revision, string sourceId, string mediaType, CancellationToken ct) => Task.FromResult<JsonObject?>(new JsonObject { ["download_url"] = "https://example.test/temporary" });
    public Task<JsonObject?> GetAttempt(string owner, string attemptId, CancellationToken ct) => Task.FromResult(attempts.TryGetValue(Key(owner, attemptId), out var value) ? Clone(value) : null);
    public Task<IReadOnlyList<string>> ListAttemptIds(string owner, CancellationToken ct) => Task.FromResult<IReadOnlyList<string>>(attempts.Where(x => x.Key.StartsWith(owner + "#", StringComparison.Ordinal)).Select(x => x.Value["id"]!.GetValue<string>()).ToArray());
    public Task<string?> GetChangeDigest(string owner, string attemptId, string changeId, CancellationToken ct) => Task.FromResult(changes.GetValueOrDefault(Key(owner, attemptId) + "#" + changeId));
    public Task<bool> TryCreateAttempt(string owner, JsonObject attempt, CancellationToken ct)
    {
        var key = Key(owner, attempt["id"]!.GetValue<string>());
        return Task.FromResult(attempts.TryAdd(key, Clone(attempt)));
    }
    public Task<bool> TryReplaceAttempt(string owner, JsonObject attempt, int expectedVersion, CancellationToken ct)
    {
        var key = Key(owner, attempt["id"]!.GetValue<string>());
        if (!attempts.TryGetValue(key, out var current) || current["version"]!.GetValue<int>() != expectedVersion) return Task.FromResult(false);
        attempts[key] = Clone(attempt);
        return Task.FromResult(true);
    }
    public Task<bool> TryCommitChange(string owner, JsonObject attempt, int expectedVersion, string changeId, string digest, CancellationToken ct)
    {
        var key = Key(owner, attempt["id"]!.GetValue<string>());
        var change = key + "#" + changeId;
        if (changes.ContainsKey(change) || !attempts.TryGetValue(key, out var current) || current["version"]!.GetValue<int>() != expectedVersion) return Task.FromResult(false);
        attempts[key] = Clone(attempt);
        changes.Add(change, digest);
        return Task.FromResult(true);
    }
}

internal sealed class TestClock(DateTimeOffset now) : TimeProvider
{
    public DateTimeOffset Now { get; set; } = now;
    public override DateTimeOffset GetUtcNow() => Now;
}
