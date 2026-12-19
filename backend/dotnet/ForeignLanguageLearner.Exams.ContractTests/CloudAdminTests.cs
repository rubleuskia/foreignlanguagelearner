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
        Assert.Equal("v1", entry["canonical"]!["variant"]!.ToString());
        var baseRevision = entry["canonical"]!["revision"]!.ToString();
        Assert.Equal(package.Revision, baseRevision);
        Assert.Contains("grading", (await service.Package("synthetic-exam", baseRevision, ct))["exam"]!.ToJsonString());
        Assert.Equal("https://example.test/pinned", (await service.Asset("synthetic-exam", baseRevision, "sources/paper.bin", ct))["url"]!.ToString());

        var note = await service.CreateNote("owner", "synthetic-exam", JsonNode.Parse($$"""{"revision":"{{baseRevision}}","target":"exam","kind":"question","text":"Why?"}""")!.AsObject(), ct);
        Assert.Equal(1, (await service.Exam("synthetic-exam", ct))["counts"]!["open_questions"]!.GetValue<int>());
        await service.UpdateNote("owner", "synthetic-exam", note["id"]!.ToString(), JsonNode.Parse("""{"status":"resolved"}""")!.AsObject(), ct);
        Assert.Equal("pinned", (await service.Pin("owner", "synthetic-exam", JsonNode.Parse($$"""{"revision":"{{baseRevision}}"}""")!.AsObject(), ct))["canonical"]!["mode"]!.ToString());
        await service.Unpin("owner", "synthetic-exam", ct);

        var draft = await service.CreateDraft("owner", "synthetic-exam", JsonNode.Parse($$"""{"base_revision":"{{baseRevision}}"}""")!.AsObject(), ct);
        var id = draft["id"]!.ToString();
        var edited = await service.UpdateDraft("owner", "synthetic-exam", id, JsonNode.Parse("""
            {"expected_version":1,"operations":[{"op":"replace","path":"/exam/sections/@listening/tasks/@listening-I/items/@listening-I-1/prompt","value":"Edited prompt"}]}
            """)!.AsObject(), ct);
        Assert.True(edited["validation"]!["valid"]!.GetValue<bool>(), edited["validation"]!.ToJsonString());
        Assert.Equal("Edited prompt", (await service.Draft("synthetic-exam", id, ct))["content"]!["exam"]!["sections"]![0]!["tasks"]![0]!["items"]![0]!["prompt"]!.ToString());
        await Assert.ThrowsAsync<ExamException>(() => service.UpdateDraft("owner", "synthetic-exam", id, JsonNode.Parse("""{"expected_version":1,"operations":[]}""")!.AsObject(), ct));

        var objectsBefore = s3.Objects.Count;
        var report = await service.Publish("owner", "synthetic-exam", id, new JsonObject(), ct);
        Assert.Equal("publish_revision", report["action"]!.ToString());
        Assert.Equal(objectsBefore, s3.Objects.Count);
        var body = new JsonObject { ["import_id"] = report["import_id"]!.DeepClone(), ["manifest_digest"] = report["manifest_digest"]!.DeepClone(), ["transaction_id"] = Guid.NewGuid().ToString() };
        var committed = await service.Publish("owner", "synthetic-exam", id, body, ct);
        Assert.Equal("admin-1", committed["variant"]!.ToString());
        Assert.Equal(committed.ToJsonString(), (await service.Publish("owner", "synthetic-exam", id, body.DeepClone().AsObject(), ct)).ToJsonString());
        Assert.True(s3.Copies > 0);

        var newRevision = report["revision"]!.ToString();
        var after = await service.Exam("synthetic-exam", ct);
        Assert.Equal(newRevision, after["canonical"]!["revision"]!.ToString());
        Assert.Equal("admin", after["canonical"]!["origin"]!.ToString());
        var exams = new DynamoExamStore(local.Client, s3, table, "fixture-bucket");
        var stored = await exams.GetRevision("synthetic-exam", newRevision, ct);
        Assert.Equal("Edited prompt", stored!.Exam["sections"]![0]!["tasks"]![0]!["items"]![0]!["prompt"]!.ToString());
        Assert.NotNull(await exams.GetRevision("synthetic-exam", baseRevision, ct));
        Assert.Contains((await service.AuditLog("synthetic-exam", ct))["events"]!.AsArray(), e => e!["action"]!.ToString() == "draft.publish.commit");
    }
}
