using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Exams.Packages;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>
/// Admin mode of the exam website (docs/EXAM_ADMIN_API.md). One owner-administrator (decision 6);
/// author fields and the audit log are kept anyway. The same service runs in the local host and in Lambda.
/// </summary>
public sealed partial class AdminService(IExamAdminStore store, IAdminPackageSource packages, TimeProvider clock)
{
    private const int MaxNoteText = 4000;

    // ---- Index ----------------------------------------------------------------------------

    public async Task<AdminIndexDocument> Index(IReadOnlyDictionary<string, string?> filters, CancellationToken ct)
    {
        var index = await BuildIndex(ct);
        return index with { Exams = AdminIndex.Filter(index.Exams, filters).ToArray(), Total = index.Exams.Count };
    }

    public async Task<AdminIndexDocument> BuildIndex(CancellationToken ct)
    {
        var admin = await store.AdminVariants(ct);
        var variants = await packages.Variants(admin, ct);
        var notes = await store.Notes(null, ct);
        var drafts = await store.Drafts(null, ct);
        var context = new AdminIndexContext(
            await store.Pins(ct), await packages.PublishedRevisions(ct), packages.ReceiptRevisions(), packages.Deferred(),
            notes.Where(note => note.Status == NoteStatus.Open).GroupBy(note => note.ExamId, StringComparer.Ordinal)
                .ToDictionary(group => group.Key, group => new NoteCounts(
                    group.Count(note => note.Kind == NoteKind.Question),
                    group.Count(note => note.Kind == NoteKind.Info),
                    group.Count(note => note.Kind == NoteKind.Issue)), StringComparer.Ordinal),
            drafts.Where(draft => draft.State == DraftState.Open).GroupBy(draft => draft.ExamId, StringComparer.Ordinal)
                .ToDictionary(group => group.Key, group => group.Count(), StringComparer.Ordinal));
        return AdminIndex.Build(variants, context, clock.GetUtcNow());
    }

    public async Task<AdminIndexEntry> Exam(string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        var index = await BuildIndex(ct);
        return index.Exams.FirstOrDefault(entry => entry.ExamId == examId) ?? throw new ExamException("EXAM_NOT_FOUND", 404);
    }

    // ---- Packages -------------------------------------------------------------------------

    public async Task<AdminPackageView> Package(string examId, string revision, CancellationToken ct)
    {
        var package = await Load(examId, revision, ct);
        return new AdminPackageView
        {
            ExamId = examId, Revision = revision, Variant = package.Variant.Variant, Origin = package.Variant.Origin,
            BasedOn = package.Variant.BasedOn, Exam = package.Exam, Audio = package.Audio,
            Files = ManifestEntries.Read(package.Manifest).Select(entry => entry.Path).Order(StringComparer.Ordinal).ToArray(),
            SystemNotes = PackageSummary.SystemNotes(package.Exam, package.Audio, package.QualityReport),
            Summary = package.Variant.Summary,
        };
    }

    public async Task<StudentView> Student(string examId, string revision, CancellationToken ct)
    {
        var package = await Load(examId, revision, ct);
        try { return new StudentView(StudentProjection.Exam(package.Exam), StudentProjection.Audio(package.Audio)); }
        catch (Exception error) when (error is InvalidOperationException or InvalidDataException or KeyNotFoundException)
        { throw new ExamException("EXAM_PROJECTION_FAILED", 422, new PackageErrorDetails(error.Message)); }
    }

    public Task<AssetLink> Asset(string examId, string revision, string? path, CancellationToken ct)
    {
        ValidateExamId(examId);
        ValidateRevision(revision);
        if (string.IsNullOrEmpty(path) || path.Length > 512 || path.Contains('\\') || path.Split('/').Any(part => part is "" or "." or ".."))
            throw new ExamException("INVALID_EXAM_ARTIFACT_PATH");
        return packages.Asset(examId, revision, path, ct);
    }

