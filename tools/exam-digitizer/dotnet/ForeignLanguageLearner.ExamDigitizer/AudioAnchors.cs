using System.Globalization;
using System.Text;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static partial class AudioAnchors
{
    internal sealed record Word(string Token, double Start, double End);
    /// <summary>A located anchor phrase, recorded as occurrence evidence; the last-token fields exist for end anchors only.</summary>
    internal sealed record Match(
        [property: JsonPropertyName("start")] double Start,
        [property: JsonPropertyName("end")] double End,
        [property: JsonPropertyName("score")] double Score,
        [property: JsonPropertyName("observed_text")] string ObservedText,
        [property: JsonPropertyName("reference_text")] string ReferenceText,
        [property: JsonPropertyName("match_policy")] string MatchPolicy,
        [property: JsonPropertyName("first_token_exact")] bool FirstTokenExact,
        [property: JsonPropertyName("full_anchor_threshold")] double FullAnchorThreshold,
        [property: JsonPropertyName("last_token_exact"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] bool? LastTokenExact,
        [property: JsonPropertyName("last_token_gate_required"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] bool? LastTokenGateRequired);

    public static IReadOnlyList<AudioTask> Locate(ListeningReference reference, WordSegments transcription, int duration)
    {
        var words = Words(transcription);
        var tasks = new List<AudioTask>();
        var previousEnd = 0;
        foreach (var task in reference.TaskList)
        {
            Validate(task);
            var count = task.Expected;
            if (count < 1) throw new InvalidDataException("Expected occurrence count must be a positive integer");
            var starts = Find(words, ReferenceTask.Required(task.StartAnchor, "start_anchor"), count);
            var ends = Find(words, ReferenceTask.Required(task.EndAnchor, "end_anchor"), count, requireLastToken: true);
            var occurrences = new List<AudioOccurrence>();
            var label = task.Label;
            if (!Label().IsMatch(label)) throw new InvalidDataException($"Invalid listening task label: {label}");
            for (var index = 0; index < count; index++)
            {
                var start = starts[index];
                var end = ends[index];
                if (start.Start < 0 || start.Start > start.End || start.End > end.End || end.End > duration / 1000d)
                    throw new InvalidDataException($"Task {label} anchors exceed original audio bounds");
                var first = Math.Max(0, Milliseconds(start.Start) - 750);
                var last = Math.Min(duration, Milliseconds(end.End) + 750);
                if (first < previousEnd || last - first < 3000 || last - first > duration)
                    throw new InvalidDataException($"Unusable or unordered task {label} interval");
                previousEnd = last;
                occurrences.Add(new AudioOccurrence
                {
                    Id = $"listening-{label}-{index + 1}", SourceId = "audio", StartMs = first, EndMs = last, Role = index == 0 ? "primary" : "repeat",
                    Coverage = "published_passage_including_example_excluding_instructions",
                    Method = "asr_text_anchors_then_existing_forced_aligner", ReviewStatus = "requires_listening_review",
                    Evidence = new OccurrenceEvidence { StartAnchor = start, EndAnchor = end },
                });
            }
            tasks.Add(new AudioTask { TaskLabel = label, SourceRefs = ExamJson.OrNull(task.SourceRefs), Occurrences = occurrences });
        }
        return tasks;
    }

    public static Match[] Find(Word[] words, string phrase, int count, double threshold = 0.75, bool requireLastToken = false)
    {
        var expected = Tokens(phrase);
        if (expected.Length < 3) throw new InvalidDataException("Anchors need at least three words");
        var joined = string.Concat(expected);
        var actual = words.Select(word => word.Token).ToArray();
        var firstRatios = new Dictionary<string, double>(StringComparer.Ordinal);
        var lastRatios = new Dictionary<string, double>(StringComparer.Ordinal);
        var candidates = new List<Match>();
        for (var start = 0; start < actual.Length; start++)
        {
            var token = actual[start];
            var firstExact = token == expected[0];
            if (!firstExact && WordScore(token, expected[0], firstRatios) < 0.66) continue;
            Match? best = null;
            for (var length = Math.Max(3, expected.Length - 2); length <= expected.Length + 2 && start + length <= actual.Length; length++)
            {
                var end = start + length;
                var excerpt = actual.AsSpan(start, length).ToArray();
                var concatenated = joined.EnumerateRunes().Count() >= 16 && joined == string.Concat(excerpt);
                var lastExact = actual[end - 1] == expected[^1];
                if (requireLastToken && !concatenated && !lastExact && WordScore(actual[end - 1], expected[^1], lastRatios) < 0.66) continue;
                var score = concatenated ? 1 : SequenceRatio(expected, excerpt);
                if (best is not null && score <= best.Score) continue;
                var policy = concatenated ? "exact_concatenated_tokens" : requireLastToken
                    ? "token_sequence_with_endpoint_typo_gates" : "token_sequence_with_first_token_typo_gate";
                best = new Match(words[start].Start, words[end - 1].End, score, string.Join(' ', excerpt), phrase, policy,
                    firstExact, threshold, requireLastToken ? lastExact : null, requireLastToken ? true : null);
            }
            if (best is not null && best.Score >= threshold) candidates.Add(best);
        }
        var selected = new List<Match>();
        foreach (var candidate in candidates.OrderByDescending(row => row.Score).ThenByDescending(row => row.FirstTokenExact))
            if (selected.All(old => Math.Abs(candidate.Start - old.Start) > 20 && (candidate.End <= old.Start || old.End <= candidate.Start)))
                selected.Add(candidate);
        if (selected.Count != count) throw new InvalidDataException($"Anchor {phrase}: expected {count} occurrences, found {selected.Count} above {threshold}; review recognition");
        return selected.OrderBy(row => row.Start).ToArray();
    }

    public static void Validate(ReferenceTask task)
    {
        var source = ReferenceTask.Required(task.Text, "text");
        foreach (var normalization in task.SearchOnlyNormalizations ?? [])
        {
            var prefix = normalization.SourcePrefix ?? "";
            var replacement = normalization.SearchPrefix ?? "";
            if (normalization.Type != "printed_number_spoken_words" ||
                normalization.SourceTextUnchanged != true ||
                normalization.RawRecognitionUnchanged != true ||
                prefix.Length == 0 || !prefix.All(char.IsDigit) || Tokens(replacement).Length == 0 ||
                !source.StartsWith(prefix, StringComparison.Ordinal) || (source.Length > prefix.Length && char.IsLetterOrDigit(source[prefix.Length])))
                throw new InvalidDataException("Invalid search-only source number normalization");
            source = replacement + source[prefix.Length..];
        }
        var original = Tokens(source);
        if (original.Length == 0) throw new InvalidDataException("A task needs its source text before locating audio");
        foreach (var side in new[] { "start", "end" })
        {
            var proposed = Tokens(ReferenceTask.Required(side == "start" ? task.StartAnchor : task.EndAnchor, $"{side}_anchor"));
            if (proposed.Length == 0 || proposed.Length > original.Length ||
                !proposed.SequenceEqual(side == "start" ? original.Take(proposed.Length) : original.TakeLast(proposed.Length)))
                throw new InvalidDataException($"Task {task.Label} {side} anchor is not a source {(side == "start" ? "prefix" : "suffix")}");
        }
    }

    internal static int Milliseconds(double seconds) => checked((int)Math.Round(seconds * 1000));

    private static Word[] Words(WordSegments recognition)
    {
        var words = new List<Word>();
        foreach (var word in recognition.Words)
        {
            var start = word.Time("start");
            var end = word.Time("end");
            if (start < 0 || end < start || !double.IsFinite(start) || !double.IsFinite(end))
                throw new InvalidDataException("Recognition contains invalid word timestamps");
            words.AddRange(Tokens(word.Text).Select(token => new Word(token, start, end)));
        }
        return words.ToArray();
    }

    private static string[] Tokens(string text)
    {
        var folded = new StringBuilder();
        foreach (var rune in text.Normalize(NormalizationForm.FormD).ToLowerInvariant().EnumerateRunes())
            if (Rune.GetUnicodeCategory(rune) is not (UnicodeCategory.NonSpacingMark or UnicodeCategory.EnclosingMark))
                folded.Append(rune.Value == 'ł' ? "l" : rune.Value == 'ß' ? "ss" : rune.ToString());
        return Token().Matches(folded.ToString()).Select(match => match.Value).ToArray();
    }

    private static double WordScore(string actual, string expected, Dictionary<string, double> cache)
    {
        if (!cache.TryGetValue(actual, out var score))
            cache[actual] = score = SequenceRatio(expected.EnumerateRunes().ToArray(), actual.EnumerateRunes().ToArray());
        return score;
    }

    private static double SequenceRatio<T>(T[] left, T[] right)
    {
        var equal = EqualityComparer<T>.Default;
        var ranges = new Stack<(int A, int EndA, int B, int EndB)>();
        ranges.Push((0, left.Length, 0, right.Length));
        var matched = 0;
        while (ranges.TryPop(out var range))
        {
            var longest = 0;
            var startA = range.A;
            var startB = range.B;
            var prior = new int[right.Length + 1];
            for (var a = range.A; a < range.EndA; a++)
            {
                var next = new int[right.Length + 1];
                for (var b = range.B; b < range.EndB; b++)
                {
                    if (!equal.Equals(left[a], right[b])) continue;
                    var length = next[b + 1] = prior[b] + 1;
                    if (length <= longest) continue;
                    longest = length;
                    startA = a - length + 1;
                    startB = b - length + 1;
                }
                prior = next;
            }
            if (longest == 0) continue;
            matched += longest;
            if (range.A < startA && range.B < startB) ranges.Push((range.A, startA, range.B, startB));
            if (startA + longest < range.EndA && startB + longest < range.EndB)
                ranges.Push((startA + longest, range.EndA, startB + longest, range.EndB));
        }
        return 2d * matched / (left.Length + right.Length);
    }

    [GeneratedRegex(@"[\p{L}\p{N}_]+", RegexOptions.CultureInvariant)]
    private static partial Regex Token();

    [GeneratedRegex(@"\A[\p{L}\p{N}]+\z", RegexOptions.CultureInvariant)]
    private static partial Regex Label();
}
