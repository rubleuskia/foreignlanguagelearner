using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams;

public sealed record ExamRevision(JsonObject Exam, JsonObject? Audio);

/// <summary>
/// Persistence boundary. Each Try operation is atomic across processes. Returned
/// JSON must be detached from persisted state. No implementation may use process
/// memory as the source of truth in a deployed environment.
/// </summary>
public interface IExamStore
{
    Task<JsonObject?> GetActiveCatalogEntry(string examId, CancellationToken cancellationToken);
    Task<IReadOnlyList<JsonObject>> GetActiveCatalog(CancellationToken cancellationToken);
    Task<ExamRevision?> GetRevision(string examId, string revision, CancellationToken cancellationToken);
    /// <summary>Sign only the version-pinned public paper or audio object from a revision.</summary>
    Task<JsonObject?> GetPublicDownload(string examId, string revision, string sourceId, string mediaType, CancellationToken cancellationToken);
    Task<JsonObject?> GetAttempt(string owner, string attemptId, CancellationToken cancellationToken);
    Task<IReadOnlyList<string>> ListAttemptIds(string owner, CancellationToken cancellationToken);
    Task<string?> GetChangeDigest(string owner, string attemptId, string changeId, CancellationToken cancellationToken);
    Task<bool> TryCreateAttempt(string owner, JsonObject attempt, CancellationToken cancellationToken);
    Task<bool> TryReplaceAttempt(string owner, JsonObject attempt, int expectedVersion, CancellationToken cancellationToken);
    /// <summary>Atomically stores attempt and change record; rejects duplicate ID or stale version.</summary>
    Task<bool> TryCommitChange(string owner, JsonObject attempt, int expectedVersion, string changeId, string digest, CancellationToken cancellationToken);
}
