using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Admin;
using ForeignLanguageLearner.Exams.Authoring;
using System.Text.Json.Nodes;
using Xunit;

public sealed class AdminServiceTests : IDisposable
{
    private readonly string root = Directory.CreateTempSubdirectory("exam-admin-").FullName;
    private static string Fixture => Path.Combine(AppContext.BaseDirectory, "Fixtures", "package");
    private string Sources => Path.Combine(root, "ExamSources");
    private string Storage => Path.Combine(root, "store");
    private readonly LocalExamStore exams;
    private readonly LocalAdminStore admin;
    private readonly LocalPackageSource packages;
    private readonly AdminService service;
    private readonly CancellationToken ct = CancellationToken.None;

    public AdminServiceTests()
    {
        Copy(Fixture, Path.Combine(Sources, "generated", "synthetic-exam-v1"));
        exams = new LocalExamStore(Storage);
        admin = new LocalAdminStore(Storage);
        packages = new LocalPackageSource(exams, Storage, new ExamSourcesScanner(Sources), new byte[32], TimeProvider.System);
        service = new AdminService(admin, packages, TimeProvider.System);
    }

    public void Dispose() => Directory.Delete(root, true);

    private static void Copy(string from, string to)
    {
        Directory.CreateDirectory(to);
        foreach (var file in Directory.EnumerateFiles(from, "*", SearchOption.AllDirectories))
        {
            var target = Path.Combine(to, Path.GetRelativePath(from, file));
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            File.Copy(file, target);
        }
    }

    private async Task<string> BaseRevision() => (await service.Exam("synthetic-exam", ct)).Canonical.Revision;

    [Fact]
    public async Task PackagesNotesAndPinsStayInSiteDatabase()
    {
        var before = Directory.EnumerateFileSystemEntries(Sources, "*", SearchOption.AllDirectories).Select(path => (path, File.GetLastWriteTimeUtc(path))).ToArray();
        var revision = await BaseRevision();
        var package = await service.Package("synthetic-exam", revision, ct);
        Assert.Contains("grading", package.Exam.ToJsonString());
        Assert.Equal("v1", package.Variant);
        Assert.Contains("exam.json", package.Files);
        var student = await service.Student("synthetic-exam", revision, ct);
        Assert.DoesNotContain("grading", ExamJson.Serialize(student));

        var note = await service.CreateNote("owner", "synthetic-exam", Req<CreateNoteRequest>($$"""{"revision":"{{revision}}","target":"item:listening-I-1#prompt","kind":"question","text":"  Is this right? "}"""), ct);
        Assert.Equal("Is this right?", note.Text);
        Assert.Equal(1, (await service.Exam("synthetic-exam", ct)).Counts.OpenQuestions);
        Assert.Single((await service.Index(new Dictionary<string, string?> { ["has_questions"] = "true" }, ct)).Exams);
        var resolved = await service.UpdateNote("owner", "synthetic-exam", note.Id, Req<UpdateNoteRequest>("""{"status":"resolved"}"""), ct);
        Assert.Equal(NoteStatus.Resolved, resolved.Status);
        Assert.Equal(0, (await service.Exam("synthetic-exam", ct)).Counts.OpenQuestions);
        await AssertCode("INVALID_NOTE_TARGET", () => service.CreateNote("owner", "synthetic-exam", Req<CreateNoteRequest>($$"""{"revision":"{{revision}}","target":"item: x","kind":"question","text":"x"}"""), ct));
        await AssertCode("INVALID_NOTE_KIND", () => service.CreateNote("owner", "synthetic-exam", Req<CreateNoteRequest>($$"""{"revision":"{{revision}}","target":"exam","kind":"todo","text":"x"}"""), ct));

        var pinned = await service.Pin("owner", "synthetic-exam", Req<PinRequest>($$"""{"revision":"{{revision}}"}"""), ct);
        Assert.Equal(CanonicalMode.Pinned, pinned.Canonical.Mode);
        Assert.Equal("owner", pinned.Canonical.PinnedBy);
        Assert.Equal(CanonicalMode.Auto, (await service.Unpin("owner", "synthetic-exam", ct)).Canonical.Mode);
        await AssertCode("EXAM_REVISION_NOT_FOUND", () => service.Pin("owner", "synthetic-exam", Req<PinRequest>($$"""{"revision":"{{new string('0', 64)}}"}"""), ct));

        var asset = await service.Asset("synthetic-exam", revision, "sources/paper.bin", ct);
        var url = new Uri("http://local" + asset.Url);
        var query = System.Web.HttpUtility.ParseQueryString(url.Query);
        var (file, _) = packages.OpenSigned("synthetic-exam", revision, "sources/paper.bin", query["expires"], query["signature"]);
        Assert.True(File.Exists(file));
        Assert.Throws<ExamException>(() => packages.OpenSigned("synthetic-exam", revision, "sources/keys.bin", query["expires"], query["signature"]));
        await AssertCode("EXAM_ARTIFACT_NOT_FOUND", () => service.Asset("synthetic-exam", revision, "secret.txt", ct));
        await AssertCode("INVALID_EXAM_ARTIFACT_PATH", () => service.Asset("synthetic-exam", revision, "../x", ct));

        var audit = (await service.AuditLog("synthetic-exam", ct)).Events;
        Assert.Contains(audit, entry => entry.Action == "canonical.unpin");
        Assert.Contains(audit, entry => entry.Action == "note.create");
        Assert.Equal(before, Directory.EnumerateFileSystemEntries(Sources, "*", SearchOption.AllDirectories).Select(path => (path, File.GetLastWriteTimeUtc(path))).ToArray());
    }

