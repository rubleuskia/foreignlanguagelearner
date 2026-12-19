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
}
