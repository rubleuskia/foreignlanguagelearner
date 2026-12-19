using System.Globalization;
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
    private static readonly HashSet<string> NoteKinds = ["question", "info", "issue"];
    private const int MaxNoteText = 4000;

    // ---- Index ----------------------------------------------------------------------------

    public async Task<JsonObject> Index(IReadOnlyDictionary<string, string?> filters, CancellationToken ct)
    {
        var index = await BuildIndex(ct);
        var entries = index["exams"]!.AsArray().Select(node => node!.AsObject()).ToArray();
        var filtered = AdminIndex.Filter(entries, filters).Select(entry => (JsonNode)entry.DeepClone()).ToArray();
        index["exams"] = new JsonArray(filtered);
        index["total"] = entries.Length;
        return index;
    }

    public async Task<JsonObject> BuildIndex(CancellationToken ct)
    {
        var admin = await store.AdminVariants(ct);
        var variants = await packages.Variants(admin, ct);
        var notes = await store.Notes(null, ct);
        var drafts = await store.Drafts(null, ct);
        var context = new AdminIndexContext(
            await store.Pins(ct), await packages.PublishedRevisions(ct), packages.ReceiptRevisions(), packages.Deferred(),
            notes.Where(note => note["status"]?.ToString() == "open").GroupBy(note => note["exam_id"]!.ToString(), StringComparer.Ordinal)
                .ToDictionary(group => group.Key, group => new NoteCounts(
                    group.Count(note => note["kind"]?.ToString() == "question"),
                    group.Count(note => note["kind"]?.ToString() == "info"),
                    group.Count(note => note["kind"]?.ToString() == "issue")), StringComparer.Ordinal),
            drafts.Where(draft => draft["state"]?.ToString() == "open").GroupBy(draft => draft["exam_id"]!.ToString(), StringComparer.Ordinal)
                .ToDictionary(group => group.Key, group => group.Count(), StringComparer.Ordinal));
        return AdminIndex.Build(variants, context, clock.GetUtcNow());
    }

    public async Task<JsonObject> Exam(string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        var index = await BuildIndex(ct);
        return index["exams"]!.AsArray().Select(node => node!.AsObject()).FirstOrDefault(entry => entry["exam_id"]!.ToString() == examId)?.DeepClone().AsObject()
            ?? throw new ExamException("EXAM_NOT_FOUND", 404);
    }

    // ---- Packages -------------------------------------------------------------------------

    public async Task<JsonObject> Package(string examId, string revision, CancellationToken ct)
    {
        var package = await Load(examId, revision, ct);
        return new JsonObject
        {
            ["exam_id"] = examId, ["revision"] = revision, ["variant"] = package.Variant.Variant, ["origin"] = package.Variant.Origin,
            ["based_on"] = package.Variant.BasedOn,
            ["exam"] = package.Exam.DeepClone(), ["audio"] = package.Audio?.DeepClone(),
            ["files"] = new JsonArray(PackageSummary.Objects(package.Manifest, "artifacts").Select(row => PackageSummary.Str(row, "path"))
                .OfType<string>().Order(StringComparer.Ordinal).Select(path => (JsonNode)path).ToArray()),
            ["system_notes"] = PackageSummary.SystemNotes(package.Exam, package.Audio, package.QualityReport),
            ["summary"] = package.Variant.Summary.DeepClone(),
        };
    }

    public async Task<JsonObject> Student(string examId, string revision, CancellationToken ct)
    {
        var package = await Load(examId, revision, ct);
        try { return new JsonObject { ["exam"] = StudentProjection.Exam(package.Exam), ["audio"] = StudentProjection.Audio(package.Audio) }; }
        catch (Exception error) when (error is InvalidOperationException or InvalidDataException or KeyNotFoundException)
        { throw new ExamException("EXAM_PROJECTION_FAILED", 422, new JsonObject { ["issue"] = error.Message }); }
    }

    public Task<JsonObject> Asset(string examId, string revision, string? path, CancellationToken ct)
    {
        ValidateExamId(examId);
        ValidateRevision(revision);
        if (string.IsNullOrEmpty(path) || path.Length > 512 || path.Contains('\\') || path.Split('/').Any(part => part is "" or "." or ".."))
            throw new ExamException("INVALID_EXAM_ARTIFACT_PATH");
        return packages.Asset(examId, revision, path, ct);
    }

    public async Task<JsonObject> Export(string examId, string revision, CancellationToken ct)
    {
        var package = await Load(examId, revision, ct);
        var pins = await store.Pins(ct);
        return new JsonObject
        {
            ["format"] = "exam-admin-export/1", ["exported_at"] = Now(), ["exam_id"] = examId, ["revision"] = revision,
            ["variant"] = package.Variant.Variant, ["based_on"] = package.Variant.BasedOn,
            ["exam"] = package.Exam.DeepClone(), ["audio"] = package.Audio?.DeepClone(), ["artifact_manifest"] = package.Manifest.DeepClone(),
            ["notes"] = new JsonArray((await store.Notes(examId, ct)).Select(note => (JsonNode)note.DeepClone()).ToArray()),
            ["canonical"] = pins.TryGetValue(examId, out var pin) ? new JsonObject
            {
                ["revision"] = pin.Revision, ["pinned_by"] = pin.PinnedBy, ["pinned_at"] = pin.PinnedAt.ToString("O", CultureInfo.InvariantCulture),
            } : null,
        };
    }

    // ---- Notes ----------------------------------------------------------------------------

    public async Task<JsonObject> Notes(string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        return new JsonObject { ["notes"] = new JsonArray((await store.Notes(examId, ct)).OrderBy(note => note["created_at"]!.ToString(), StringComparer.Ordinal).Select(note => (JsonNode)note).ToArray()) };
    }

    public async Task<JsonObject> CreateNote(string actor, string examId, JsonObject body, CancellationToken ct)
    {
        Fields(body, ["revision", "target", "kind", "text"], []);
        var revision = Text(body, "revision");
        await Load(examId, revision, ct);
        var target = Text(body, "target");
        if (!TargetPattern().IsMatch(target)) throw new ExamException("INVALID_NOTE_TARGET");
        var kind = Text(body, "kind");
        if (!NoteKinds.Contains(kind)) throw new ExamException("INVALID_NOTE_KIND");
        var now = Now();
        var note = new JsonObject
        {
            ["id"] = Guid.NewGuid().ToString(), ["exam_id"] = examId, ["revision"] = revision, ["target"] = target, ["kind"] = kind,
            ["text"] = NoteText(Text(body, "text")), ["status"] = "open", ["author"] = actor, ["created_at"] = now, ["updated_at"] = now,
        };
        if (!await store.TryCreateNote(note, ct)) throw new ExamException("NOTE_CONFLICT", 409);
        await Audit(actor, examId, "note.create", target, new JsonObject { ["note_id"] = note["id"]!.DeepClone(), ["kind"] = kind }, ct);
        return note;
    }

    public async Task<JsonObject> UpdateNote(string actor, string examId, string noteId, JsonObject body, CancellationToken ct)
    {
        ValidateExamId(examId);
        Fields(body, [], ["status", "text"]);
        if (body.Count == 0) throw new ExamException("INVALID_EXAM_REQUEST");
        var note = (await store.Notes(examId, ct)).FirstOrDefault(row => row["id"]?.ToString() == noteId) ?? throw new ExamException("NOTE_NOT_FOUND", 404);
        var expected = note["updated_at"]!.ToString();
        var details = new JsonObject { ["note_id"] = noteId };
        if (body.ContainsKey("status"))
        {
            var status = Text(body, "status");
            if (status is not ("open" or "resolved")) throw new ExamException("INVALID_NOTE_STATUS");
            details["status"] = status;
            note["status"] = status;
        }
        if (body.ContainsKey("text")) note["text"] = NoteText(Text(body, "text"));
        note["updated_at"] = Now();
        if (note["updated_at"]!.ToString() == expected) note["updated_at"] = clock.GetUtcNow().AddTicks(1).ToString("O", CultureInfo.InvariantCulture);
        if (!await store.TryReplaceNote(note, expected, ct)) throw new ExamException("NOTE_VERSION_CONFLICT", 409);
        await Audit(actor, examId, "note.update", note["target"]!.ToString(), details, ct);
        return note;
    }

    // ---- Canonical pin --------------------------------------------------------------------

    public async Task<JsonObject> Pin(string actor, string examId, JsonObject body, CancellationToken ct)
    {
        Fields(body, ["revision"], []);
        var revision = Text(body, "revision");
        await Load(examId, revision, ct);
        await store.SetPin(new CanonicalPin(examId, revision, actor, clock.GetUtcNow()), ct);
        await Audit(actor, examId, "canonical.pin", "exam", new JsonObject { ["revision"] = revision }, ct);
        return await Exam(examId, ct);
    }

    public async Task<JsonObject> Unpin(string actor, string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        if (await store.RemovePin(examId, ct)) await Audit(actor, examId, "canonical.unpin", "exam", null, ct);
        return await Exam(examId, ct);
    }

    // ---- Drafts ---------------------------------------------------------------------------

    public async Task<JsonObject> Drafts(string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        return new JsonObject { ["drafts"] = new JsonArray((await store.Drafts(examId, ct)).OrderByDescending(draft => draft["updated_at"]!.ToString(), StringComparer.Ordinal).Select(draft => (JsonNode)draft).ToArray()) };
    }

    public async Task<JsonObject> CreateDraft(string actor, string examId, JsonObject body, CancellationToken ct)
    {
        Fields(body, ["base_revision"], []);
        var baseRevision = Text(body, "base_revision");
        var package = await Load(examId, baseRevision, ct);
        var now = Now();
        var content = new JsonObject { ["exam"] = package.Exam.DeepClone(), ["audio"] = package.Audio?.DeepClone() };
        var draft = new JsonObject
        {
            ["id"] = Guid.NewGuid().ToString(), ["exam_id"] = examId, ["base_revision"] = baseRevision, ["base_variant"] = package.Variant.Variant,
            ["version"] = 1, ["state"] = "open", ["content"] = content,
            ["validation"] = DraftValidation.Diagnose(content["exam"]!.AsObject(), content["audio"] as JsonObject),
            ["published_revision"] = null, ["created_by"] = actor, ["created_at"] = now, ["updated_at"] = now,
        };
        if (!await store.TryCreateDraft(draft, ct)) throw new ExamException("DRAFT_CONFLICT", 409);
        await Audit(actor, examId, "draft.create", "exam", new JsonObject { ["draft_id"] = draft["id"]!.DeepClone(), ["base_revision"] = baseRevision }, ct);
        return draft;
    }

    public async Task<JsonObject> Draft(string examId, string draftId, CancellationToken ct)
    {
        ValidateExamId(examId);
        return await store.Draft(examId, Uuid(draftId), ct) ?? throw new ExamException("DRAFT_NOT_FOUND", 404);
    }

    public async Task<JsonObject> UpdateDraft(string actor, string examId, string draftId, JsonObject body, CancellationToken ct)
    {
        Fields(body, ["expected_version", "operations"], []);
        if (body["expected_version"] is not JsonValue version || !version.TryGetValue<int>(out var expected) || body["operations"] is not JsonArray operations)
            throw new ExamException("INVALID_EXAM_REQUEST");
        var draft = await Draft(examId, draftId, ct);
        if (draft["state"]?.ToString() != "open") throw new ExamException("DRAFT_NOT_OPEN", 409);
        if (draft["version"]!.GetValue<int>() != expected)
            throw new ExamException("DRAFT_VERSION_CONFLICT", 409, new JsonObject { ["version"] = draft["version"]!.GetValue<int>() });
        var content = draft["content"]!.AsObject();
        var before = DraftPatch.Ids(content["exam"]!.AsObject());
        DraftPatch.Apply(content, operations);
        if (content["exam"] is not JsonObject exam) throw new ExamException("INVALID_DRAFT_PATCH");
        if (exam["id"]?.ToString() != examId) throw new ExamException("DRAFT_EXAM_ID_CHANGED", 409);
        DraftPatch.Normalize(exam);
        exam["revision"] = ExamPackageValidation.Revision(exam, content["audio"] as JsonObject);
        var added = DraftPatch.Ids(exam).Except(before).ToArray();
        var retired = await store.RetiredIds(examId, ct);
        if (added.FirstOrDefault(retired.Contains) is { } reused)
            throw new ExamException("EXAM_ID_RETIRED", 409, new JsonObject { ["id"] = reused });
        draft["validation"] = DraftValidation.Diagnose(exam, content["audio"] as JsonObject);
        draft["version"] = expected + 1;
        draft["updated_at"] = Now();
        if (!await store.TryReplaceDraft(draft, expected, ct)) throw new ExamException("DRAFT_VERSION_CONFLICT", 409);
        await Audit(actor, examId, "draft.update", "exam", new JsonObject
        {
            ["draft_id"] = draftId, ["version"] = expected + 1,
            ["paths"] = new JsonArray(operations.Select(op => (JsonNode?)op?["path"]?.DeepClone()).Take(50).ToArray()),
        }, ct);
        return draft;
    }

    public async Task<JsonObject> DiscardDraft(string actor, string examId, string draftId, CancellationToken ct)
    {
        var draft = await Draft(examId, draftId, ct);
        if (draft["state"]?.ToString() != "open") throw new ExamException("DRAFT_NOT_OPEN", 409);
        var version = draft["version"]!.GetValue<int>();
        draft["state"] = "discarded";
        draft["version"] = version + 1;
        draft["updated_at"] = Now();
        if (!await store.TryReplaceDraft(draft, version, ct)) throw new ExamException("DRAFT_VERSION_CONFLICT", 409);
        await Audit(actor, examId, "draft.discard", "exam", new JsonObject { ["draft_id"] = draftId }, ct);
        draft.Remove("content");
        return draft;
    }

    /// <summary>Empty body: dry-run report. Body with import_id, manifest_digest, transaction_id: commit.</summary>
    public async Task<JsonObject> Publish(string actor, string examId, string draftId, JsonObject body, CancellationToken ct)
    {
        var draft = await Draft(examId, draftId, ct);
        var content = draft["content"]!.AsObject();
        var publication = new AdminPublication(examId, draft["base_revision"]!.ToString(), draftId, draft["version"]!.GetValue<int>(),
            content["exam"]!.AsObject(), content["audio"] as JsonObject, actor);
        if (body.Count == 0)
        {
            if (draft["state"]?.ToString() != "open") throw new ExamException("DRAFT_NOT_OPEN", 409);
            if (draft["validation"]?["valid"]?.GetValue<bool>() != true)
                throw new ExamException("DRAFT_INVALID", 422, new JsonObject { ["errors"] = draft["validation"]?["errors"]?.DeepClone() });
            if (publication.Exam["revision"]?.ToString() == publication.BaseRevision) throw new ExamException("DRAFT_UNCHANGED", 409);
            var report = await packages.DryRun(publication, ct);
            report["draft_id"] = draftId;
            report["draft_version"] = publication.DraftVersion;
            await Audit(actor, examId, "draft.publish.dry_run", "exam", new JsonObject { ["draft_id"] = draftId, ["revision"] = report["revision"]?.DeepClone() }, ct);
            return report;
        }
        Fields(body, ["import_id", "manifest_digest", "transaction_id"], []);
        var revision = publication.Exam["revision"]!.ToString();
        if (draft["state"]?.ToString() == "published")
        {
            if (draft["published_revision"]?.ToString() != revision) throw new ExamException("DRAFT_NOT_OPEN", 409);
        }
        else if (draft["state"]?.ToString() != "open") throw new ExamException("DRAFT_NOT_OPEN", 409);
        var result = await packages.Commit(publication, Text(body, "import_id"), Text(body, "manifest_digest"), Uuid(Text(body, "transaction_id")), ct);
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
        if (draft["state"]?.ToString() == "open")
        {
            var version = draft["version"]!.GetValue<int>();
            draft["state"] = "published";
            draft["published_revision"] = revision;
            draft["version"] = version + 1;
            draft["updated_at"] = Now();
            if (!await store.TryReplaceDraft(draft, version, ct)) throw new ExamException("DRAFT_VERSION_CONFLICT", 409);
            await Audit(actor, examId, "draft.publish.commit", "exam", new JsonObject
            {
                ["draft_id"] = draftId, ["revision"] = revision, ["variant"] = record.Variant, ["base_revision"] = publication.BaseRevision,
                ["retired_ids"] = removed.Length,
            }, ct);
        }
        result["variant"] = record.Variant;
        result["based_on"] = publication.BaseRevision;
        return result;
    }

    // ---- Audit ----------------------------------------------------------------------------

    public async Task<JsonObject> AuditLog(string examId, CancellationToken ct)
    {
        ValidateExamId(examId);
        return new JsonObject { ["events"] = new JsonArray((await store.AuditLog(examId, ct)).OrderByDescending(entry => entry["at"]!.ToString(), StringComparer.Ordinal).Select(entry => (JsonNode)entry).ToArray()) };
    }

    private Task Audit(string actor, string examId, string action, string target, JsonObject? details, CancellationToken ct) =>
        store.Audit(new JsonObject
        {
            ["id"] = Guid.NewGuid().ToString(), ["exam_id"] = examId, ["at"] = Now(), ["actor"] = actor,
            ["action"] = action, ["target"] = target, ["details"] = details ?? new JsonObject(),
        }, ct);

    // ---- Helpers --------------------------------------------------------------------------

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

    private static void Fields(JsonObject body, string[] required, string[] optional)
    {
        if (!required.All(body.ContainsKey) || body.Any(pair => !required.Contains(pair.Key) && !optional.Contains(pair.Key)))
            throw new ExamException("INVALID_EXAM_REQUEST");
    }

    private static string Text(JsonObject body, string field) =>
        body[field] is JsonValue value && value.TryGetValue<string>(out var text) ? text : throw new ExamException("INVALID_EXAM_REQUEST", 400, new JsonObject { ["field"] = field });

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
