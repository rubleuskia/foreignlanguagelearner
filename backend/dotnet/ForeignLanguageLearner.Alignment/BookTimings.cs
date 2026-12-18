using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Alignment;

public sealed record AlignedWord(string Word, double Start, double End);
public sealed record BookCue(long Start, long End, string Text);

public static partial class BookTimings
{
    public static string Clean(string text) => Whitespace().Replace(text.Replace("\ufeff", "", StringComparison.Ordinal).Normalize(NormalizationForm.FormC), " ").Trim(' ');

    public static AlignedWord[] Read(JsonElement report) => report.Child("alignment").Array("segments").SelectMany(segment => segment.Array("words"))
        .Select(word => new AlignedWord(word.Text("word") ?? throw Bad(), Seconds(word, "start"), Seconds(word, "end"))).ToArray();

    public static void Validate(IEnumerable<BookCue> cues, double duration)
    {
        var previous = 0L;
        var any = false;
        foreach (var cue in cues)
        {
            if (cue.Start < previous || cue.End <= cue.Start || cue.End > duration * 1000 + 100) throw Bad();
            previous = cue.End;
            any = true;
        }
        if (!any) throw Bad();
    }

    public static BookCue[] ReadCues(JsonElement report) => report.Array("cues").Select(item =>
        new BookCue(item.Integer("start") ?? throw Bad(), item.Integer("end") ?? throw Bad(), item.Text("text") ?? throw Bad())).ToArray();

    public static List<BookCue> Cues(IReadOnlyList<AlignedWord> words, int maximumChars = 42, double maximumDuration = 6, double maximumGap = .8, double offset = 0)
    {
        var cues = new List<BookCue>();
        var group = new List<AlignedWord>();
        foreach (var word in words)
        {
            if (group.Count > 0 && (word.End - group[0].Start > maximumDuration || word.Start - group[^1].End > maximumGap || Lines(group.Append(word), maximumChars).Count > 2))
                Flush(false);
            group.Add(word);
            if (SentenceEnd().IsMatch(word.Word.Trim())) Flush(false);
        }
        Flush(true);
        return cues;

        void Flush(bool final)
        {
            if (group.Count == 0) return;
            var start = ToMs(group[0].Start + offset);
            var end = ToMs(group[^1].End + offset);
            if (ToMs(group[^1].End) <= ToMs(group[0].Start))
            {
                if (!final) return;
                if (cues.Count == 0) throw Bad();
                cues[^1] = cues[^1] with { Text = cues[^1].Text + " " + string.Concat(group.Select(word => word.Word)).Trim(), End = Math.Max(cues[^1].End, end) };
            }
            else cues.Add(new BookCue(start, end, string.Join('\n', Lines(group, maximumChars))));
            group.Clear();
        }
    }

    public static string Subtitle(IReadOnlyList<BookCue> cues, bool vtt = false) =>
        (vtt ? "WEBVTT\n\n" : "") + string.Join("\n\n", cues.Select((cue, index) =>
            FormattableString.Invariant($"{index + 1}\n{Timestamp(cue.Start, vtt)} --> {Timestamp(cue.End, vtt)}\n{Escape(cue.Text)}"))) + "\n";

    public static AlignedWord[] ValidateWords(JsonElement raw, string text, bool allowUntimed)
    {
        var words = raw.Array("segments").SelectMany(segment => segment.Array("words"))
            .Select(word => new AlignedWord(word.Text("word") ?? throw Bad(), Seconds(word, "start"), Seconds(word, "end"))).ToArray();
        if (words.Length == 0 || Clean(string.Concat(words.Select(word => word.Word))) != text)
            throw new CloudException("TEXT_MISMATCH");
        var previous = 0L;
        var positive = false;
        foreach (var word in words)
        {
            var start = ToMs(word.Start);
            var end = ToMs(word.End);
            if (word.Start < 0 || word.End < word.Start || start < previous || !allowUntimed && start == end) throw Bad();
            positive |= end > start;
            previous = end;
        }
        if (!positive) throw Bad();
        return words;
    }