    public async Task<AdminExport> Export(string examId, string revision, CancellationToken ct)
    {
        var package = await Load(examId, revision, ct);
        var pins = await store.Pins(ct);
        return new AdminExport
        {
            ExportedAt = Now(), ExamId = examId, Revision = revision, Variant = package.Variant.Variant, BasedOn = package.Variant.BasedOn,
            Exam = package.Exam, Audio = package.Audio, ArtifactManifest = package.Manifest,
            Notes = await store.Notes(examId, ct),
            Canonical = pins.TryGetValue(examId, out var pin)
                ? new PinView(pin.Revision, pin.PinnedBy, pin.PinnedAt.ToString("O", CultureInfo.InvariantCulture)) : null,
        };
    }

    // ---- Notes ----------------------------------------------------------------------------

    public async Task<NoteList> Notes(string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        return new NoteList((await store.Notes(examId, ct)).OrderBy(note => note.CreatedAt, StringComparer.Ordinal).ToArray());
    }

    public async Task<AdminNote> CreateNote(string actor, string examId, CreateNoteRequest request, CancellationToken ct)
    {
        request.RequireFields(request.Revision.IsPresent, request.Target.IsPresent, request.Kind.IsPresent, request.Text.IsPresent);
        var revision = AdminRequest.Required(request.Revision, "revision");
        await Load(examId, revision, ct);
        var target = AdminRequest.Required(request.Target, "target");
        if (!TargetPattern().IsMatch(target)) throw new ExamException("INVALID_NOTE_TARGET");
        var kind = AdminRequest.Required(request.Kind, "kind") switch
        {
            "question" => NoteKind.Question,
            "info" => NoteKind.Info,
            "issue" => NoteKind.Issue,
            _ => throw new ExamException("INVALID_NOTE_KIND"),
        };
        var now = Now();
        var note = new AdminNote
        {
            Id = Guid.NewGuid().ToString(), ExamId = examId, Revision = revision, Target = target, Kind = kind,
            Text = NoteText(AdminRequest.Required(request.Text, "text")), Status = NoteStatus.Open, Author = actor, CreatedAt = now, UpdatedAt = now,
        };
        if (!await store.TryCreateNote(note, ct)) throw new ExamException("NOTE_CONFLICT", 409);
        await Audit(actor, examId, "note.create", target, new AuditDetails { NoteId = note.Id, Kind = kind }, ct);
        return note;
    }

    public async Task<AdminNote> UpdateNote(string actor, string examId, string noteId, UpdateNoteRequest request, CancellationToken ct)
    {
        ValidateExamId(examId);
        request.RequireFields();
        if (!request.Status.IsPresent && !request.Text.IsPresent) throw new ExamException("INVALID_EXAM_REQUEST");
        var note = (await store.Notes(examId, ct)).FirstOrDefault(row => row.Id == noteId) ?? throw new ExamException("NOTE_NOT_FOUND", 404);
        var expected = note.UpdatedAt;
        var details = new AuditDetails { NoteId = noteId };
        if (request.Status.IsPresent)
        {
            var status = AdminRequest.Required(request.Status, "status") switch
            {
                "open" => NoteStatus.Open,
                "resolved" => NoteStatus.Resolved,
                _ => throw new ExamException("INVALID_NOTE_STATUS"),
            };
            details = details with { Status = status };
            note = note with { Status = status };
        }
        if (request.Text.IsPresent) note = note with { Text = NoteText(AdminRequest.Required(request.Text, "text")) };
        note = note with { UpdatedAt = Now() };
        if (note.UpdatedAt == expected) note = note with { UpdatedAt = clock.GetUtcNow().AddTicks(1).ToString("O", CultureInfo.InvariantCulture) };
        if (!await store.TryReplaceNote(note, expected, ct)) throw new ExamException("NOTE_VERSION_CONFLICT", 409);
        await Audit(actor, examId, "note.update", note.Target, details, ct);
        return note;
    }

    // ---- Canonical pin --------------------------------------------------------------------

