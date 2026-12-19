using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Admin;
using ForeignLanguageLearner.Exams.Packages;
using System.Text.Json;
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
        var paper = ExamPaper.Read(package.Exam);
        Equal(reference["grade_empty"], Node(ExamGrading.Grade(paper, new Dictionary<string, ExamAnswer>(), Sections)));
        var responses = ExamJson.Read<Dictionary<string, ExamAnswer>>(reference["answers"]!);
        Equal(reference["grade_answered"], Node(ExamGrading.Grade(paper, responses, Sections)));
        // The reference records a bare {task_id, score_units} assessment; the stored record has more fields, so task
        // assessments are compared by score and the rest of the result exactly.
        var assessment = new TaskAssessment
        {
            ScoreUnits = 25, Rationale = "Reference", TaskId = "grammar-V", Origin = AssessmentOrigin.ClientPersonalKey, SourceRefs = null,
            Provenance = new AssessmentProvenance { Provider = "openai", Mode = AssessmentMode.PersonalKey, Model = "model", ReasoningEffort = "low", Revision = null, ContractSha256 = null },
        };
        var assessed = Node(ExamGrading.Grade(paper, responses, Sections,
            new Dictionary<string, TaskAssessment> { ["grammar-V"] = assessment }));
        var expected = reference["grade_assessed"]!.DeepClone().AsObject();
        foreach (var (left, right) in expected["sections"]!.AsArray().Zip(assessed["sections"]!.AsArray()))
        {
            Assert.Equal(left!["task_assessments"]!.AsArray().Select(row => row!["score_units"]!.GetValue<int>()),
                right!["task_assessments"]!.AsArray().Select(row => row!["score_units"]!.GetValue<int>()));
            left.AsObject().Remove("task_assessments");
            right.AsObject().Remove("task_assessments");
        }
        Equal(expected, assessed);
        Equal(reference["assessment_request"], Node(AssessmentContract.BuildRequest(AssessmentExamSource.Read(package.Exam), "grammar-V",
            new Dictionary<string, ExamAnswer> { ["grammar-V-1"] = ExamAnswer.FromText("Komu?") }, "pl")));
    }

    [Fact]
    public void PythonReferenceAttemptCreationAndUnicodeGrading()
    {
        Equal(reference["attempt"], Node(AttemptTransitions.New("alice", "attempt-id", "device-a", ExamPaper.Read(package.Exam),
            ["reading", "grammar"], ExamMode.Exam, "fingerprint", clock.GetUtcNow())));
        var item = package.Exam["sections"]![1]!["tasks"]![0]!["items"]![0]!.AsObject();
        item["response_type"] = "text";
        item.Remove("option_ids");
        item["grading"] = JsonNode.Parse("""{"mode":"exact","accepted_answers":["Straße"],"ignore_case":true}""");
        var result = ExamGrading.Grade(ExamPaper.Read(package.Exam), new Dictionary<string, ExamAnswer> { ["reading-I-1"] = ExamAnswer.FromText("STRASSE") }, ["reading"]);
        Assert.Equal(50, result.Sections[0].ObjectiveScoreUnits);
    }

    [Fact]
    public async Task PreparedPublicationIsDurableIdempotentAndOwnerScoped()
    {
        var store = new LocalExamStore(Storage);
        var prepared = store.Prepare("operator", package.Root);
        Assert.Empty(await store.GetActiveCatalog(default));
        store = new LocalExamStore(Storage);
        var id = prepared.ImportId!;
        var tx = Guid.NewGuid().ToString();
        Assert.Equal("EXAM_IMPORT_NOT_FOUND", Assert.Throws<ExamException>(() => store.Commit("unknown", id, tx, package.ManifestDigest)).Code);
        var result = store.Commit("operator", id, tx, package.ManifestDigest);
        Assert.Equal(result, store.Commit("operator", id, tx, package.ManifestDigest));
        Assert.Single(await store.GetActiveCatalog(default));
        Assert.Equal("IMPORT_TRANSACTION_CONFLICT", Assert.Throws<ExamException>(() => store.Commit("operator", id, tx, new string('d', 64))).Code);
        var repacked = store.Prepare("operator", package.Root);
        Assert.Equal("unchanged", repacked.Action);
        Assert.True(store.Commit("operator", repacked.ImportId!, Guid.NewGuid().ToString(), package.ManifestDigest).ContentUnchanged);
        var service = new ExamApplicationService(store, clock);
        var publicExam = await service.StudentPackage(package.ExamId, null);
        Assert.All(publicExam.Exam["sources"]!.AsArray(), source => Assert.EndsWith("/content", source!["download_path"]!.ToString()));
        Assert.Equal("EXAM_SOURCE_NOT_FOUND", (await Assert.ThrowsAsync<ExamException>(() => service.PublicDownload(package.ExamId, package.Revision, "keys"))).Code);
    }

    [Fact]
    public async Task ChangedStagedArtifactAndUnlistedFilesAreRejected()
    {
        var store = new LocalExamStore(Storage);
        var prepared = store.Prepare("operator", package.Root);
        var id = prepared.ImportId!;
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
        var saved = await service.Mutate("alice", id, AttemptChangeRequest.Read(request), false);
        service = new ExamApplicationService(new LocalExamStore(Storage), clock);
        Assert.Equal(saved.Responses, (await service.GetAttempt("alice", id)).Responses);
        Assert.Equal(2, (await service.Mutate("alice", id, AttemptChangeRequest.Read(request), false)).Version);
        Assert.Equal("EXAM_ATTEMPT_NOT_FOUND", (await Assert.ThrowsAsync<ExamException>(() => service.GetAttempt("bob", id))).Code);
        request["responses"]!["reading-I-1"] = "reading-I-option-1-a";
        Assert.Equal("EXAM_CHANGE_ID_CONFLICT", (await Assert.ThrowsAsync<ExamException>(() => service.Mutate("alice", id, AttemptChangeRequest.Read(request), false))).Code);
        clock.Now = clock.GetUtcNow().AddDays(1);
        var deadline = await service.GetAttempt("alice", id);
        Assert.Equal(3, deadline.Version);
        Assert.Equal(SubmissionReason.Deadline, deadline.SectionSubmissionReasons["reading"]);
        Assert.Equal(ExamAnswer.FromText("reading-I-option-1-b"), deadline.Responses["reading-I-1"]);
        Assert.Equal(1, initial.Version);
    }

    [Theory]
    [InlineData("1")]
    [InlineData("true")]
    [InlineData("[\"reading\"]")]
    [InlineData("{}")]
    [InlineData("null")]
    public async Task SubmitWithANonStringSectionIsAnInvalidRequest(string section)
    {
        var service = new ExamApplicationService(Publish(), clock);
        var id = Guid.NewGuid().ToString();
        await service.CreateAttempt("alice", Create(id, "exam", "reading"));
        var request = JsonNode.Parse($$"""{"base_version":1,"change_id":"{{Guid.NewGuid()}}","device_id":"device-a","section_id":{{section}}}""")!.AsObject();
        var error = await Assert.ThrowsAsync<ExamException>(() => service.Mutate("alice", id, AttemptChangeRequest.Read(request), true));
        Assert.Equal(("INVALID_EXAM_REQUEST", 400), (error.Code, error.Status));
        Assert.Equal(1, (await service.GetAttempt("alice", id)).Version);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task ChangeWithALoneSurrogateIsAnInvalidRequest(bool submit)
    {
        var service = new ExamApplicationService(Publish(), clock);
        var id = Guid.NewGuid().ToString();
        await service.CreateAttempt("alice", Create(id, "exam", "reading"));
        // The escape is kept as written, as it arrives in an HTTP body: the text is not valid Unicode.
        var field = submit ? "\"section_id\":\"\\udc00\"" : "\"responses\":{\"reading-I-1\":\"\\ud800\"}";
        var request = JsonSerializer.Deserialize<JsonObject>(
            $$"""{"base_version":1,"change_id":"{{Guid.NewGuid()}}","device_id":"device-a",{{field}}}""")!;
        var error = await Assert.ThrowsAsync<ExamException>(() => service.Mutate("alice", id, AttemptChangeRequest.Read(request), submit));
        Assert.Equal(("INVALID_EXAM_REQUEST", 400), (error.Code, error.Status));
        Assert.Equal(1, (await service.GetAttempt("alice", id)).Version);
    }

    [Theory]
    [InlineData("\"device_id\":\"\\udc00\"")]
    [InlineData("\"device_id\":\"device-a\",\"section_ids\":[\"\\ud800\"]")]
    public async Task CreationWithALoneSurrogateIsAnInvalidRequest(string field)
    {
        var service = new ExamApplicationService(Publish(), clock);
        var id = Guid.NewGuid().ToString();
        // The escape is kept as written, as it arrives in an HTTP body: the text is not valid Unicode.
        var request = JsonSerializer.Deserialize<JsonObject>(
            $$"""{"attempt_id":"{{id}}","exam_id":"{{package.ExamId}}","revision":"{{package.Revision}}","mode":"exam",{{field}}}""")!;
        var error = await Assert.ThrowsAsync<ExamException>(() => service.CreateAttempt("alice", CreateAttemptRequest.Read(request)));
        Assert.Equal(("INVALID_EXAM_REQUEST", 400), (error.Code, error.Status));
        Assert.Empty((await service.ListAttempts("alice")).Attempts);
    }

    [Theory]
    [InlineData("\"result\":{\"score_units\":1,\"rationale\":\"\\ud800\"},\"provenance\":{}")]
    [InlineData("\"result\":{\"score_units\":1,\"rationale\":\"ok\"},\"provenance\":{\"model\":\"\\udc00\"}")]
    public void AssessmentWithALoneSurrogateIsAnInvalidRequest(string fields)
    {
        var request = JsonSerializer.Deserialize<JsonObject>($$"""{{{fields}}}""")!;
        var error = Assert.Throws<ExamException>(() => AssessmentSubmission.Read(request));
        Assert.Equal(("INVALID_EXAM_REQUEST", 400), (error.Code, error.Status));
    }

    [Fact]
    public async Task DuplicateChangeAndConcurrentMutationAreAtomic()
    {
        var store = Publish();
        var service = new ExamApplicationService(store, clock);
        var id = Guid.NewGuid().ToString();
        var attempt = await service.CreateAttempt("alice", Create(id, "training", "reading"));
        var first = await store.GetAttempt("alice", id, default) ?? throw new InvalidOperationException();
        first.Version = 2;
        var second = first.Clone();
        var outcomes = await Task.WhenAll(Task.Run(() => store.TryCommitChange("alice", first, 1, "same", "one", default)),
            Task.Run(() => new LocalExamStore(Storage).TryCommitChange("alice", second, 1, "same", "two", default)));
        Assert.Single(outcomes, outcome => outcome);
        Assert.Contains(await store.GetChangeDigest("alice", id, "same", default), new[] { "one", "two" });
        Assert.Equal(2, (await store.GetAttempt("alice", attempt.Id, default))!.Version);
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
        store.Commit("operator", prepared.ImportId!, Guid.NewGuid().ToString(), package.ManifestDigest);
        return store;
    }

    private CreateAttemptRequest Create(string id, string mode, params string[] sections) => CreateAttemptRequest.Read(new JsonObject
    {
        ["attempt_id"] = id, ["exam_id"] = package.ExamId, ["revision"] = package.Revision,
        ["mode"] = mode, ["device_id"] = "device-a", ["section_ids"] = new JsonArray(sections.Select(section => (JsonNode?)JsonValue.Create(section)).ToArray()),
    });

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

    private static JsonObject Node<T>(T value) => System.Text.Json.JsonSerializer.SerializeToNode(value, ExamJson.Options)!.AsObject();

    private static void Equal(JsonNode? expected, JsonNode? actual) =>
        Assert.True(JsonNode.DeepEquals(expected, actual), $"Expected {expected}; received {actual}");

    public void Dispose() => Directory.Delete(root, true);
}
