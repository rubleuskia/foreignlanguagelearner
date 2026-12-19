using System.Text.RegularExpressions;
using System.Xml.Linq;
using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class WorkerImageTests
{
    [Fact]
    public void BuildReportKeepsItsProvenanceFieldsAndOmitsUnpublishedImage()
    {
        var local = new WorkerBuildReport
        {
            SourceRevision = "abc", WorkerContracts = ["alignment-input-v1"], DirtySource = true, BaseImage = "python@sha256:1",
            FfmpegVersion = "7", ModelSha256 = "d", LocalImage = "fll-alignment-worker:build", Region = "eu-north-1",
        };
        Assert.Equal("""
            {
              "source_revision": "abc",
              "worker_contracts": [
                "alignment-input-v1"
              ],
              "dirty_source": true,
              "base_image": "python@sha256:1",
              "ffmpeg_version": "7",
              "model_sha256": "d",
              "local_image": "fll-alignment-worker:build",
              "region": "eu-north-1"
            }
            """.ReplaceLineEndings("\n"), local.ToJson().ReplaceLineEndings("\n"));
        var published = local with { WorkerRepositoryName = "repo", WorkerImageDigest = "sha256:e" };
        Assert.EndsWith("""
              "region": "eu-north-1",
              "workerRepositoryName": "repo",
              "workerImageDigest": "sha256:e"
            }
            """.ReplaceLineEndings("\n"), published.ToJson().ReplaceLineEndings("\n"));
    }

    [Theory]
    [InlineData("""{"schema_version":1,"contracts":["a","b"]}""", true)]
    [InlineData("""{"schema_version":2,"contracts":["a","b"]}""", false)]
    [InlineData("""{"schema_version":1,"contracts":["b","a"]}""", false)]
    public void ContractReportMustMatchTheExpectedContracts(string json, bool valid)
    {
        var report = WorkerContractReport.Parse(json);
        if (valid) report.Verify(["a", "b"]);
        else Assert.Throws<InvalidDataException>(() => report.Verify(["a", "b"]));
    }

    [Fact]
    public void ContractReportRequiresItsFields() =>
        Assert.ThrowsAny<System.Text.Json.JsonException>(() => WorkerContractReport.Parse("""{"contracts":[]}"""));

    [Fact]
    public void DockerfileCopiesExactlyTheBookWorkerProjects()
    {
        var root = RepositoryRoot();
        var dockerfile = File.ReadAllText(Path.Combine(root, "tools/subtitle-aligner/worker/Dockerfile"));
        var ignore = File.ReadAllLines(Path.Combine(root, ".dockerignore"));
        var pending = new Stack<string>([Path.Combine(root, "backend/dotnet/ForeignLanguageLearner.BookWorker/ForeignLanguageLearner.BookWorker.csproj")]);
        var projects = new SortedSet<string>(StringComparer.Ordinal);
        while (pending.TryPop(out var project))
        {
            var directory = Path.GetDirectoryName(project)!;
            if (!projects.Add(Path.GetRelativePath(root, directory).Replace('\\', '/'))) continue;
            var document = XDocument.Load(project);
            foreach (var reference in document.Descendants("ProjectReference"))
                pending.Push(Path.GetFullPath(Path.Combine(directory, reference.Attribute("Include")!.Value)));
            Assert.DoesNotContain(document.Descendants().Select(item => item.Attribute("Include")?.Value),
                include => include is not null && include.StartsWith("../../", StringComparison.Ordinal));
        }
        var copied = Regex.Matches(dockerfile, @"^COPY (backend/dotnet/\S+) \1$", RegexOptions.Multiline).Select(match => match.Groups[1].Value);
        Assert.Equal(projects, new SortedSet<string>(copied, StringComparer.Ordinal));
        foreach (var project in projects) Assert.Contains($"!{project}/**", ignore);
        Assert.DoesNotContain(projects, project => project.Contains(".Exams", StringComparison.Ordinal) || project.EndsWith(".PrivateCloud", StringComparison.Ordinal));
    }

    private static string RepositoryRoot()
    {
        for (DirectoryInfo? directory = new(AppContext.BaseDirectory); directory is not null; directory = directory.Parent)
            if (File.Exists(Path.Combine(directory.FullName, "global.json")) && Directory.Exists(Path.Combine(directory.FullName, "backend")))
                return directory.FullName;
        throw new DirectoryNotFoundException("Repository root not found");
    }
}
