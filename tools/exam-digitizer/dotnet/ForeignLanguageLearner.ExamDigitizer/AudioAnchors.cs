using ForeignLanguageLearner.Exams.Packages;
using System.Globalization;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.Exams.Packages.ExamPackageValidation;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static partial class AudioAnchors
{
    internal sealed record Word(string Token, double Start, double End);
    internal sealed record Match(double Start, double End, double Score, string ObservedText, string ReferenceText,
        string MatchPolicy, bool FirstTokenExact, double FullAnchorThreshold, bool? LastTokenExact, bool? LastTokenGateRequired)
    {
        public JsonObject Record()
        {
            var value = PackageFiles.Node(this).AsObject();
            if (LastTokenExact is null)
            {
                value.Remove("last_token_exact");
                value.Remove("last_token_gate_required");
            }
            return value;
        }
    }

    public static JsonArray Locate(JsonObject reference, JsonObject transcription, int duration)
    {
        var words = Words(transcription);
        var tasks = new JsonArray();
        var previousEnd = 0;
        foreach (var task in Objects(reference, "tasks"))
        {
            Validate(task);
            var count = Number(task, "expected_occurrences");
            if (count < 1) throw new InvalidDataException("Expected occurrence count must be a positive integer");
            var starts = Find(words, Text(task, "start_anchor"), count);
            var ends = Find(words, Text(task, "end_anchor"), count, requireLastToken: true);
            var occurrences = new JsonArray();
            var label = Text(task, "task_label");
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
                occurrences.Add(new JsonObject
                {
                    ["id"] = $"listening-{label}-{index + 1}", ["source_id"] = "audio", ["start_ms"] = first, ["end_ms"] = last,
                    ["role"] = index == 0 ? "primary" : "repeat",
                    ["coverage"] = "published_passage_including_example_excluding_instructions",
                    ["method"] = "asr_text_anchors_then_existing_forced_aligner", ["review_status"] = "requires_listening_review",
                    ["evidence"] = new JsonObject { ["start_anchor"] = start.Record(), ["end_anchor"] = end.Record() },
                });
            }
            tasks.Add(new JsonObject { ["task_label"] = label, ["source_refs"] = task["source_refs"]?.DeepClone(), ["occurrences"] = occurrences });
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

    public static void Validate(JsonObject task)
    {
        var source = Text(task, "text");
        foreach (var normalization in Objects(task, "search_only_normalizations"))
        {
            var prefix = Optional(normalization, "source_prefix") ?? "";
            var replacement = Optional(normalization, "search_prefix") ?? "";
            if (Optional(normalization, "type") != "printed_number_spoken_words" ||
                normalization["source_text_unchanged"]?.GetValueKind() != JsonValueKind.True ||
                normalization["raw_recognition_unchanged"]?.GetValueKind() != JsonValueKind.True ||
                prefix.Length == 0 || !prefix.All(char.IsDigit) || Tokens(replacement).Length == 0 ||
                !source.StartsWith(prefix, StringComparison.Ordinal) || (source.Length > prefix.Length && char.IsLetterOrDigit(source[prefix.Length])))
                throw new InvalidDataException("Invalid search-only source number normalization");
            source = replacement + source[prefix.Length..];
        }
        var original = Tokens(source);
        if (original.Length == 0) throw new InvalidDataException("A task needs its source text before locating audio");
        foreach (var side in new[] { "start", "end" })
        {
            var proposed = Tokens(Text(task, $"{side}_anchor"));
            if (proposed.Length == 0 || proposed.Length > original.Length ||
                !proposed.SequenceEqual(side == "start" ? original.Take(proposed.Length) : original.TakeLast(proposed.Length)))
                throw new InvalidDataException($"Task {Text(task, "task_label")} {side} anchor is not a source {(side == "start" ? "prefix" : "suffix")}");
        }
    }

    internal static int Milliseconds(double seconds) => checked((int)Math.Round(seconds * 1000));

    private static Word[] Words(JsonObject recognition)
    {
        var words = new List<Word>();
        foreach (var word in Objects(recognition, "segments").SelectMany(segment => Objects(segment, "words")))
        {
            var start = ReadTime(word, "start");
            var end = ReadTime(word, "end");
            if (start < 0 || end < start || !double.IsFinite(start) || !double.IsFinite(end))
                throw new InvalidDataException("Recognition contains invalid word timestamps");
            words.AddRange(Tokens(Text(word, "word")).Select(token => new Word(token, start, end)));
        }
        return words.ToArray();
    }

    internal static double ReadTime(JsonObject value, string name) =>
        double.TryParse(Optional(value, name), CultureInfo.InvariantCulture, out var time) ? time : throw new InvalidDataException($"Invalid timestamp {name}");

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