    public async Task<AdminIndexEntry> Pin(string actor, string examId, PinRequest request, CancellationToken ct)
    {
        request.RequireFields(request.Revision.IsPresent);
        var revision = AdminRequest.Required(request.Revision, "revision");
        await Load(examId, revision, ct);
        await store.SetPin(new CanonicalPin(examId, revision, actor, clock.GetUtcNow()), ct);
        await Audit(actor, examId, "canonical.pin", "exam", new AuditDetails { Revision = revision }, ct);
        return await Exam(examId, ct);
    }

    public async Task<AdminIndexEntry> Unpin(string actor, string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        if (await store.RemovePin(examId, ct)) await Audit(actor, examId, "canonical.unpin", "exam", AuditDetails.None, ct);
        return await Exam(examId, ct);
    }

    // ---- Drafts ---------------------------------------------------------------------------

    public async Task<DraftList> Drafts(string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        return new DraftList((await store.Drafts(examId, ct)).OrderByDescending(draft => draft.UpdatedAt, StringComparer.Ordinal).ToArray());
    }

    public async Task<AdminDraft> CreateDraft(string actor, string examId, CreateDraftRequest request, CancellationToken ct)
    {
        request.RequireFields(request.BaseRevision.IsPresent);
        var baseRevision = AdminRequest.Required(request.BaseRevision, "base_revision");
        var package = await Load(examId, baseRevision, ct);
        var now = Now();
        var content = AdminDraft.NewContent(package.Exam, package.Audio);
        var draft = new AdminDraft
        {
            Id = Guid.NewGuid().ToString(), ExamId = examId, BaseRevision = baseRevision, BaseVariant = package.Variant.Variant,
            Version = 1, State = DraftState.Open, Content = content,
            Validation = DraftValidation.Diagnose(content["exam"]!.AsObject(), content["audio"] as JsonObject),
            PublishedRevision = null, CreatedBy = actor, CreatedAt = now, UpdatedAt = now,
        };
        if (!await store.TryCreateDraft(draft, ct)) throw new ExamException("DRAFT_CONFLICT", 409);
        await Audit(actor, examId, "draft.create", "exam", new AuditDetails { DraftId = draft.Id, BaseRevision = baseRevision }, ct);
        return draft;
    }

    public async Task<AdminDraft> Draft(string examId, string draftId, CancellationToken ct)
    {
        ValidateExamId(examId);
        return await store.Draft(examId, Uuid(draftId), ct) ?? throw new ExamException("DRAFT_NOT_FOUND", 404);
    }

    public async Task<AdminDraft> UpdateDraft(string actor, string examId, string draftId, UpdateDraftRequest request, CancellationToken ct)
    {
        request.RequireFields(request.ExpectedVersion.IsPresent, request.Operations.IsPresent);
        if (!request.ExpectedVersion.TryGet(out var expected) || !request.Operations.TryGet(out var operations))
            throw new ExamException("INVALID_EXAM_REQUEST");
        var draft = await Draft(examId, draftId, ct);
        if (draft.State != DraftState.Open) throw new ExamException("DRAFT_NOT_OPEN", 409);
        if (draft.Version != expected) throw new ExamException("DRAFT_VERSION_CONFLICT", 409, new DraftVersionErrorDetails(draft.Version));
        var content = draft.Content ?? throw new ExamException("INVALID_DRAFT");
        var before = DraftPatch.Ids(draft.Exam);
        DraftPatch.Apply(content, operations);
        if (content["exam"] is not JsonObject exam) throw new ExamException("INVALID_DRAFT_PATCH");
        if (exam["id"]?.ToString() != examId) throw new ExamException("DRAFT_EXAM_ID_CHANGED", 409);
        DraftPatch.Normalize(exam);
        exam["revision"] = ExamPackageValidation.Revision(exam, content["audio"] as JsonObject);
        var added = DraftPatch.Ids(exam).Except(before).ToArray();
        var retired = await store.RetiredIds(examId, ct);
        if (added.FirstOrDefault(retired.Contains) is { } reused)
            throw new ExamException("EXAM_ID_RETIRED", 409, new RetiredIdErrorDetails(reused));
        draft = draft with
        {
            Content = content, Validation = DraftValidation.Diagnose(exam, content["audio"] as JsonObject), Version = expected + 1, UpdatedAt = Now(),
        };
        if (!await store.TryReplaceDraft(draft, expected, ct)) throw new ExamException("DRAFT_VERSION_CONFLICT", 409);
        await Audit(actor, examId, "draft.update", "exam", new AuditDetails
        {
            DraftId = draftId, Version = expected + 1,
            Paths = operations.Select(op => op?["path"]?.ToString()).OfType<string>().Take(50).ToArray(),
        }, ct);
        return draft;
    }

