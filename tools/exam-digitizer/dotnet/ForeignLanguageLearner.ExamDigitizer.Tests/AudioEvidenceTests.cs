using System.Text.Json.Nodes;
using Xunit;

namespace ForeignLanguageLearner.ExamDigitizer.Tests;

public sealed class AudioEvidenceTests
{
    [Fact]
    public void FuzzyAnchorsKeepSeparateRepeatsAndRejectMissingPassages()
    {
        const string phrase = "treningi są dobre dla zawodowców";
        var observed = Words("treningi sa dobry dla zawodowcow", 10).Concat(Words("treningi sa dobre dla zawodowcow", 90)).ToArray();
        var matched = AudioAnchors.Find(observed, phrase, 2);
        Assert.Equal(new double[] { 10, 90 }, matched.Select(row => row.Start));
        Assert.Equal(phrase, matched[0].ReferenceText);
        Assert.Throws<InvalidDataException>(() => AudioAnchors.Find(observed, phrase, 3));
    }

    [Fact]
    public void AnchorsRejectMissingFinalWordsAndAcceptAnExactAsrWordSplit()
    {
        const string ending = "ten fragment jest bardzo dlugi i konczy sie bezpiecznie";
        Assert.Throws<InvalidDataException>(() => AudioAnchors.Find(Words("ten fragment jest bardzo dlugi i konczy sie bardzo", 0), ending, 1, requireLastToken: true));
        var split = AudioAnchors.Find(Words("ostatni fragment konczy sie autobusow y", 10), "ostatni fragment konczy sie autobusowy", 1, requireLastToken: true);
        Assert.Equal("exact_concatenated_tokens", split[0].MatchPolicy);
        Assert.Equal(15.5, split[0].End);
    }

    [Fact]
    public void InteriorCluesDoNotBecomeVerifiedBoundaryAnchors()
    {
        var task = new JsonObject
        {
            ["task_label"] = "I", ["start_anchor"] = "tekst ma początek", ["end_anchor"] = "ma swój koniec",
            ["text"] = "Pierwszy tekst ma początek. Ten tekst ma swój koniec.",
        };
        Assert.Throws<InvalidDataException>(() => AudioAnchors.Validate(task));
        task["start_anchor"] = "Pierwszy tekst ma początek";
        AudioAnchors.Validate(task);
    }

    [Fact]
    public void RepeatProbesMeasureStableOffsetsWithinUnequalClipLengths()
    {
        const int rate = 8000;
        var noise = new Random(7511);
        var primary = Enumerable.Range(0, 40 * rate).Select(_ => noise.NextDouble()).ToArray();
        var repeat = new double[30 * rate];
        const int offset = 1232;
        Array.Copy(primary, 0, repeat, offset, repeat.Length - offset);
        var measured = AudioVerification.Compare(primary, repeat);
        Assert.Equal("passed", measured["status"]!.ToString());
        Assert.All(measured["probes"]!.AsArray(), probe =>
        {
            Assert.Equal(1, probe!["correlation"]!.GetValue<double>());
            Assert.Equal(154, probe["repeat_local_start_ms"]!.GetValue<int>() - probe["primary_local_start_ms"]!.GetValue<int>());
        });
        Assert.Equal("requires_review", AudioVerification.Compare(primary, repeat[..(10 * rate)])["status"]!.ToString());
        Assert.Equal("requires_review", AudioVerification.Compare(primary, new double[30 * rate])["status"]!.ToString());
    }

    private static AudioAnchors.Word[] Words(string text, int offset) => text.Split(' ').Select((token, index) =>
        new AudioAnchors.Word(token, offset + index, offset + index + 0.5)).ToArray();
}
