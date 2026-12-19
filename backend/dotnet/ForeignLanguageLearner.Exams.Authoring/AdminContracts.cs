using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>A revision published from an admin draft.</summary>
public sealed record AdminVariantRecord(string ExamId, string Variant, string Revision, string BasedOn, DateTimeOffset PublishedAt);

/// <summary>Full package of a revision as the admin sees it (with keys).</summary>
public sealed record AdminPackage(AdminVariant Variant, JsonObject Exam, JsonObject? Audio, JsonObject Manifest, JsonObject? QualityReport);

/// <summary>Content to publish: a draft rebuilt on top of its base revision.</summary>
public sealed record AdminPublication(string ExamId, string BaseRevision, string DraftId, int DraftVersion, JsonObject Exam, JsonObject? Audio, string Actor);

/// <summary>
/// Site database of the admin mode (decision 9): notes, canonical pins, drafts, retired ids,
/// admin publications and the audit log. SQLite locally, DynamoDB + S3 in AWS.
/// Every Try/Create operation is atomic; JSON returned is detached.
/// </summary>
public interface IExamAdminStore
{
    Task<IReadOnlyDictionary<string, CanonicalPin>> Pins(CancellationToken ct);
    Task SetPin(CanonicalPin pin, CancellationToken ct);
    Task<bool> RemovePin(string examId, CancellationToken ct);

    /// <summary>Notes of one exam, or all notes when examId is null.</summary>
    Task<IReadOnlyList<JsonObject>> Notes(string? examId, CancellationToken ct);
    Task<bool> TryCreateNote(JsonObject note, CancellationToken ct);
    /// <summary>Replaces a note if its stored updated_at equals expectedUpdatedAt.</summary>
    Task<bool> TryReplaceNote(JsonObject note, string expectedUpdatedAt, CancellationToken ct);

    /// <summary>Draft metadata (without content) of one exam, or all drafts when examId is null.</summary>
    Task<IReadOnlyList<JsonObject>> Drafts(string? examId, CancellationToken ct);
    /// <summary>Draft with content.</summary>
    Task<JsonObject?> Draft(string examId, string draftId, CancellationToken ct);
    Task<bool> TryCreateDraft(JsonObject draft, CancellationToken ct);
    Task<bool> TryReplaceDraft(JsonObject draft, int expectedVersion, CancellationToken ct);

    Task<ISet<string>> RetiredIds(string examId, CancellationToken ct);
    Task RetireIds(string examId, IReadOnlyCollection<string> ids, CancellationToken ct);

    Task<IReadOnlyList<AdminVariantRecord>> AdminVariants(CancellationToken ct);
    Task<bool> TryAddAdminVariant(AdminVariantRecord record, CancellationToken ct);

    Task Audit(JsonObject entry, CancellationToken ct);
    Task<IReadOnlyList<JsonObject>> AuditLog(string examId, CancellationToken ct);
}

/// <summary>Where packages come from and where publications go: local files or the AWS stack.</summary>
public interface IAdminPackageSource
{
    Task<IReadOnlyList<AdminVariant>> Variants(IReadOnlyList<AdminVariantRecord> adminVariants, CancellationToken ct);
    Task<IReadOnlyDictionary<string, string>> PublishedRevisions(CancellationToken ct);
    IReadOnlyDictionary<string, string> ReceiptRevisions();
    ISet<string> Deferred();
    Task<AdminPackage?> Package(string examId, string revision, IReadOnlyList<AdminVariantRecord> adminVariants, CancellationToken ct);
    /// <summary>Signed, short-lived link to a file listed in the package.</summary>
    Task<JsonObject> Asset(string examId, string revision, string path, CancellationToken ct);
    /// <summary>Builds the new package and runs the import dry-run. Nothing becomes visible.</summary>
    Task<JsonObject> DryRun(AdminPublication publication, CancellationToken ct);
    /// <summary>Commits the dry-run result after explicit confirmation; idempotent per transaction.</summary>
    Task<JsonObject> Commit(AdminPublication publication, string importId, string manifestDigest, string transactionId, CancellationToken ct);
}
