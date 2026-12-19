using ForeignLanguageLearner.Exams.Authoring;
using ForeignLanguageLearner.Exams.Packages;
using System.Text.Json.Nodes;
using Xunit;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

public sealed class AdminIndexTests : IDisposable
{
    private readonly string root = Directory.CreateTempSubdirectory("exam-sources-").FullName;
    private static string Fixture => Path.Combine(AppContext.BaseDirectory, "Fixtures", "package");
    private static readonly DateTimeOffset Now = DateTimeOffset.FromUnixTimeSeconds(1800000000);

    public void Dispose() => Directory.Delete(root, true);

    private static AdminVariant Variant(string name, string revision, string origin = "sources", int minutes = 0, string? basedOn = null) =>
        new("exam-a", name, revision, origin, Now.AddMinutes(minutes), basedOn, PackageSummary.Build(Read<JsonObject>(Path.Combine(Fixture, "exam.json")), null));

    [Fact]
    public void VariantOrderFollowsDecisionSeven()
    {
        var names = new[] { "v1", "text-v1", "native-20261125", "native-progress-20261202-r3", "native-progress-20261202-r10", "native-progress-20261203", "admin-2", "admin-10" };
        var ordered = names.Select((name, index) => Variant(name, new string((char)('a' + index), 64), name.StartsWith("admin", StringComparison.Ordinal) ? "admin" : "sources", index))
            .OrderByDescending(variant => variant.Order).Select(variant => variant.Variant).ToArray();
        Assert.Equal(["admin-10", "admin-2", "native-progress-20261203", "native-progress-20261202-r10", "native-progress-20261202-r3", "native-20261125", "text-v1", "v1"], ordered);
        // Undated variants: newer exam.json wins.
        Assert.True(Variant("v1", new string('a', 64), minutes: 5).Order.CompareTo(Variant("v3", new string('b', 64), minutes: 1).Order) > 0);
        Assert.Equal("native-20261125", VariantOrder.VariantName("pl-b1-2021-01-adults", "pl-b1-2021-01-adults-native-20261125"));
        Assert.Equal("admin-3", VariantOrder.NextAdminVariant(["admin-1", "v1", "admin-2"]));
    }

    [Fact]
    public void CanonicalIsNewestUnlessPinnedAndOffersNewer()
    {
        var old = Variant("v1", new string('1', 64));
        var newest = Variant("native-progress-20261202-r2", new string('2', 64));
        var variants = new[] { old, newest };
        var auto = AdminIndex.Entry(variants, AdminIndexContext.Empty with { PublishedRevisions = new Dictionary<string, string> { ["exam-a"] = old.Revision } });
        Assert.Equal("auto", auto["canonical"]!["mode"]!.ToString());
        Assert.Equal(newest.Revision, auto["canonical"]!["revision"]!.ToString());
        Assert.True(auto["progress_divergence"]!.GetValue<bool>());
        Assert.Equal("v1", auto["published_variant"]!.ToString());

        var pinned = AdminIndex.Entry(variants, AdminIndexContext.Empty with
        {
            Pins = new Dictionary<string, CanonicalPin> { ["exam-a"] = new("exam-a", old.Revision, "owner", Now) },
        });
        Assert.Equal("pinned", pinned["canonical"]!["mode"]!.ToString());
        Assert.Equal(old.Revision, pinned["canonical"]!["revision"]!.ToString());
        Assert.Equal(newest.Revision, pinned["canonical"]!["newer"]!["revision"]!.ToString());

        var stale = AdminIndex.Entry(variants, AdminIndexContext.Empty with
        {
            Pins = new Dictionary<string, CanonicalPin> { ["exam-a"] = new("exam-a", new string('9', 64), "owner", Now) },
        });
        Assert.Equal("auto", stale["canonical"]!["mode"]!.ToString());
        Assert.Equal(new string('9', 64), stale["canonical"]!["stale_pin"]!.ToString());
    }

    [Fact]
    public void AdminPublicationStaysCanonicalAndPointsAtNewerDigitizerPackage()
    {
        var source = Variant("native-20261125", new string('1', 64));
        var admin = Variant("admin-1", new string('2', 64), "admin", basedOn: source.Revision);
        var newer = Variant("native-progress-20261202-r2", new string('3', 64));
        var entry = AdminIndex.Entry([source, admin, newer], AdminIndexContext.Empty);
        Assert.Equal("admin-1", entry["canonical"]!["variant"]!.ToString());
        Assert.Equal("native-progress-20261202-r2", entry["canonical"]!["newer"]!["variant"]!.ToString());
        Assert.Null(AdminIndex.Entry([source, admin], AdminIndexContext.Empty)["canonical"]!["newer"]);
    }

