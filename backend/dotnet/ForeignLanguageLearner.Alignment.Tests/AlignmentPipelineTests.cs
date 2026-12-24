using Xunit;
using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.Cloud;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Alignment.Tests;

public sealed class AlignmentPipelineTests
{
    [Theory]
    [InlineData("en", "Don't re-enter.")]
    [InlineData("fr", "L’homme est arrivé.")]
    [InlineData("es", "¡El niño volvió!")]
    [InlineData("de", "Die Straße ist schön.")]
    [InlineData("it", "L'amico è qui.")]
    [InlineData("pl", "Zażółć gęślą jaźń.")]
    public void LanguageAndTextArePreserved(string language, string text)
    {
        new AlignmentSettings(language, "base").Validate();
        if (language != "en") Assert.Throws<CloudException>(() => new AlignmentSettings(language, "base.en").Validate());
        var words = text.Split(' ').Select((token, index) => new AlignedWord((index > 0 ? " " : "") + token, index, index + .5)).ToArray();
        var validated = BookTimings.ValidateWords(Raw(words), text, false);
        Assert.Equal(text, string.Join(" ", BookTimings.Cues(validated).Select(cue => cue.Text)));
    }

    [Fact]
    public void UntimedWordsAreRetainedOnlyWithExplicitConsent()
    {
        var words = new AlignedWord[] { new("—", 0, 0), new(" Tak.", 0, 1), new(" Koniec.", 1, 1) };
        Assert.Throws<CloudException>(() => BookTimings.ValidateWords(Raw(words), "— Tak. Koniec.", false));
        var cues = BookTimings.Cues(BookTimings.ValidateWords(Raw(words), "— Tak. Koniec.", true));
        Assert.Equal("— Tak. Koniec.", string.Join(" ", cues.Select(cue => cue.Text)));
        Assert.All(cues, cue => Assert.True(cue.End > cue.Start));
    }

    [Fact]
    public void CueGroupingMatchesTheAlignmentContract()
    {
        var words = new AlignedWord[] { new("Zażółć", 0, .5), new(" gęślą.", .5, 1), new(" Dalej", 2, 2.5), new(" teraz", 4, 5) };
        var cues = BookTimings.Cues(words, offset: 60);
        Assert.Equal(new[] { "Zażółć gęślą.", "Dalej", "teraz" }, cues.Select(cue => cue.Text));
        Assert.Equal(60_000, cues[0].Start);
        Assert.Equal(65_000, cues[^1].End);
        var width = BookTimings.Cues(Enumerable.Range(0, 8).Select(index => new AlignedWord(index == 0 ? "one" : " one", index, index + .5)).ToArray(), 7, 2);
        Assert.Equal(string.Join(" ", Enumerable.Repeat("one", 8)), string.Join(" ", width.Select(cue => cue.Text.Replace('\n', ' '))));
        Assert.All(width, cue => { Assert.True(cue.Text.Split('\n').Length <= 2); Assert.True(cue.End - cue.Start <= 2000); });
        var rollover = new BookCue[] { new(3_599_999, 3_600_001, "Łódź <tak> & nie") };
        Assert.Contains("00:59:59,999 --> 01:00:00,001", BookTimings.Subtitle(rollover));
        Assert.Contains("Łódź &lt;tak&gt; &amp; nie", BookTimings.Subtitle(rollover));
        Assert.StartsWith("WEBVTT\n\n1\n", BookTimings.Subtitle(rollover, true));
    }

    [Fact]
    public async Task CachedModelResultIsValidatedWithoutRunningPythonAndNoOutputIsOverwritten()
    {
        var root = Directory.CreateTempSubdirectory("align-cached-").FullName;
        try
        {
            var text = Path.Combine(root, "text.txt");
            var audio = Path.Combine(root, "audio.wav");
            var cache = Path.Combine(root, "cache.json");
            var output = Path.Combine(root, "out");
            File.WriteAllText(text, "Cześć świecie.");
            File.WriteAllText(audio, "test audio");
            File.WriteAllText(cache, Raw([new("Cześć", 0, 1), new(" świecie.", 1, 2)]).GetRawText());
            await AlignmentPipeline.Align(text, audio, output, new(), default, cache);
            var prior = File.ReadAllText(Path.Combine(output, "subtitles.srt"));
            await Assert.ThrowsAsync<IOException>(() => AlignmentPipeline.Align(text, audio, output, new(), default, cache));
            Assert.Equal(prior, File.ReadAllText(Path.Combine(output, "subtitles.srt")));
            File.WriteAllText(cache, Raw([new("Cześć", 0, 0), new(" świecie.", 1, 2)]).GetRawText());
            var failed = Path.Combine(root, "failed");
            Assert.Equal("INVALID_TIMINGS", (await Assert.ThrowsAsync<CloudException>(() => AlignmentPipeline.Align(text, audio, failed, new(), default, cache))).Code);
            Assert.True(File.Exists(Path.Combine(failed, "alignment-failed.json")));
            Assert.False(File.Exists(Path.Combine(failed, "subtitles.srt")));
        }
        finally { Directory.Delete(root, true); }
    }

    [Fact]
    public void EngineRepairRemovesOnlyProvenAdjacentRepetitions()
    {
        var raw = JsonNode.Parse(Raw([new(" Tak", 0, 1), new(" Tak", 1, 2), new(" jest.", 2, 3)]).GetRawText())!.AsObject();
        var result = AlignmentWordRepair.RemoveEngineDuplicates(raw, "Tak jest.");
        Assert.Single(result["engine_duplicate_words"]!.AsArray());
        Assert.Equal(2, result["segments"]![0]!["words"]!.AsArray().Count);
        Assert.Equal(3, raw["segments"]![0]!["words"]!.AsArray().Count);
        Assert.Same(raw, AlignmentWordRepair.RemoveEngineDuplicates(raw, "Tak Tak jest."));
        Assert.Same(raw, AlignmentWordRepair.RemoveEngineDuplicates(raw, "Nie jest."));
    }