    public async Task<AdminDraft> DiscardDraft(string actor, string examId, string draftId, CancellationToken ct)
    {
        var draft = await Draft(examId, draftId, ct);
        if (draft.State != DraftState.Open) throw new ExamException("DRAFT_NOT_OPEN", 409);
        var version = draft.Version;
        draft = draft with { State = DraftState.Discarded, Version = version + 1, UpdatedAt = Now() };
        if (!await store.TryReplaceDraft(draft, version, ct)) throw new ExamException("DRAFT_VERSION_CONFLICT", 409);
        await Audit(actor, examId, "draft.discard", "exam", new AuditDetails { DraftId = draftId }, ct);
        return draft with { Content = null };
    }

    /// <summary>Empty body: dry-run report. Body with import_id, manifest_digest, transaction_id: commit.</summary>
    public async Task<AdminDryRunReport> DryRun(string actor, string examId, string draftId, CancellationToken ct)
    {
        var draft = await Draft(examId, draftId, ct);
        var publication = Publication(actor, draft);
        if (draft.State != DraftState.Open) throw new ExamException("DRAFT_NOT_OPEN", 409);
        if (!draft.Validation.Valid) throw new ExamException("DRAFT_INVALID", 422, new DraftInvalidDetails(null, draft.Validation.Errors));
        if (publication.Exam["revision"]?.ToString() == publication.BaseRevision) throw new ExamException("DRAFT_UNCHANGED", 409);
        var report = await packages.DryRun(publication, ct) with { DraftId = draftId, DraftVersion = publication.DraftVersion };
        await Audit(actor, examId, "draft.publish.dry_run", "exam", new AuditDetails { DraftId = draftId, Revision = report.Revision }, ct);
        return report;
    }

    public async Task<AdminPublishResult> Commit(string actor, string examId, string draftId, PublishRequest request, CancellationToken ct)
    {
        var draft = await Draft(examId, draftId, ct);
        var publication = Publication(actor, draft);
        request.RequireFields(request.ImportId.IsPresent, request.ManifestDigest.IsPresent, request.TransactionId.IsPresent);
        var revision = publication.Revision;
        if (draft.State == DraftState.Published)
        {
            if (draft.PublishedRevision != revision) throw new ExamException("DRAFT_NOT_OPEN", 409);
        }
        else if (draft.State != DraftState.Open) throw new ExamException("DRAFT_NOT_OPEN", 409);
        var result = await packages.Commit(publication, AdminRequest.Required(request.ImportId, "import_id"),
            AdminRequest.Required(request.ManifestDigest, "manifest_digest"), Uuid(AdminRequest.Required(request.TransactionId, "transaction_id")), ct);
        var admin = await store.AdminVariants(ct);
        var record = admin.FirstOrDefault(row => row.ExamId == examId && row.Revision == revision);
        if (record is null)
        {
            for (var attempt = 0; attempt < 8 && record is null; attempt++)
            {
                var candidate = new AdminVariantRecord(examId, VariantOrder.NextAdminVariant(admin.Where(row => row.ExamId == examId).Select(row => row.Variant)),
                    revision, publication.BaseRevision, clock.GetUtcNow());
                if (await store.TryAddAdminVariant(candidate, ct)) record = candidate;
                else
                {
                    admin = await store.AdminVariants(ct);
                    record = admin.FirstOrDefault(row => row.ExamId == examId && row.Revision == revision);
                }
            }
            if (record is null) throw new ExamException("ADMIN_VARIANT_CONFLICT", 409);
        }
        var basePackage = await Load(examId, publication.BaseRevision, ct);
        var removed = DraftPatch.Ids(basePackage.Exam).Except(DraftPatch.Ids(publication.Exam)).ToArray();
        if (removed.Length > 0) await store.RetireIds(examId, removed, ct);
        if (draft.State == DraftState.Open)
        {
            var version = draft.Version;
            draft = draft with { State = DraftState.Published, PublishedRevision = revision, Version = version + 1, UpdatedAt = Now() };
            if (!await store.TryReplaceDraft(draft, version, ct)) throw new ExamException("DRAFT_VERSION_CONFLICT", 409);
            await Audit(actor, examId, "draft.publish.commit", "exam", new AuditDetails
            {
                DraftId = draftId, Revision = revision, Variant = record.Variant, BaseRevision = publication.BaseRevision, RetiredIds = removed.Length,
            }, ct);
        }
        return new AdminPublishResult
        {
            ImportId = result.ImportId, ExamId = result.ExamId, Revision = result.Revision, ManifestDigest = result.ManifestDigest,
            State = result.State, ContentUnchanged = result.ContentUnchanged, Variant = record.Variant, BasedOn = publication.BaseRevision,
        };
    }