    [Fact]
    public async Task DraftEditPublishCreatesNewImmutableRevision()
    {
        var baseRevision = await BaseRevision();
        var draft = await service.CreateDraft("owner", "synthetic-exam", Req<CreateDraftRequest>($$"""{"base_revision":"{{baseRevision}}"}"""), ct);
        var id = draft.Id;
        Assert.True(draft.Validation.Valid, ExamJson.Serialize(draft.Validation));

        var edited = await service.UpdateDraft("owner", "synthetic-exam", id, Req<UpdateDraftRequest>("""
            {"expected_version":1,"operations":[
              {"op":"replace","path":"/exam/sections/@listening/tasks/@listening-I/items/@listening-I-1/prompt","value":"Edited prompt"},
              {"op":"add","path":"/exam/sections/@listening/tasks/@listening-I/items/@listening-I-1/grading/accepted_answers/-","value":"other"}
            ]}
            """), ct);
        Assert.Equal(2, edited.Version);
        Assert.True(edited.Validation.Valid, ExamJson.Serialize(edited.Validation));
        var newRevision = edited.Exam["revision"]!.ToString();
        Assert.NotEqual(baseRevision, newRevision);
        await AssertCode("DRAFT_VERSION_CONFLICT", () => service.UpdateDraft("owner", "synthetic-exam", id, Req<UpdateDraftRequest>("""{"expected_version":1,"operations":[{"op":"test","path":"/exam/id","value":"synthetic-exam"}]}"""), ct));
        await AssertCode("DRAFT_PATH_NOT_FOUND", () => service.UpdateDraft("owner", "synthetic-exam", id, Req<UpdateDraftRequest>("""{"expected_version":2,"operations":[{"op":"replace","path":"/exam/sections/@nope/title","value":"x"}]}"""), ct));

        // Invalid edits are saved, reported by path and block publication.
        var broken = await service.UpdateDraft("owner", "synthetic-exam", id, Req<UpdateDraftRequest>("""{"expected_version":2,"operations":[{"op":"replace","path":"/exam/sections/@listening/tasks/@listening-I/max_score_units","value":51}]}"""), ct);
        Assert.False(broken.Validation.Valid);
        await AssertCode("DRAFT_INVALID", () => service.DryRun("owner", "synthetic-exam", id, ct));
        var fixedDraft = await service.UpdateDraft("owner", "synthetic-exam", id, Req<UpdateDraftRequest>("""{"expected_version":3,"operations":[{"op":"replace","path":"/exam/sections/@listening/tasks/@listening-I/max_score_units","value":50}]}"""), ct);
        Assert.True(fixedDraft.Validation.Valid);

        await admin.RetireIds("synthetic-exam", ["listening-I-old"], ct);
        await AssertCode("EXAM_ID_RETIRED", () => service.UpdateDraft("owner", "synthetic-exam", id, Req<UpdateDraftRequest>("""
            {"expected_version":4,"operations":[{"op":"add","path":"/exam/sections/@listening/tasks/@listening-I/blocks/-","value":{"id":"listening-I-old","type":"paragraph","text":"x"}}]}
            """), ct));

        var report = await service.DryRun("owner", "synthetic-exam", id, ct);
        Assert.Equal(newRevision, report.Revision);
        Assert.Equal("publish_revision", report.Action);
        var commitBody = Req<PublishRequest>($$"""{"import_id":"{{report.ImportId}}","manifest_digest":"{{report.ManifestDigest}}","transaction_id":"{{Guid.NewGuid()}}"}""");
        var committed = await service.Commit("owner", "synthetic-exam", id, commitBody, ct);
        Assert.Equal("admin-1", committed.Variant);
        Assert.Equal(committed, await service.Commit("owner", "synthetic-exam", id, commitBody, ct));

        var entry = await service.Exam("synthetic-exam", ct);
        Assert.Equal(newRevision, entry.Canonical.Revision);
        Assert.Equal(VariantOrigin.Admin, entry.Canonical.Origin);
        Assert.Equal(newRevision, entry.PublishedRevision);
        var published = await service.Package("synthetic-exam", newRevision, ct);
        Assert.Equal("Edited prompt", published.Exam["sections"]![0]!["tasks"]![0]!["items"]![0]!["prompt"]!.ToString());
        Assert.Equal(baseRevision, published.BasedOn);
        // The old revision stays available and unchanged (old attempts keep it).
        Assert.Equal(baseRevision, (await service.Package("synthetic-exam", baseRevision, ct)).Exam["revision"]!.ToString());
        Assert.Equal(DraftState.Published, (await service.Draft("synthetic-exam", id, ct)).State);
        Assert.NotNull(await exams.GetRevision("synthetic-exam", newRevision, ct));

        var export = await service.Export("synthetic-exam", newRevision, ct);
        Assert.Equal("exam-admin-export/1", export.Format);
        Assert.Equal(newRevision, export.ArtifactManifest["revision"]!.ToString());
        Assert.Contains((await service.AuditLog("synthetic-exam", ct)).Events, entry => entry.Action == "draft.publish.commit");

        // A second draft on the admin revision publishes as admin-2 on top of it.
        var next = await service.CreateDraft("owner", "synthetic-exam", Req<CreateDraftRequest>($$"""{"base_revision":"{{newRevision}}"}"""), ct);
        await AssertCode("DRAFT_UNCHANGED", () => service.DryRun("owner", "synthetic-exam", next.Id, ct));
        Assert.Equal(DraftState.Discarded, (await service.DiscardDraft("owner", "synthetic-exam", next.Id, ct)).State);
    }

