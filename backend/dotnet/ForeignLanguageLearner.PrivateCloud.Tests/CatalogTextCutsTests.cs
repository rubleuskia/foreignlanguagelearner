using System.Diagnostics;
using System.IO.Compression;
using System.Text.Json;
using ForeignLanguageLearner.Books;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class CatalogTextCutsTests : IDisposable
{
    private readonly DirectoryInfo root = Directory.CreateTempSubdirectory("text-cuts-test-");

    [Fact]
    public void ACutKeepsTheTextAroundIt() =>
        Assert.Equal("one two five six", CatalogTextCuts.Apply("one two three four five six", new TextCut("book", "chapter-001", "three", "five")));

    [Theory]
    [InlineData("missing", "five")]
    [InlineData("two", "five")]
    [InlineData("three", "one")]
    public void AnUnclearCutFails(string from, string until) =>
        Assert.Throws<InvalidDataException>(() => CatalogTextCuts.Apply("one two two three four five", new TextCut("book", "chapter-001", from, until)));

    [Fact]
    public async Task OnlyTheChapterWithTheCutChangesAndTheSourceStays()
    {
        var cut = CatalogTextCuts.Known.Single(item => item.Chapter == "chapter-013");
        var source = Directory.CreateDirectory(Path.Combine(root.FullName, "results", cut.Book)).FullName;
        var text = $"{cut.From} nobody reads this {cut.Until} and the rest.";
        var package = Path.Combine(root.FullName, "package");
        Directory.CreateDirectory(Path.Combine(package, cut.Chapter));
        Directory.CreateDirectory(Path.Combine(package, "chapter-001"));
        if (!await Tone(Path.Combine(package, cut.Chapter, "audio.m4a"))) return;
        await File.WriteAllTextAsync(Path.Combine(package, "chapter-001", "words.json"), """{"words":[]}""");
        await File.WriteAllTextAsync(Path.Combine(package, "transcript.txt"), "Before. " + text);
        await File.WriteAllTextAsync(Path.Combine(package, "manifest.json"),
            $$"""{"sourceLanguage":"pl","tracks":[{"id":"chapter-001","wordTimings":"chapter-001/words.json"},{"id":"{{cut.Chapter}}","wordTimings":"{{cut.Chapter}}/words.json"}]}""");
        await File.WriteAllTextAsync(Path.Combine(package, cut.Chapter, "words.json"),
            JsonSerializer.Serialize(new { words = text.Split(' ').Select(word => new { text = word, start = 0, end = 0 }) }));
        var archive = Path.Combine(source, "book.book.zip");
        await ZipFile.CreateFromDirectoryAsync(package, archive);
        await File.WriteAllTextAsync(Path.Combine(source, "result.json"),
            JsonSerializer.Serialize(new LocalCatalogAlignment.LocalResult(cut.Book, "Book", "v1", true, 1, "old", 1, 1)));
        var before = await File.ReadAllBytesAsync(archive);

        var output = Path.Combine(root.FullName, "cut");
        // The other known books are not in this directory, so the run as a whole reports them as failed.
        Assert.Equal(1, await CatalogTextCuts.Run(Path.Combine(root.FullName, "results"), output, "", Align));

        Assert.Equal(before, await File.ReadAllBytesAsync(archive));
        Assert.Equal([cut.Book], Directory.EnumerateDirectories(output).Select(Path.GetFileName));
        await using var repaired = await ZipFile.OpenReadAsync(Path.Combine(output, cut.Book, "book.book.zip"));
        Assert.Equal($"Before. {cut.Until} and the rest.", await Read("transcript.txt"));
        Assert.Equal("""{"words":[]}""", await Read("chapter-001/words.json"));
        using var words = JsonDocument.Parse(await Read($"{cut.Chapter}/words.json"));
        Assert.Equal($"{cut.Until} and the rest.",
            string.Join(' ', words.RootElement.GetProperty("words").EnumerateArray().Select(word => word.GetProperty("text").GetString())));

        async Task<string> Read(string name)
        {
            using var reader = new StreamReader(await repaired.GetEntry(name)!.OpenAsync());
            return await reader.ReadToEndAsync();
        }
    }

    public void Dispose() => root.Delete(recursive: true);

    private static async Task Align(string transcript, string audio, string output, string language)
    {
        Assert.Equal("pl", language);
        Directory.CreateDirectory(output);
        var words = (await File.ReadAllTextAsync(transcript)).Split(' ')
            .Select((word, index) => new { word = " " + word, start = index * 0.1, end = index * 0.1 + 0.09 });
        await File.WriteAllTextAsync(Path.Combine(output, "alignment.json"),
            JsonSerializer.Serialize(new { alignment = new { segments = new[] { new { words } } } }));
    }

    /// <summary>Two seconds of sound; false where there is no FFmpeg.</summary>
    private static async Task<bool> Tone(string file)
    {
        try
        {
            using var process = Process.Start("ffmpeg", ["-v", "error", "-f", "lavfi", "-i", "sine=frequency=440", "-t", "2", file]);
            await process.WaitForExitAsync();
            return process.ExitCode == 0;
        }
        catch (System.ComponentModel.Win32Exception) { return false; }
    }
}
