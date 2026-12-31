using System.IO.Compression;
using System.Text.Json;
using ForeignLanguageLearner.Books;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class BookTimingCheckTests : IDisposable
{
    private readonly DirectoryInfo results = Directory.CreateTempSubdirectory("book-timing-test-");

    [Fact]
    public void TextNobodyReadsFailsTheChapterAndIsNamed()
    {
        var chapter = BookTimingCheck.Measure("chapter-001", "One", [.. Instant(120, 0), .. Spoken(1000, 0)]);
        Assert.True(chapter.Failed);
        Assert.Equal((120, 0, 1120), (chapter.LongestRun, chapter.RunStart, chapter.Words));
        Assert.StartsWith("skipped0 skipped1 ", chapter.Excerpt);
    }

    [Fact]
    public void ShortRunsAndPunctuationPass()
    {
        // The usual chapter: a few instant words here and there, and dashes that never have a duration.
        var words = Enumerable.Range(0, 20).SelectMany(part => Spoken(50, part * 100).Concat(Instant(20, part * 100 + 50)))
            .Concat(Enumerable.Range(0, 500).Select(_ => new TimedWord(" —", 2000, 2000))).ToArray();
        var chapter = BookTimingCheck.Measure("chapter-001", null, words);
        Assert.False(chapter.Failed);
        Assert.Equal((20, 1400), (chapter.LongestRun, chapter.Words));
        Assert.False(BookTimingCheck.Measure("chapter-002", null, []).Failed);
    }

    [Fact]
    public void AShortChapterFailsByTheShareOfItsWords()
    {
        Assert.True(BookTimingCheck.Measure("carol", null, [.. Spoken(40, 0), .. Instant(60, 40)]).Failed);
        Assert.False(BookTimingCheck.Measure("poem", null, [.. Spoken(90, 0), .. Instant(10, 90)]).Failed);
        // Too few words to judge.
        Assert.False(BookTimingCheck.Measure("title", null, [.. Spoken(5, 0), .. Instant(10, 5)]).Failed);
    }

    [Fact]
    public async Task TheReportListsFailedAndUnreadableBooksOnly()
    {
        await Book("good", Spoken(200, 0));
        await Book("bad", [.. Spoken(200, 0), .. Instant(300, 200)]);
        await File.WriteAllTextAsync(Path.Combine(results.FullName, "bad", "published.json"), "{}");
        results.CreateSubdirectory("broken");
        await File.WriteAllTextAsync(Path.Combine(results.FullName, "broken", "book.book.zip"), "not a zip");
        results.CreateSubdirectory("unfinished");

        var report = await BookTimingCheck.CheckAll(results.FullName);
        Assert.Equal((3, 2), (report.Checked, report.Chapters));
        Assert.Equal(["bad", "broken"], report.Books.Select(book => book.Id));
        Assert.True(report.Books[0].Published);
        Assert.Equal(300, Assert.Single(report.Books[0].Chapters).LongestRun);
        Assert.NotNull(report.Books[1].Error);
    }

    [Fact]
    public async Task AHeldArchiveIsListedOnceAndJudgedAgainAfterANewAlignment()
    {
        var result = new LocalCatalogAlignment.LocalResult("bad", "Bad", "v1", true, 1, "sha", 1, 1);
        var directory = Path.Combine(results.FullName, "bad");
        await Book("bad", Instant(300, 0));
        Assert.True(await LocalCatalogAlignment.Hold(directory, result, "first"));
        Assert.True(await LocalCatalogAlignment.Hold(directory, result, "first"));
        var line = Assert.Single(await File.ReadAllLinesAsync(Path.Combine(results.FullName, "failures.jsonl")));
        Assert.Contains("\"timings\"", line);

        await Book("bad", Spoken(300, 0));
        Assert.False(await LocalCatalogAlignment.Hold(directory, result, "second"));
        Assert.False(File.Exists(Path.Combine(directory, "held.json")));
    }

    public void Dispose() => results.Delete(recursive: true);

    private static TimedWord[] Spoken(int count, double from) =>
        Enumerable.Range(0, count).Select(index => new TimedWord($" word{index}", from + index * 0.4, from + index * 0.4 + 0.3)).ToArray();

    private static TimedWord[] Instant(int count, double at) =>
        Enumerable.Range(0, count).Select(index => new TimedWord($" skipped{index}", at, at)).ToArray();

    private async Task Book(string id, IReadOnlyList<TimedWord> words)
    {
        var directory = Directory.CreateDirectory(Path.Combine(results.FullName, id)).FullName;
        File.Delete(Path.Combine(directory, "book.book.zip"));
        await using var archive = await ZipFile.OpenAsync(Path.Combine(directory, "book.book.zip"), ZipArchiveMode.Create);
        await Write("manifest.json", new { tracks = new object[] { new { id = "chapter-001", title = "One", wordTimings = "chapter-001/words.json" }, new { id = "chapter-002", title = "Untimed" } } });
        await Write("chapter-001/words.json", new { words });

        async Task Write(string name, object value)
        {
            await using var stream = await archive.CreateEntry(name).OpenAsync();
            await JsonSerializer.SerializeAsync(stream, value);
        }
    }
}
