using System.IO.Compression;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.CloudControl.Tests;

public sealed class ControlEvalsTests : IDisposable
{
    private readonly DirectoryInfo state = Directory.CreateTempSubdirectory("control-evals-");

    [Fact]
    public void APaidRunNeedsAConsentAKnownSetAndAKnownModel()
    {
        ControlEvals.Validate(Request("all", "gpt-6-luna", "eval"));
        ControlEvals.Validate(Request(null, null, "eval"));
        ControlEvals.Validate(Request("timings", null, null));
        Assert.Throws<ControlError>(() => ControlEvals.Validate(Request("all", "gpt-6-luna", null)));
        Assert.Throws<ControlError>(() => ControlEvals.Validate(Request("words", "gpt-6-luna", "eval")));
        Assert.Throws<ControlError>(() => ControlEvals.Validate(Request("all", "gpt-unknown", "eval")));
    }

    [Fact]
    public async Task TheTimingCheckReportsTheBooksOfThisComputer()
    {
        var jobs = new ControlJobs(state.FullName, state.FullName);
        jobs.SaveConfig(ControlTests.Configuration());
        var missing = await Finished(jobs);
        Assert.Equal("failed", missing["state"]!.ToString());

        var book = state.CreateSubdirectory("local-alignment/results/silent");
        using (var archive = ZipFile.Open(Path.Combine(book.FullName, "book.book.zip"), ZipArchiveMode.Create))
        {
            Write(archive, "manifest.json", """{"tracks":[{"id":"chapter-001","title":"One","wordTimings":"words.json"}]}""");
            Write(archive, "words.json", $$"""{"words":[{{string.Join(',', Enumerable.Repeat("""{"text":" word","start":1,"end":1}""", 150))}}]}""");
        }
        var record = await Finished(jobs);
        Assert.Equal(("warning", "timings"), (record["state"]!.ToString(), record["eval_set"]!.ToString()));
        Assert.Equal((1, 1), (record["done"]!.GetValue<int>(), record["total"]!.GetValue<int>()));
        Assert.Equal("silent", record["timings"]!["books"]![0]!["id"]!.ToString());
        Assert.Equal(150, record["timings"]!["books"]![0]!["chapters"]![0]!["longest_run"]!.GetValue<int>());
        Assert.True(File.Exists(Path.Combine(state.FullName, "evals", $"{record["id"]}.json")));
    }

    public void Dispose() => state.Delete(recursive: true);

    private static async Task<JsonObject> Finished(ControlJobs jobs)
    {
        var id = jobs.Start("evals", Request("timings", null, null)).Id;
        for (var attempt = 0; attempt < 200 && jobs.Active is not null; attempt++) await Task.Delay(50);
        return jobs.List().OfType<JsonObject>().Single(job => job["id"]!.ToString() == id);
    }

    private static OperationRequest Request(string? mode, string? model, string? confirm) => new()
    {
        Mode = new Lenient<string>(true, mode), Model = new Lenient<string>(true, model), Confirm = new Lenient<string>(true, confirm),
    };

    private static void Write(ZipArchive archive, string name, string text)
    {
        using var writer = new StreamWriter(archive.CreateEntry(name).Open());
        writer.Write(text);
    }
}