    [Fact]
    public void EngineRepairRetainsSourceTokensSharingOneTimingRecord()
    {
        var grouped = JsonNode.Parse(Raw([new(" - potem", 0, 1), new(" przyszli.", 1, 2),
            new(" przyszli.", 2.5, 2.5), new(" Dalej.", 2.5, 3)]).GetRawText())!.AsObject();
        var fixedValue = AlignmentWordRepair.RemoveEngineDuplicates(grouped, "- potem przyszli. Dalej.");
        Assert.Equal(2, fixedValue["engine_duplicate_words"]![0]!["original_index"]!.GetValue<int>());
        Assert.Equal(3, fixedValue["segments"]![0]!["words"]!.AsArray().Count);
        Assert.Same(grouped, AlignmentWordRepair.RemoveEngineDuplicates(grouped, "- potem przyszli. przyszli. Dalej."));
        var partial = JsonNode.Parse(Raw([new(" Tak Tak jest.", 0, 2)]).GetRawText())!.AsObject();
        Assert.Same(partial, AlignmentWordRepair.RemoveEngineDuplicates(partial, "Tak jest."));
    }

    [Fact]
    public void EngineRepairSplitsPunctuationMergedIntoAWordWithoutInventingSpeechTiming()
    {
        // Stable-ts returns the free-standing source hyphen of "Raz - cztery" inside the next word's record.
        var raw = JsonNode.Parse(Raw([new(" Raz", 0, 1), new(" - cztery", 1.5, 2), new(" koty -", 2, 3)]).GetRawText())!.AsObject();
        var result = AlignmentWordRepair.SplitMergedWords(raw);
        var words = result["segments"]![0]!["words"]!.AsArray()
            .Select(word => (word!["word"]!.GetValue<string>(), word["start"]!.GetValue<double>(), word["end"]!.GetValue<double>())).ToArray();
        Assert.Equal([(" Raz", 0, 1), (" -", 1.5, 1.5), (" cztery", 1.5, 2), (" koty", 2, 3), (" -", 3, 3)], words);
        Assert.Equal([1, 2], result["engine_split_words"]!.AsArray().Select(word => word!["original_index"]!.GetValue<int>()));
        Assert.Equal(3, raw["segments"]![0]!["words"]!.AsArray().Count);
        var words2 = BookTimings.ValidateWords(EngineAlignment.Read(result), "Raz - cztery koty -", allowUntimed: true);
        var encoded = BookTimings.EncodeWords(words2, "Raz - cztery koty -", "chapter-001", new string('a', 64), 4);
        Assert.Contains("\"cztery\"", System.Text.Encoding.UTF8.GetString(encoded));
    }

    [Fact]
    public void EngineRepairSplitsPunctuationOnlyRecords()
    {
        // From "Złoty żuk": stable-ts returned " ( ”" as one timed record and " - ." as one untimed record.
        var raw = JsonNode.Parse(Raw([new(" Tak", 0, 1), new(" ( ”", 1, 2.5), new(" - .", 3, 3), new(" nie.", 3, 4)]).GetRawText())!.AsObject();
        var words = AlignmentWordRepair.SplitMergedWords(raw)["segments"]![0]!["words"]!.AsArray()
            .Select(word => (word!["word"]!.GetValue<string>(), word["start"]!.GetValue<double>(), word["end"]!.GetValue<double>())).ToArray();
        Assert.Equal([(" Tak", 0, 1), (" (", 1, 2.5), (" ”", 2.5, 2.5), (" -", 3, 3), (" .", 3, 3), (" nie.", 3, 4)], words);
    }

    [Fact]
    public void WordTimingsStartASubMillisecondOverlapAtThePreviousEndAndRejectALongerOne()
    {
        // From "Dziady, część III": " Mój" started 0.27 ms before " DUCH" ended; whole-millisecond validation had accepted it.
        AlignedWord[] words = [new(" DUCH", 1, 5771.483909), new(" Mój", 5771.483636, 5772)];
        var encoded = System.Text.Encoding.UTF8.GetString(BookTimings.EncodeWords(words, "DUCH Mój", "chapter-001", new string('a', 64), 6000));
        Assert.Contains("5771.483909", encoded);
        Assert.DoesNotContain("5771.483636", encoded);
        AlignedWord[] longer = [new(" DUCH", 1, 5771.5), new(" Mój", 5771.4, 5772)];
        Assert.Equal("INVALID_TIMINGS", Assert.Throws<CloudException>(() =>
            BookTimings.EncodeWords(longer, "DUCH Mój", "chapter-001", new string('a', 64), 6000)).Code);
    }

    [Fact]
    public void EngineRepairLeavesRecordsWithSeveralSpokenTokensWhole()
    {
        var spoken = JsonNode.Parse(Raw([new(" Tak jest.", 0, 2)]).GetRawText())!.AsObject();
        Assert.Same(spoken, AlignmentWordRepair.SplitMergedWords(spoken));
        var plain = JsonNode.Parse(Raw([new(" Tak", 0, 1), new(" jest.", 1, 2)]).GetRawText())!.AsObject();
        Assert.Same(plain, AlignmentWordRepair.SplitMergedWords(plain));
    }

    private static JsonElement Raw(AlignedWord[] words) => JsonSerializer.SerializeToElement(new
    {
        segments = new[] { new { words = words.Select(word => new { word = word.Word, start = word.Start, end = word.End }) } },
    });
}
