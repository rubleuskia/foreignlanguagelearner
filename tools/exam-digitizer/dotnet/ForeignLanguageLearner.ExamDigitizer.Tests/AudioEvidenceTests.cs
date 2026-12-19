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
        var task = new ReferenceTask
        {
            TaskLabel = "I", StartAnchor = "tekst ma początek", EndAnchor = "ma swój koniec",
            Text = "Pierwszy tekst ma początek. Ten tekst ma swój koniec.",
        };
        Assert.Throws<InvalidDataException>(() => AudioAnchors.Validate(task));
        AudioAnchors.Validate(task with { StartAnchor = "Pierwszy tekst ma początek" });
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
        Assert.Equal("passed", measured.Status);
        Assert.All(measured.Probes, probe =>
        {
            Assert.Equal(1, probe.Correlation);
            Assert.Equal(154, probe.RepeatLocalStartMs - probe.PrimaryLocalStartMs);
        });
        Assert.Equal("requires_review", AudioVerification.Compare(primary, repeat[..(10 * rate)]).Status);
        Assert.Equal("requires_review", AudioVerification.Compare(primary, new double[30 * rate]).Status);
    }

    private static AudioAnchors.Word[] Words(string text, int offset) => text.Split(' ').Select((token, index) =>
        new AudioAnchors.Word(token, offset + index, offset + index + 0.5)).ToArray();
}
