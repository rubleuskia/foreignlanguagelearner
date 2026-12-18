using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Admin;
using ForeignLanguageLearner.Exams.Packages;
using System.Text.Json.Nodes;
using Xunit;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

public sealed class ExamContractTests : IDisposable
{
    private readonly string root = Directory.CreateTempSubdirectory("exam-contract-").FullName;
    private static string Fixture => Path.Combine(AppContext.BaseDirectory, "Fixtures");
    private readonly JsonObject reference = Read<JsonObject>(Path.Combine(Fixture, "synthetic-reference.json"));
    private readonly ImportPackage package = ImportPackage.Load(Path.Combine(Fixture, "package"));
    private readonly TestClock clock = new(DateTimeOffset.FromUnixTimeSeconds(1800000000));
    private static readonly string[] Sections = ["listening", "reading", "grammar"];
    private string Storage => Path.Combine(root, "store");

    [Fact]
    public void PythonReferenceProjectionAndRevisionArePreserved()
    {
        Equal(reference["projection"], new JsonObject
        {
            ["exam"] = StudentProjection.Exam(package.Exam), ["audio"] = StudentProjection.Audio(package.Audio),
        });
        Assert.Equal(reference["fingerprint"]!.ToString(), package.Revision);
        var publicExam = StudentProjection.Exam(package.Exam).ToJsonString();
        Assert.DoesNotContain("grading", publicExam);
        Assert.DoesNotContain("keys.bin", publicExam);
        Assert.DoesNotContain("private_transcript", StudentProjection.Audio(package.Audio)!.ToJsonString());
    }

    [Fact]
    public void PythonReferenceGradingAndAssessmentArePreserved()
    {
        Equal(reference["grade_empty"], ExamGrading.Grade(package.Exam, new JsonObject(), Sections));
        var responses = reference["answers"]!.AsObject();
        Equal(reference["grade_answered"], ExamGrading.Grade(package.Exam, responses, Sections));
        Equal(reference["grade_assessed"], ExamGrading.Grade(package.Exam, responses, Sections,
            new JsonObject { ["grammar-V"] = new JsonObject { ["task_id"] = "grammar-V", ["score_units"] = 25 } }));
        Equal(reference["assessment_request"], AssessmentContract.BuildRequest(package.Exam, "grammar-V",
            new JsonObject { ["grammar-V-1"] = "Komu?" }, "pl"));
    }

    [Fact]
    public void PythonReferenceAttemptCreationAndUnicodeGrading()
    {
        Equal(reference["attempt"], AttemptTransitions.New("alice", "attempt-id", "device-a", package.Exam,
            ["reading", "grammar"], "exam", "fingerprint", clock.GetUtcNow()));
        var item = package.Exam["sections"]![1]!["tasks"]![0]!["items"]![0]!.AsObject();
        item["response_type"] = "text";
        item.Remove("option_ids");
        item["grading"] = JsonNode.Parse("""{"mode":"exact","accepted_answers":["Straße"],"ignore_case":true}""");
        var result = ExamGrading.Grade(package.Exam, new JsonObject { ["reading-I-1"] = "STRASSE" }, ["reading"]);
        Assert.Equal(50, result["sections"]![0]!["objective_score_units"]!.GetValue<int>());
    }

    [Fact]
    public async Task PreparedPublicationIsDurableIdempotentAndOwnerScoped()
    {
        var store = new LocalExamStore(Storage);
        var prepared = store.Prepare("operator", package.Root);
        Assert.Empty(await store.GetActiveCatalog(default));
        store = new LocalExamStore(Storage);
        var id = prepared["import_id"]!.ToString();
        var tx = Guid.NewGuid().ToString();
        Assert.Equal("EXAM_IMPORT_NOT_FOUND", Assert.Throws<ExamException>(() => store.Commit("unknown", id, tx, package.ManifestDigest)).Code);
        var result = store.Commit("operator", id, tx, package.ManifestDigest);
        Equal(result, store.Commit("operator", id, tx, package.ManifestDigest));
        Assert.Single(await store.GetActiveCatalog(default));
        Assert.Equal("IMPORT_TRANSACTION_CONFLICT", Assert.Throws<ExamException>(() => store.Commit("operator", id, tx, new string('d', 64))).Code);
        var repacked = store.Prepare("operator", package.Root);
        Assert.Equal("unchanged", repacked["action"]!.ToString());
        Assert.True(store.Commit("operator", repacked["import_id"]!.ToString(), Guid.NewGuid().ToString(), package.ManifestDigest)["content_unchanged"]!.GetValue<bool>());
        var service = new ExamApplicationService(store, clock);
        var publicExam = await service.StudentPackage(package.ExamId, null);
        Assert.All(publicExam["exam"]!["sources"]!.AsArray(), source => Assert.EndsWith("/content", source!["download_path"]!.ToString()));
        Assert.Equal("EXAM_SOURCE_NOT_FOUND", (await Assert.ThrowsAsync<ExamException>(() => service.PublicDownload(package.ExamId, package.Revision, "keys"))).Code);
    }

