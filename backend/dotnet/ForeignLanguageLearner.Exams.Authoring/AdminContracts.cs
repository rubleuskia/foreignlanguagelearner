using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams.Packages;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>A revision published from an admin draft.</summary>
public sealed record AdminVariantRecord(string ExamId, string Variant, string Revision, string BasedOn, DateTimeOffset PublishedAt);

/// <summary>
/// Full package of a revision as the admin sees it (with keys). <see cref="Exam"/>, <see cref="Audio"/>, <see cref="Manifest"/> and
/// <see cref="QualityReport"/> are the package's documents exactly as stored: the revision and manifest digest are fingerprints of
/// their JSON, and the admin shows and edits them as they are.
/// </summary>
public sealed record AdminPackage(AdminVariant Variant, JsonObject Exam, JsonObject? Audio, JsonObject Manifest, JsonObject? QualityReport);

/// <summary>Content to publish: a draft rebuilt on top of its base revision. Exam and audio are the package documents being published.</summary>
public sealed record AdminPublication(string ExamId, string BaseRevision, string DraftId, int DraftVersion, JsonObject Exam, JsonObject? Audio, string Actor)
{
    public string Revision => Exam["revision"]?.ToString() ?? throw new ExamException("INVALID_EXAM_PACKAGE");
}

/// <summary>
/// Site database of the admin mode (decision 9): notes, canonical pins, drafts, retired ids,
/// admin publications and the audit log. SQLite locally, DynamoDB + S3 in AWS.
/// Every Try/Create operation is atomic; records returned are detached.
/// </summary>
public interface IExamAdminStore
{
    Task<IReadOnlyDictionary<string, CanonicalPin>> Pins(CancellationToken ct);
    Task SetPin(CanonicalPin pin, CancellationToken ct);
    Task<bool> RemovePin(string examId, CancellationToken ct);

    /// <summary>Notes of one exam, or all notes when examId is null.</summary>
    Task<IReadOnlyList<AdminNote>> Notes(string? examId, CancellationToken ct);
    Task<bool> TryCreateNote(AdminNote note, CancellationToken ct);
    /// <summary>Replaces a note if its stored updated_at equals expectedUpdatedAt.</summary>
    Task<bool> TryReplaceNote(AdminNote note, string expectedUpdatedAt, CancellationToken ct);

    /// <summary>Draft metadata (without content) of one exam, or all drafts when examId is null.</summary>
    Task<IReadOnlyList<AdminDraft>> Drafts(string? examId, CancellationToken ct);
    /// <summary>Draft with content.</summary>
    Task<AdminDraft?> Draft(string examId, string draftId, CancellationToken ct);
    /// <summary>Stores a new draft; its content is required.</summary>
    Task<bool> TryCreateDraft(AdminDraft draft, CancellationToken ct);
    /// <summary>Replaces a draft with its content at <paramref name="expectedVersion"/>.</summary>
    Task<bool> TryReplaceDraft(AdminDraft draft, int expectedVersion, CancellationToken ct);

    Task<ISet<string>> RetiredIds(string examId, CancellationToken ct);
    Task RetireIds(string examId, IReadOnlyCollection<string> ids, CancellationToken ct);

    Task<IReadOnlyList<AdminVariantRecord>> AdminVariants(CancellationToken ct);
    Task<bool> TryAddAdminVariant(AdminVariantRecord record, CancellationToken ct);

    Task Audit(AuditEntry entry, CancellationToken ct);
    Task<IReadOnlyList<AuditEntry>> AuditLog(string examId, CancellationToken ct);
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
    Task<AssetLink> Asset(string examId, string revision, string path, CancellationToken ct);
    /// <summary>Builds the new package and runs the import dry-run. Nothing becomes visible.</summary>
    Task<AdminDryRunReport> DryRun(AdminPublication publication, CancellationToken ct);
    /// <summary>Commits the dry-run result after explicit confirmation; idempotent per transaction.</summary>
    Task<ImportResult> Commit(AdminPublication publication, string importId, string manifestDigest, string transactionId, CancellationToken ct);
}

/// <summary>An artifact listed in a package's <c>artifact-manifest.json</c>.</summary>
public sealed record ManifestEntry(string Path, string? Sha256, long? Bytes);

/// <summary>Tolerant reading of a stored manifest: entries that are not objects or have no string path are skipped.</summary>
public static class ManifestEntries
{
    public static IReadOnlyList<ManifestEntry> Read(JsonObject manifest)
    {
        var document = PackageManifestDocument.Read(manifest);
        if (!document.Artifacts.TryGet(out var rows)) return [];
        return rows.Where(row => row.IsValid).Select(row => row.Value)
            .Where(row => row.Path.IsValid)
            .Select(row => new ManifestEntry(row.Path.Value, row.Sha256.IsValid ? row.Sha256.Value : null, row.Bytes.IsValid ? row.Bytes.Value : null))
            .ToArray();
    }

    public static ManifestEntry? Find(JsonObject manifest, string path) => Read(manifest).FirstOrDefault(entry => entry.Path == path);
}
