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

    private static AdminVariant Variant(string name, string revision, VariantOrigin origin = VariantOrigin.Sources, int minutes = 0, string? basedOn = null) =>
        new("exam-a", name, revision, origin, Now.AddMinutes(minutes), basedOn, PackageSummary.Build(Read<JsonObject>(Path.Combine(Fixture, "exam.json")), null));

    [Fact]
    public void VariantOrderFollowsDecisionSeven()
    {
        var names = new[] { "v1", "text-v1", "native-20261125", "native-progress-20261202-r3", "native-progress-20261202-r10", "native-progress-20261203", "admin-2", "admin-10" };
        var ordered = names.Select((name, index) => Variant(name, new string((char)('a' + index), 64), name.StartsWith("admin", StringComparison.Ordinal) ? VariantOrigin.Admin : VariantOrigin.Sources, index))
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
        Assert.Equal(CanonicalMode.Auto, auto.Canonical.Mode);
        Assert.Equal(newest.Revision, auto.Canonical.Revision);
        Assert.True(auto.ProgressDivergence);
        Assert.Equal("v1", auto.PublishedVariant);

        var pinned = AdminIndex.Entry(variants, AdminIndexContext.Empty with
        {
            Pins = new Dictionary<string, CanonicalPin> { ["exam-a"] = new("exam-a", old.Revision, "owner", Now) },
        });
        Assert.Equal(CanonicalMode.Pinned, pinned.Canonical.Mode);
        Assert.Equal(old.Revision, pinned.Canonical.Revision);
        Assert.Equal(newest.Revision, pinned.Canonical.Newer?.Revision);

        var stale = AdminIndex.Entry(variants, AdminIndexContext.Empty with
        {
            Pins = new Dictionary<string, CanonicalPin> { ["exam-a"] = new("exam-a", new string('9', 64), "owner", Now) },
        });
        Assert.Equal(CanonicalMode.Auto, stale.Canonical.Mode);
        Assert.Equal(new string('9', 64), stale.Canonical.StalePin);
    }

    [Fact]
    public void AdminPublicationStaysCanonicalAndPointsAtNewerDigitizerPackage()
    {
        var source = Variant("native-20261125", new string('1', 64));
        var admin = Variant("admin-1", new string('2', 64), VariantOrigin.Admin, basedOn: source.Revision);
        var newer = Variant("native-progress-20261202-r2", new string('3', 64));
        var entry = AdminIndex.Entry([source, admin, newer], AdminIndexContext.Empty);
        Assert.Equal("admin-1", entry.Canonical.Variant);
        Assert.Equal("native-progress-20261202-r2", entry.Canonical.Newer?.Variant);
        Assert.Null(AdminIndex.Entry([source, admin], AdminIndexContext.Empty).Canonical.Newer);
    }

    [Fact]
    public void FlagsBecomeSystemNotesWithRussianDescriptions()
    {
        var exam = Read<JsonObject>(Path.Combine(Fixture, "exam.json"));
        exam["review"] = JsonNode.Parse("""{"state":"partial_native_source_verified","quality_flags":["oral_source_missing","audio_alignment_missing","grammar-II-something-unknown","zzz"],"ready_for_import":true}""");
        exam["session"]!["date_provenance_note"] = "Archive says May";
        var item = exam["sections"]![1]!["tasks"]![0]!["items"]![0]!.AsObject();
        item["grading"]!["rubric"] = JsonNode.Parse("""{"interpretation_status":"needs_review"}""");
        var notes = PackageSummary.SystemNotes(exam, JsonNode.Parse("""{"review_status":"requires_listening_review","tasks":[{"task_label":"I","occurrences":[{"start_ms":0,"end_ms":1,"review_status":"requires_listening_review"}]}]}""")!.AsObject());
        var blocker = notes.First();
        Assert.Equal(Severity.Blocker, blocker.Severity);
        Assert.Contains(notes, note => note.Code == "audio_alignment_missing" && note.Target == "section:listening" && note.Title == "Нет разметки аудио");
        Assert.Contains(notes, note => note.Code == "needs_review" && note.Target == $"item:{item["id"]}");
        Assert.Contains(notes, note => note.Code == "grammar-II-something-unknown" && note.Target == "section:grammar");
        Assert.Contains(notes, note => note.Code == "zzz" && note.Severity == Severity.Warning);
        Assert.Contains(notes, note => note.Code == "session_date_provenance");
        Assert.Contains(notes, note => note.Target == "audio:I");
        Assert.Equal(Severity.Info, FlagCodes.Flag("oral_source_missing").Severity);
        Assert.Equal("Частично сверено с оригиналом (нативная вёрстка)", FlagCodes.ReviewStateTitle("partial_native_source_verified"));

        var summary = PackageSummary.Build(exam, null);
        Assert.True(summary.Counts.Ambiguous >= 1);
        Assert.True(summary.Review.ReadyForImport);
        Assert.True(summary.Counts.SystemBlockers >= 2);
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
        var entry = index.Exams[0];
        Assert.Equal("native-20261125", entry.Canonical.Variant);
        Assert.True(entry.Deferred);
        Assert.Equal("r1", entry.ReceiptRevision);
        Assert.Equal(before, Directory.EnumerateFileSystemEntries(root, "*", SearchOption.AllDirectories).Order().ToArray());

        var entries = index.Exams;
        Assert.Single(AdminIndex.Filter(entries, new Dictionary<string, string?> { ["level"] = "b1", ["deferred"] = "true", ["q"] = "SYNTHETIC" }));
        Assert.Empty(AdminIndex.Filter(entries, new Dictionary<string, string?> { ["has_questions"] = "true" }));
        Assert.Throws<ForeignLanguageLearner.Exams.ExamException>(() => { AdminIndex.Filter(entries, new Dictionary<string, string?> { ["ready"] = "maybe" }).ToArray(); });
    }
}