    [Fact]
    public async Task ChangedStagedArtifactAndUnlistedFilesAreRejected()
    {
        var store = new LocalExamStore(Storage);
        var prepared = store.Prepare("operator", package.Root);
        var id = prepared["import_id"]!.ToString();
        File.AppendAllText(Path.Combine(Storage, "imports", id, "exam.json"), " ");
        Assert.Equal("EXAM_ARTIFACT_MISMATCH", Assert.Throws<ExamException>(() =>
            store.Commit("operator", id, Guid.NewGuid().ToString(), package.ManifestDigest)).Code);
        Assert.Empty(await store.GetActiveCatalog(default));
        var copied = CopyPackage();
        File.WriteAllText(Path.Combine(copied, "unknown.txt"), "unknown");
        Assert.Equal("UNLISTED_EXAM_ARTIFACT", Assert.Throws<ExamException>(() => ImportPackage.Load(copied)).Code);
        File.Delete(Path.Combine(copied, "unknown.txt"));
        if (!OperatingSystem.IsWindows())
        {
            File.CreateSymbolicLink(Path.Combine(copied, "alias"), Path.Combine(copied, "exam.json"));
            Assert.Equal("EXAM_SYMLINK_NOT_ALLOWED", Assert.Throws<ExamException>(() => ImportPackage.Load(copied)).Code);
        }
    }

    [Fact]
    public async Task AttemptsAndChangeDigestsSurviveRestartAndDeadline()
    {
        var store = Publish();
        var service = new ExamApplicationService(store, clock);
        var id = Guid.NewGuid().ToString();
        var initial = await service.CreateAttempt("alice", Create(id, "exam", "reading"));
        var request = new JsonObject
        {
            ["base_version"] = 1, ["change_id"] = Guid.NewGuid().ToString(), ["device_id"] = "device-a",
            ["responses"] = new JsonObject { ["reading-I-1"] = "reading-I-option-1-b" },
        };
        var saved = await service.Mutate("alice", id, request, false);
        service = new ExamApplicationService(new LocalExamStore(Storage), clock);
        Equal(saved["responses"], (await service.GetAttempt("alice", id))["responses"]);
        Assert.Equal(2, (await service.Mutate("alice", id, request, false))["version"]!.GetValue<int>());
        Assert.Equal("EXAM_ATTEMPT_NOT_FOUND", (await Assert.ThrowsAsync<ExamException>(() => service.GetAttempt("bob", id))).Code);
        request["responses"]!["reading-I-1"] = "reading-I-option-1-a";
        Assert.Equal("EXAM_CHANGE_ID_CONFLICT", (await Assert.ThrowsAsync<ExamException>(() => service.Mutate("alice", id, request, false))).Code);
        clock.Now = clock.GetUtcNow().AddDays(1);
        var deadline = await service.GetAttempt("alice", id);
        Assert.Equal(3, deadline["version"]!.GetValue<int>());
        Assert.Equal("deadline", deadline["section_submission_reasons"]!["reading"]!.ToString());
        Assert.Equal("reading-I-option-1-b", deadline["responses"]!["reading-I-1"]!.ToString());
        Assert.Equal(1, initial["version"]!.GetValue<int>());
    }

    [Fact]
    public async Task DuplicateChangeAndConcurrentMutationAreAtomic()
    {
        var store = Publish();
        var service = new ExamApplicationService(store, clock);
        var id = Guid.NewGuid().ToString();
        var attempt = await service.CreateAttempt("alice", Create(id, "training", "reading"));
        var first = await store.GetAttempt("alice", id, default) ?? throw new InvalidOperationException();
        first["version"] = 2;
        var second = first.DeepClone().AsObject();
        var outcomes = await Task.WhenAll(Task.Run(() => store.TryCommitChange("alice", first, 1, "same", "one", default)),
            Task.Run(() => new LocalExamStore(Storage).TryCommitChange("alice", second, 1, "same", "two", default)));
        Assert.Single(outcomes, outcome => outcome);
        Assert.Contains(await store.GetChangeDigest("alice", id, "same", default), new[] { "one", "two" });
        Assert.Equal(2, (await store.GetAttempt("alice", attempt["id"]!.ToString(), default))!["version"]!.GetValue<int>());
    }

    [Fact]
    public async Task PublishedAssetCorruptionIsReported()
    {
        var store = Publish();
        var asset = store.ResolveAsset(package.ExamId, package.Revision, "audio");
        File.AppendAllText(asset.Path, "changed");
        var service = new ExamApplicationService(store, clock);
        Assert.Equal("EXAM_ASSET_DAMAGED", (await Assert.ThrowsAsync<ExamException>(() => service.PublicDownload(package.ExamId, package.Revision, "audio"))).Code);
    }

    private LocalExamStore Publish()
    {
        var store = new LocalExamStore(Storage);
        var prepared = store.Prepare("operator", package.Root);
        store.Commit("operator", prepared["import_id"]!.ToString(), Guid.NewGuid().ToString(), package.ManifestDigest);
        return store;
    }

    private JsonObject Create(string id, string mode, params string[] sections) => new()
    {
        ["attempt_id"] = id, ["exam_id"] = package.ExamId, ["revision"] = package.Revision,
        ["mode"] = mode, ["device_id"] = "device-a", ["section_ids"] = new JsonArray(sections.Select(section => (JsonNode?)JsonValue.Create(section)).ToArray()),
    };

    private string CopyPackage()
    {
        var folder = Path.Combine(root, "package");
        foreach (var path in Directory.EnumerateFiles(package.Root, "*", SearchOption.AllDirectories))
        {
            var target = Path.Combine(folder, Path.GetRelativePath(package.Root, path));
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            File.Copy(path, target);
        }
        return folder;
    }

    private static void Equal(JsonNode? expected, JsonNode? actual) =>
        Assert.True(JsonNode.DeepEquals(expected, actual), $"Expected {expected}; received {actual}");

    public void Dispose() => Directory.Delete(root, true);
}
