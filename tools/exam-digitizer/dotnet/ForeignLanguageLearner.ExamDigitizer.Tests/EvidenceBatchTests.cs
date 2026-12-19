using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Xunit;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer.Tests;

public sealed class EvidenceBatchTests : IDisposable
{
    private readonly DirectoryInfo directory = Directory.CreateTempSubdirectory("exam-evidence-tests-");
    private string Source => Path.Combine(directory.FullName, "sources");
    private string Output => Path.Combine(directory.FullName, "batch");

    [Fact]
    public void IndexPrioritizesRecentExamsAndRejectsChangedSourceManifest()
    {
        Fixture();
        var batch = new EvidenceBatch(Output, Source);
        var index = batch.Initialize();
        Assert.Equal("20-21 kwietnia", index.Jobs[0].Selection.Session);
        Assert.Equal("2024/20-21_kwietnia/B1", index.Jobs[0].Directory);
        Assert.Equal(ExamJson.Print(index), ExamJson.Print(batch.Initialize()));
        File.AppendAllText(Path.Combine(Source, "manifest.json"), " ");
        Assert.Contains("source identity differs", Assert.Throws<InvalidDataException>(() => batch.Initialize()).Message);
    }

    [Fact]
    public async Task ResumptionRechecksArtifactDigestsAndNeverOverwritesDamagedEvidence()
    {
        Fixture();
        var batch = new EvidenceBatch(Output, Source);
        Assert.Equal(0, await batch.Run(2, render: false, default));
        var job = batch.Status().Jobs[0];
        var evidence = Evidence(batch);
        Assert.Equal("evidence_ready", evidence.State);
        Assert.Equal(2, evidence.PageCount);
        Assert.False(evidence.ReviewedImport);
        Assert.Equal(0, await batch.Run(2, render: false, default));
        Assert.True(Evidence(batch).Cached);
        var file = Path.Combine(Output, job.Id, "evidence", "extracted.json");
        const string changed = """{"tampered":true}""";
        File.WriteAllText(file, changed);
        Assert.Equal(1, await batch.Run(2, render: false, default));
        Assert.Contains("integrity", Evidence(batch).Error);
        Assert.Equal(changed, File.ReadAllText(file));
    }

    [Fact]
    public async Task ChangedOriginalsFailBeforeAnyEvidenceIsPublished()
    {
        Fixture();
        var batch = new EvidenceBatch(Output, Source);
        var index = batch.Initialize();
        var job = index.Jobs[0];
        var paper = job.Sources["paper"];
        File.AppendAllText(Path.Combine(Source, paper.Path!), "changed");
        Assert.Equal(1, await batch.Run(2, render: false, default));
        var evidence = Evidence(batch);
        Assert.Equal("failed", evidence.State);
        Assert.Contains(evidence.SourceRefs, value => value.Sha256 == paper.Sha256);
        Assert.False(Directory.Exists(Path.Combine(Output, job.Directory, "evidence")));
    }

    [Fact]
    public void SourcePathCannotEscapeItsArchive()
    {
        Fixture();
        var path = Path.Combine(Source, "manifest.json");
        var manifest = Read<JsonObject>(path);
        manifest["entries"]![0]!["path"] = "../outside.pdf";
        WriteJson(path, manifest);
        Assert.Throws<InvalidDataException>(() => new EvidenceBatch(Output, Source).Initialize());
    }

    private void Fixture()
    {
        var entries = new JsonArray();
        foreach (var (session, folder) in new[] { ("4-5 lutego", "4-5_lutego"), ("20-21 kwietnia", "20-21_kwietnia") })
        {
            var prefix = $"originals/2024/{folder}/B1";
            Directory.CreateDirectory(Path.Combine(Source, prefix));
            foreach (var (file, kind) in new[] { ("paper.pdf", "exam_paper"), ("keys.pdf", "transcript_and_answer_keys"), ("audio.mp3", "audio") })
            {
                var relative = $"{prefix}/{file}";
                var path = Path.Combine(Source, relative);
                File.WriteAllText(path, kind == "audio" ? "isolated audio identity fixture" : BlankPdf());
                entries.Add(new JsonObject
                {
                    ["year"] = 2024, ["session"] = session, ["level"] = "B1", ["kind"] = kind, ["path"] = relative,
                    ["url"] = $"https://example.test/{file}", ["sha256"] = Digest(path), ["bytes"] = new FileInfo(path).Length,
                });
            }
        }
        WriteJson(Path.Combine(Source, "manifest.json"), new JsonObject { ["entries"] = entries });
    }

    internal static string BlankPdf()
    {
        var pdf = new StringBuilder("%PDF-1.4\n");
        string[] objects =
        [
            "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << >> >>",
        ];
        var offsets = new List<int>();
        foreach (var code in objects)
        {
            offsets.Add(pdf.Length);
            pdf.Append($"{offsets.Count} 0 obj\n{code}\nendobj\n");
        }
        var xref = pdf.Length;
        pdf.Append("xref\n0 4\n0000000000 65535 f \n");
        foreach (var offset in offsets) pdf.Append($"{offset:0000000000} 00000 n \n");
        return pdf.Append($"trailer\n<< /Size 4 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n").ToString();
    }

    public void Dispose() => directory.Delete(recursive: true);

    private static EvidenceJobStatus Evidence(EvidenceBatch batch) =>
        batch.Status().Jobs[0].Evidence!.Value.Deserialize<EvidenceJobStatus>(JsonOptions)!;
}