    [Fact]
    public void PatchMovesAndRenumbersByStableIds()
    {
        var document = new JsonObject
        {
            ["exam"] = JsonNode.Parse("""{"id":"e","sections":[{"id":"s","position":1,"tasks":[{"id":"t","position":1,"items":[{"id":"a","position":1},{"id":"b","position":2}]}]}]}"""),
            ["audio"] = JsonNode.Parse("""{"tasks":[{"task_label":"I","occurrences":[{"start_ms":1,"end_ms":2}]}]}"""),
        };
        DraftPatch.Apply(document, JsonNode.Parse("""
            [{"op":"move","from":"/exam/sections/@s/tasks/@t/items/@b","path":"/exam/sections/@s/tasks/@t/items/0"},
             {"op":"add","path":"/exam/sections/@s/tasks/@t/items/@a","value":{"id":"c","position":9}},
             {"op":"replace","path":"/audio/tasks/@I/occurrences/0/end_ms","value":5},
             {"op":"copy","from":"/exam/sections/@s/tasks/@t/items/@a/id","path":"/exam/sections/@s/tasks/@t/title"}]
            """)!.AsArray());
        DraftPatch.Normalize(document["exam"]!.AsObject());
        var items = document["exam"]!["sections"]![0]!["tasks"]![0]!["items"]!.AsArray();
        Assert.Equal(["b", "c", "a"], items.Select(item => item!["id"]!.ToString()));
        Assert.Equal([1, 2, 3], items.Select(item => item!["position"]!.GetValue<int>()));
        Assert.Equal(5, document["audio"]!["tasks"]![0]!["occurrences"]![0]!["end_ms"]!.GetValue<int>());
        Assert.Equal("a", document["exam"]!["sections"]![0]!["tasks"]![0]!["title"]!.ToString());
        Assert.Throws<ExamException>(() => DraftPatch.Apply(document, JsonNode.Parse("""[{"op":"remove","path":"/exam"}]""")!.AsArray()));
        Assert.Throws<ExamException>(() => DraftPatch.Apply(document, JsonNode.Parse("""[{"op":"replace","path":"/other","value":1}]""")!.AsArray()));
    }

    [Fact]
    public void NormalizeLeavesAnInvalidAssessmentForValidation()
    {
        // A task that keeps ai_assessment without scored AI items cannot be compiled; the draft is saved and validation reports it.
        var exam = JsonNode.Parse("""{"id":"e","sections":[{"id":"s","tasks":[{"id":"t","ai_assessment":{"x":1},"items":[{"id":"a","grading":{"mode":"exact"}}]}]}]}""")!.AsObject();
        DraftPatch.Normalize(exam);
        Assert.Equal(1, exam["sections"]![0]!["tasks"]![0]!["ai_assessment"]!["x"]!.GetValue<int>());
    }

    private static T Req<T>(string json) => ExamJson.ReadRequest<T>(JsonNode.Parse(json)!);

    private static async Task AssertCode(string code, Func<Task> action) =>
        Assert.Equal(code, (await Assert.ThrowsAsync<ExamException>(action)).Code);
}