    public static async Task WriteWords(string path, IReadOnlyList<AlignedWord> words, IReadOnlyList<BookCue> cues, string track,
        string audio, double duration, CancellationToken cancellation)
    {
        await using var input = File.OpenRead(audio);
        var audioHash = Convert.ToHexStringLower(await SHA256.HashDataAsync(input, cancellation));
        var expectedText = Clean(string.Join("\n\n", cues.Select(cue => cue.Text)));
        await File.WriteAllBytesAsync(path, EncodeWords(words, expectedText, track, audioHash, duration), cancellation);
    }

    public static byte[] EncodeWords(IReadOnlyList<AlignedWord> words, string expectedText, string track, string audioHash, double duration)
    {
        if (!double.IsFinite(duration) || duration <= 0 || !Regex.IsMatch(audioHash, "^[a-f0-9]{64}\\z"))
            throw Bad();
        expectedText = Clean(expectedText);
        var expected = expectedText.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        if (expected.Length != words.Count) throw Bad();
        var previous = 0.0;
        var output = new List<object>(words.Count);
        for (var index = 0; index < words.Count; index++)
        {
            var word = words[index];
            var token = Clean(word.Word);
            if (token.Length == 0 || token.Contains(' ') || token != expected[index] || word.Start < 0 ||
                word.End < word.Start || word.Start + .000001 < previous || word.End > duration) throw Bad();
            previous = word.End;
            output.Add(new { text = token, start = word.Start, end = word.End });
        }
        var textHash = Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(expectedText)));
        var encoded = Encoding.UTF8.GetBytes(CanonicalJson.Serialize(JsonSerializer.SerializeToElement(new
        {
            schemaVersion = 1, trackID = track, audioSHA256 = audioHash, textSHA256 = textHash, words = output,
        })));
        if (encoded.Length > 10_000_000) throw Bad();
        return encoded;
    }

    private static List<string> Lines(IEnumerable<AlignedWord> group, int maximumChars)
    {
        var lines = new List<string>();
        var line = new StringBuilder();
        var length = 0;
        foreach (var token in Clean(string.Concat(group.Select(word => word.Word))).Split(' ', StringSplitOptions.RemoveEmptyEntries))
        {
            var size = token.EnumerateRunes().Count();
            if (length > 0 && length + size + 1 > maximumChars) { lines.Add(line.ToString()); line.Clear(); length = 0; }
            if (length > 0) { line.Append(' '); length++; }
            line.Append(token);
            length += size;
        }
        if (length > 0) lines.Add(line.ToString());
        return lines;
    }

    private static string Escape(string text) => text.Replace("&", "&amp;", StringComparison.Ordinal)
        .Replace("<", "&lt;", StringComparison.Ordinal).Replace(">", "&gt;", StringComparison.Ordinal);
    public static long ToMs(double seconds) => (long)Math.Round(seconds * 1000);
    private static string Timestamp(long ms, bool vtt) => FormattableString.Invariant($"{ms / 3_600_000:00}:{ms / 60_000 % 60:00}:{ms / 1000 % 60:00}{(vtt ? '.' : ',')}{ms % 1000:000}");
    private static double Seconds(JsonElement word, string field) =>
        word.Child(field) is { ValueKind: JsonValueKind.Number } value && value.TryGetDouble(out var number) && double.IsFinite(number) ? number : throw Bad();
    private static CloudException Bad() => new("INVALID_TIMINGS");

    [GeneratedRegex(@"[\u0009-\u000d\u001c-\u001f\u0020\u0085\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+")]
    private static partial Regex Whitespace();
    [GeneratedRegex("""[.!?…][”’"»)]*$""")]
    private static partial Regex SentenceEnd();
}
