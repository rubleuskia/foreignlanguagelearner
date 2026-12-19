using ForeignLanguageLearner.Exams.Packages;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams;
using Xunit;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer.Tests;

public sealed class ExamPackageTests : IDisposable
{
    private readonly DirectoryInfo area = Directory.CreateTempSubdirectory("exam-package-");

    [Fact]
    public async Task PackagedExamsAreReproducibleAndReviewImagesRemainSourceLinked()
    {
        var source = area.CreateSubdirectory("archive").FullName;
        var reviewed = area.CreateSubdirectory("review").FullName;
        var entries = new JsonArray();
        var images = new JsonArray();
        var originals = new JsonArray();
        foreach (var (role, kind, extension) in new[] { ("paper", "exam_paper", "pdf"), ("keys", "transcript_and_answer_keys", "pdf"), ("audio", "audio", "mp3") })
        {
            var file = Path.Combine(source, $"{role}.{extension}");
            File.WriteAllText(file, role == "audio" ? "isolated audio" : EvidenceBatchTests.BlankPdf());
            entries.Add(new JsonObject
            {
                ["year"] = 2024, ["session"] = "czerwiec", ["level"] = "B1", ["kind"] = kind,
                ["path"] = Path.GetFileName(file), ["url"] = $"https://example.test/{role}", ["sha256"] = Digest(file), ["bytes"] = new FileInfo(file).Length,
            });
            originals.Add(new JsonObject { ["source_id"] = role, ["sha256"] = Digest(file) });
            if (role == "audio") continue;
            var picture = Path.Combine(Directory.CreateDirectory(Path.Combine(reviewed, role)).FullName, "page-001.png");
            File.WriteAllText(picture, role);
            images.Add(new JsonObject
            {
                ["path"] = role == "paper" ? picture : "keys/page-001.png", ["sha256"] = Digest(picture),
                ["source_refs"] = new JsonArray(new JsonObject { ["source_id"] = role, ["page"] = 1 }),
            });
        }
        WriteJson(Path.Combine(source, "manifest.json"), new JsonObject { ["entries"] = entries });
        var profile = Path.Combine(area.FullName, "exam-profile.json");
        WriteJson(profile, Profile());
        WriteJson(Path.ChangeExtension(profile, ".content-review.json"), new JsonObject
        {
            ["rendered_evidence_directory"] = reviewed, ["rendered_pages"] = images, ["originals"] = originals,
        });
        var first = Path.Combine(area.FullName, "first");
        var second = Path.Combine(area.FullName, "second");
        var one = await ExamPackageBuilder.Build(profile, source, first, null, false, true, default);
        var two = await ExamPackageBuilder.Build(profile, source, second, null, false, true, default);
        Assert.Equal(ExamJson.Print(one), ExamJson.Print(two));
        var report = Read<JsonObject>(Path.Combine(first, "evidence/content-review.json"));
        Assert.Equal(new[] { "evidence/content-review/paper/page-001.png", "evidence/content-review/keys/page-001.png" },
            report["rendered_pages"]!.AsArray().Select(image => image!["path"]!.ToString()));
        Assert.Equal("paper", File.ReadAllText(Path.Combine(first, "evidence/content-review/paper/page-001.png")));
        Assert.Equal("keys", File.ReadAllText(Path.Combine(first, "evidence/content-review/keys/page-001.png")));
        var exam = Read<JsonObject>(Path.Combine(first, "exam.json"));
        var grade = ExamPreview.Grade(exam, GradeRequest(new JsonObject
        {
            ["revision"] = exam["revision"]!.DeepClone(), ["responses"] = new JsonObject { ["exact"] = "żółw", ["ai"] = "próba" },
        }));
        var section = grade.Sections[0];
        Assert.Equal(100, section.ObjectiveScoreUnits);
        Assert.Null(section.ScoreUnits);
        Assert.Equal(ItemGradeStatus.PendingAi, section.Items[1].Status);
        Assert.Throws<ExamException>(() => ExamPreview.Grade(exam, GradeRequest(new JsonObject
        {
            ["revision"] = exam["revision"]!.DeepClone(), ["responses"] = new JsonObject { ["exact"] = new JsonArray("żółw") },
        })));
        File.AppendAllText(Path.Combine(first, "sources", "paper.pdf"), "changed");
        Assert.Throws<InvalidDataException>(() => ExamPackageValidation.Check(exam, first));
    }

    private static PreviewGradeRequest GradeRequest(JsonObject body) => Exams.ExamJson.Read<PreviewGradeRequest>(body);

    private static JsonObject Profile() => JsonNode.Parse("""
        {"id":"test-exam","title":"Egzamin","language":"pl","level":"B1","audience":"adults",
         "source_selection":{"year":2024,"session":"czerwiec","level":"B1"},
         "session":{"label":"czerwiec","start_date":"2024-06-22","end_date":"2024-06-23"},
         "sections":[{"id":"listening","title":"Słuchanie","position":1,"max_score_units":200,
           "source_refs":[{"source_id":"paper","page":1}],
           "tasks":[{"id":"listening-I","label":"I","position":1,"instruction":"Instrukcja",
            "interaction_type":"mixed","max_score_units":200,"source_refs":[{"source_id":"paper","page":1}],"blocks":[],"options":[],
            "items":[{"id":"exact","label":"1","position":1,"prompt":"Pytanie","response_type":"text","max_score_units":100,
              "source_refs":[{"source_id":"paper","page":1}],
              "grading":{"mode":"exact","accepted_answers":["żółw"],"source_refs":[{"source_id":"keys","page":1}]}},
             {"id":"ai","label":"2","position":2,"prompt":"Zdanie","response_type":"text","max_score_units":100,
              "source_refs":[{"source_id":"paper","page":1}],
              "grading":{"mode":"ai_stub","accepted_answers":[],"reference_answer":"Przykładowa odpowiedź",
                "rubric":{"text":"1 punkt za poprawną odpowiedź.","source_refs":[{"source_id":"keys","page":1}]},
                "source_refs":[{"source_id":"keys","page":1}]}}]}]}]}
        """)!.AsObject();

    public void Dispose() => area.Delete(recursive: true);
}
