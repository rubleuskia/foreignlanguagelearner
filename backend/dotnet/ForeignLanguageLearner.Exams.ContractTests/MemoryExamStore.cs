using ForeignLanguageLearner.Exams;
using System.Text.Json.Nodes;

// Test-only adapter; never registered by a deployable application.
internal sealed class MemoryExamStore(JsonObject exam, JsonObject? audio) : IExamStore
{
    private readonly Dictionary<string, ExamAttempt> attempts = new();
    private readonly Dictionary<string, string> changes = new();
    private readonly ExamRevision revision = new(exam, audio);
    private static string Key(string owner, string id) => owner + "#" + id;
    public Task<ActiveExam?> GetActiveCatalogEntry(string examId, CancellationToken ct) =>
        Task.FromResult(examId == revision.Paper.Id ? new ActiveExam(examId, revision.Paper.Revision) : null);
    public Task<IReadOnlyList<ExamCatalogSummary>> GetActiveCatalog(CancellationToken ct) => Task.FromResult<IReadOnlyList<ExamCatalogSummary>>([ExamCatalogSummary.From(exam)]);
    public Task<ExamRevision?> GetRevision(string examId, string id, CancellationToken ct) =>
        Task.FromResult(examId == revision.Paper.Id && id == revision.Paper.Revision ? new ExamRevision((JsonObject)exam.DeepClone(), (JsonObject?)audio?.DeepClone()) : null);
    public Task<ExamDownload?> GetPublicDownload(string examId, string revision, string sourceId, string mediaType, CancellationToken ct) =>
        Task.FromResult<ExamDownload?>(new ExamDownload { Bytes = 1, Sha256 = new string('0', 64), MediaType = mediaType, DownloadUrl = "https://example.test/temporary" });
    public Task<ExamAttempt?> GetAttempt(string owner, string attemptId, CancellationToken ct) => Task.FromResult(attempts.TryGetValue(Key(owner, attemptId), out var value) ? value.Clone() : null);
    public Task<IReadOnlyList<string>> ListAttemptIds(string owner, CancellationToken ct) => Task.FromResult<IReadOnlyList<string>>(attempts.Where(x => x.Key.StartsWith(owner + "#", StringComparison.Ordinal)).Select(x => x.Value.Id).ToArray());
    public Task<string?> GetChangeDigest(string owner, string attemptId, string changeId, CancellationToken ct) => Task.FromResult(changes.GetValueOrDefault(Key(owner, attemptId) + "#" + changeId));
    public Task<bool> TryCreateAttempt(string owner, ExamAttempt attempt, CancellationToken ct) => Task.FromResult(attempts.TryAdd(Key(owner, attempt.Id), attempt.Clone()));
    public Task<bool> TryReplaceAttempt(string owner, ExamAttempt attempt, int expectedVersion, CancellationToken ct)
    {
        var key = Key(owner, attempt.Id);
        if (!attempts.TryGetValue(key, out var current) || current.Version != expectedVersion) return Task.FromResult(false);
        attempts[key] = attempt.Clone();
        return Task.FromResult(true);
    }
    public Task<bool> TryCommitChange(string owner, ExamAttempt attempt, int expectedVersion, string changeId, string digest, CancellationToken ct)
    {
        var key = Key(owner, attempt.Id);
        var change = key + "#" + changeId;
        if (changes.ContainsKey(change) || !attempts.TryGetValue(key, out var current) || current.Version != expectedVersion) return Task.FromResult(false);
        attempts[key] = attempt.Clone();
        changes.Add(change, digest);
        return Task.FromResult(true);
    }
}

internal sealed class TestClock(DateTimeOffset now) : TimeProvider
{
    public DateTimeOffset Now { get; set; } = now;
    public override DateTimeOffset GetUtcNow() => Now;
}