    // ---- Audit ----------------------------------------------------------------------------

    public async Task<AuditLogView> AuditLog(string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        return new AuditLogView((await store.AuditLog(examId, ct)).OrderByDescending(entry => entry.At, StringComparer.Ordinal).ToArray());
    }

    private Task Audit(string actor, string examId, string action, string target, AuditDetails details, CancellationToken ct) =>
        store.Audit(new AuditEntry
        {
            Id = Guid.NewGuid().ToString(), ExamId = examId, At = Now(), Actor = actor, Action = action, Target = target, Details = details,
        }, ct);

    // ---- Helpers --------------------------------------------------------------------------

    private static AdminPublication Publication(string actor, AdminDraft draft) =>
        new(draft.ExamId, draft.BaseRevision, draft.Id, draft.Version, draft.Exam, draft.Audio, actor);

    private async Task<AdminPackage> Load(string examId, string revision, CancellationToken ct)
    {
        ValidateExamId(examId);
        ValidateRevision(revision);
        return await packages.Package(examId, revision, await store.AdminVariants(ct), ct) ?? throw new ExamException("EXAM_REVISION_NOT_FOUND", 404);
    }

    private string Now() => clock.GetUtcNow().ToString("O", CultureInfo.InvariantCulture);

    public static void ValidateExamId(string value)
    {
        if (!ExamIdPattern().IsMatch(value)) throw new ExamException("INVALID_EXAM_ID");
    }

    private static void ValidateRevision(string value)
    {
        if (!RevisionPattern().IsMatch(value)) throw new ExamException("INVALID_EXAM_REVISION");
    }

    private static string Uuid(string value) => Guid.TryParse(value, out var guid) ? guid.ToString("D") : throw new ExamException("INVALID_EXAM_UUID");

    private static string NoteText(string text)
    {
        text = text.Trim();
        return text.Length is > 0 and <= MaxNoteText ? text : throw new ExamException("INVALID_NOTE_TEXT");
    }

    [GeneratedRegex(@"\A[A-Za-z0-9][A-Za-z0-9._:-]{0,159}\z", RegexOptions.CultureInvariant)]
    private static partial Regex ExamIdPattern();

    [GeneratedRegex(@"\A[a-f0-9]{64}\z", RegexOptions.CultureInvariant)]
    private static partial Regex RevisionPattern();

    [GeneratedRegex(@"\A(exam|(section|task|item|block|option|audio):[^\s#]{1,160})(#[A-Za-z0-9_.-]{1,80})?\z", RegexOptions.CultureInvariant)]
    private static partial Regex TargetPattern();
}
