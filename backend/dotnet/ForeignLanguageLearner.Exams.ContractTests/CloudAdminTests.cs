using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Authoring;
using ForeignLanguageLearner.Exams.Aws;
using ForeignLanguageLearner.Exams.Packages;
using ForeignLanguageLearner.Tests;
using System.Text.Json.Nodes;
using Xunit;

public sealed class CloudAdminTests
{
    private readonly CancellationToken ct = CancellationToken.None;

    [LocalDynamoFact]
    public async Task SiteDatabaseKeepsNotesDraftsAndPublishesAdminRevisionWithServerSideCopies()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("exams", "pk", "sk");
        using var s3 = new FixtureS3();
        var package = ImportPackage.Load(Path.Combine(AppContext.BaseDirectory, "Fixtures", "package"));
        await new CloudPublication(local.Client, s3, table, "fixture-bucket").Publish("operator", package, Guid.NewGuid().ToString(), package.ManifestDigest, ct, "v1");
        var store = new DynamoAdminStore(local.Client, table);
        var service = new AdminService(store, new CloudPackageSource(local.Client, s3, table, "fixture-bucket"), TimeProvider.System);

        var entry = await service.Exam("synthetic-exam", ct);
        Assert.Equal("v1", entry.Canonical.Variant);
        var baseRevision = entry.Canonical.Revision;
        Assert.Equal(package.Revision, baseRevision);
        Assert.Contains("grading", (await service.Package("synthetic-exam", baseRevision, ct)).Exam.ToJsonString());
        Assert.Equal("https://example.test/pinned", (await service.Asset("synthetic-exam", baseRevision, "sources/paper.bin", ct)).Url);

        var note = await service.CreateNote("owner", "synthetic-exam", Req<CreateNoteRequest>($$"""{"revision":"{{baseRevision}}","target":"exam","kind":"question","text":"Why?"}"""), ct);
        Assert.Equal(1, (await service.Exam("synthetic-exam", ct)).Counts.OpenQuestions);
        await service.UpdateNote("owner", "synthetic-exam", note.Id, Req<UpdateNoteRequest>("""{"status":"resolved"}"""), ct);
        Assert.Equal(CanonicalMode.Pinned, (await service.Pin("owner", "synthetic-exam", Req<PinRequest>($$"""{"revision":"{{baseRevision}}"}"""), ct)).Canonical.Mode);
        await service.Unpin("owner", "synthetic-exam", ct);

        var draft = await service.CreateDraft("owner", "synthetic-exam", Req<CreateDraftRequest>($$"""{"base_revision":"{{baseRevision}}"}"""), ct);
        var id = draft.Id;
        var edited = await service.UpdateDraft("owner", "synthetic-exam", id, Req<UpdateDraftRequest>("""
            {"expected_version":1,"operations":[{"op":"replace","path":"/exam/sections/@listening/tasks/@listening-I/items/@listening-I-1/prompt","value":"Edited prompt"}]}
            """), ct);
        Assert.True(edited.Validation.Valid, ExamJson.Serialize(edited.Validation));
        Assert.Equal("Edited prompt", (await service.Draft("synthetic-exam", id, ct)).Exam["sections"]![0]!["tasks"]![0]!["items"]![0]!["prompt"]!.ToString());
        await Assert.ThrowsAsync<ExamException>(() => service.UpdateDraft("owner", "synthetic-exam", id, Req<UpdateDraftRequest>("""{"expected_version":1,"operations":[]}"""), ct));

        var objectsBefore = s3.Objects.Count;
        var report = await service.DryRun("owner", "synthetic-exam", id, ct);
        Assert.Equal("publish_revision", report.Action);
        Assert.Equal(objectsBefore, s3.Objects.Count);
        var body = Req<PublishRequest>($$"""{"import_id":"{{report.ImportId}}","manifest_digest":"{{report.ManifestDigest}}","transaction_id":"{{Guid.NewGuid()}}"}""");
        var committed = await service.Commit("owner", "synthetic-exam", id, body, ct);
        Assert.Equal("admin-1", committed.Variant);
        Assert.Equal(committed, await service.Commit("owner", "synthetic-exam", id, body, ct));
        Assert.True(s3.Copies > 0);

        var newRevision = report.Revision;
        var after = await service.Exam("synthetic-exam", ct);
        Assert.Equal(newRevision, after.Canonical.Revision);
        Assert.Equal(VariantOrigin.Admin, after.Canonical.Origin);
        var exams = new DynamoExamStore(local.Client, s3, table, "fixture-bucket");
        var stored = await exams.GetRevision("synthetic-exam", newRevision, ct);
        Assert.Equal("Edited prompt", stored!.Exam["sections"]![0]!["tasks"]![0]!["items"]![0]!["prompt"]!.ToString());
        Assert.NotNull(await exams.GetRevision("synthetic-exam", baseRevision, ct));
        Assert.Contains((await service.AuditLog("synthetic-exam", ct)).Events, e => e.Action == "draft.publish.commit");
    }

    private static T Req<T>(string json) => ExamJson.ReadRequest<T>(JsonNode.Parse(json)!);
}
