namespace ForeignLanguageLearner.Exams;

/// <summary>
/// Persistence boundary. Each Try operation is atomic across processes. Returned documents must be detached from persisted
/// state. No implementation may use process memory as the source of truth in a deployed environment.
/// </summary>
public interface IExamStore
{
    Task<ActiveExam?> GetActiveCatalogEntry(string examId, CancellationToken cancellationToken);
    Task<IReadOnlyList<ExamCatalogSummary>> GetActiveCatalog(CancellationToken cancellationToken);
    Task<ExamRevision?> GetRevision(string examId, string revision, CancellationToken cancellationToken);
    /// <summary>Sign only the version-pinned public paper or audio object from a revision.</summary>
    Task<ExamDownload?> GetPublicDownload(string examId, string revision, string sourceId, string mediaType, CancellationToken cancellationToken);
    Task<ExamAttempt?> GetAttempt(string owner, string attemptId, CancellationToken cancellationToken);
    Task<IReadOnlyList<string>> ListAttemptIds(string owner, CancellationToken cancellationToken);
    Task<string?> GetChangeDigest(string owner, string attemptId, string changeId, CancellationToken cancellationToken);
    Task<bool> TryCreateAttempt(string owner, ExamAttempt attempt, CancellationToken cancellationToken);
    Task<bool> TryReplaceAttempt(string owner, ExamAttempt attempt, int expectedVersion, CancellationToken cancellationToken);
    /// <summary>Atomically stores attempt and change record; rejects duplicate ID or stale version.</summary>
    Task<bool> TryCommitChange(string owner, ExamAttempt attempt, int expectedVersion, string changeId, string digest, CancellationToken cancellationToken);
}