    [Fact]
    public void FlagsBecomeSystemNotesWithRussianDescriptions()
    {
        var exam = Read<JsonObject>(Path.Combine(Fixture, "exam.json"));
        exam["review"] = JsonNode.Parse("""{"state":"partial_native_source_verified","quality_flags":["oral_source_missing","audio_alignment_missing","grammar-II-something-unknown","zzz"],"ready_for_import":true}""");
        exam["session"]!["date_provenance_note"] = "Archive says May";
        var item = exam["sections"]![1]!["tasks"]![0]!["items"]![0]!.AsObject();
        item["grading"]!["rubric"] = JsonNode.Parse("""{"interpretation_status":"needs_review"}""");
        var notes = PackageSummary.SystemNotes(exam, JsonNode.Parse("""{"review_status":"requires_listening_review","tasks":[{"task_label":"I","occurrences":[{"start_ms":0,"end_ms":1,"review_status":"requires_listening_review"}]}]}""")!.AsObject())
            .Select(node => node!.AsObject()).ToArray();
        var blocker = notes.First();
        Assert.Equal("blocker", blocker["severity"]!.ToString());
        Assert.Contains(notes, note => note["code"]!.ToString() == "audio_alignment_missing" && note["target"]!.ToString() == "section:listening" && note["title"]!.ToString() == "Нет разметки аудио");
        Assert.Contains(notes, note => note["code"]!.ToString() == "needs_review" && note["target"]!.ToString() == $"item:{item["id"]}");
        Assert.Contains(notes, note => note["code"]!.ToString() == "grammar-II-something-unknown" && note["target"]!.ToString() == "section:grammar");
        Assert.Contains(notes, note => note["code"]!.ToString() == "zzz" && note["severity"]!.ToString() == "warning");
        Assert.Contains(notes, note => note["code"]!.ToString() == "session_date_provenance");
        Assert.Contains(notes, note => note["target"]!.ToString() == "audio:I");
        Assert.Equal("info", FlagCodes.Flag("oral_source_missing").Severity);
        Assert.Equal("Частично сверено с оригиналом (нативная вёрстка)", FlagCodes.ReviewStateTitle("partial_native_source_verified"));

        var summary = PackageSummary.Build(exam, null);
        Assert.True(summary["counts"]!["ambiguous"]!.GetValue<int>() >= 1);
        Assert.True(summary["review"]!["ready_for_import"]!.GetValue<bool>());
        Assert.True(summary["counts"]!["system_blockers"]!.GetValue<int>() >= 2);
    }

    [Fact]
    public void ScannerReadsArchiveWithoutWritingAndFiltersIndex()
    {
        var generated = Directory.CreateDirectory(Path.Combine(root, "generated")).FullName;
        foreach (var (name, flag) in new[] { ("synthetic-exam-v1", "oral_source_missing"), ("synthetic-exam-native-20261125", "audio_actual_alignment_pending") })
        {
            var target = Directory.CreateDirectory(Path.Combine(generated, name)).FullName;
            foreach (var file in new[] { "exam.json", "artifact-manifest.json", "audio.json" }) File.Copy(Path.Combine(Fixture, file), Path.Combine(target, file));
            var exam = Read<JsonObject>(Path.Combine(target, "exam.json"));
            exam["review"] = new JsonObject { ["state"] = "needs_review", ["quality_flags"] = new JsonArray(flag) };
            WriteJson(Path.Combine(target, "exam.json"), exam);
        }
        Directory.CreateDirectory(Path.Combine(generated, "browser-review"));
        Directory.CreateDirectory(Path.Combine(root, "deferred"));
        WriteJson(Path.Combine(root, "deferred", "index.json"), JsonNode.Parse("""{"withheld_exam_ids":["synthetic-exam"]}""")!);
        Directory.CreateDirectory(Path.Combine(root, "publications", "batch"));
        WriteJson(Path.Combine(root, "publications", "batch", "synthetic-exam-aws-receipt.json"), JsonNode.Parse("""{"result":{"exam_id":"synthetic-exam","revision":"r1"}}""")!);
        var before = Directory.EnumerateFileSystemEntries(root, "*", SearchOption.AllDirectories).Order().ToArray();

        var scanner = new ExamSourcesScanner(root);
        var variants = scanner.Variants();
        Assert.Equal(["native-20261125", "v1"], variants.Select(variant => variant.Variant).Order().ToArray());
        var index = AdminIndex.Build(variants, AdminIndexContext.Empty with { Deferred = scanner.Deferred(), ReceiptRevisions = scanner.ReceiptRevisions() }, Now);
        var entry = index["exams"]![0]!.AsObject();
        Assert.Equal("native-20261125", entry["canonical"]!["variant"]!.ToString());
        Assert.True(entry["deferred"]!.GetValue<bool>());
        Assert.Equal("r1", entry["receipt_revision"]!.ToString());
        Assert.Equal(before, Directory.EnumerateFileSystemEntries(root, "*", SearchOption.AllDirectories).Order().ToArray());

        var entries = index["exams"]!.AsArray().Select(node => node!.AsObject()).ToArray();
        Assert.Single(AdminIndex.Filter(entries, new Dictionary<string, string?> { ["level"] = "b1", ["deferred"] = "true", ["q"] = "SYNTHETIC" }));
        Assert.Empty(AdminIndex.Filter(entries, new Dictionary<string, string?> { ["has_questions"] = "true" }));
        Assert.Throws<ForeignLanguageLearner.Exams.ExamException>(() => AdminIndex.Filter(entries, new Dictionary<string, string?> { ["ready"] = "maybe" }).ToArray());
    }
}
