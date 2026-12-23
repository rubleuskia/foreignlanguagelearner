using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Alignment;

/// <summary>Remove complete timing records for extra adjacent repetitions, only when the source proves them redundant.</summary>
public static class AlignmentWordRepair
{
    /// <summary>
    /// Returns <paramref name="raw"/> itself when nothing is proven redundant, otherwise a corrected copy. The decision is made on
    /// the typed <see cref="EngineAlignment"/> view; the copy is edited as a JSON tree because the engine document is opaque output
    /// whose other fields (segment ids, probabilities, guidance) must reach <c>alignment.json</c> unchanged.
    /// </summary>
    public static JsonObject RemoveEngineDuplicates(JsonObject raw, string normalizedText)
    {
        var view = EngineAlignment.Read(raw);
        if (view.Segments is not { } blocks || blocks.Any(block => block?.Words is null)) return raw;
        var records = blocks.SelectMany(block => block!.Words!).ToArray();
        if (records.Any(word => word?.Word is null)) return raw;
        var words = records.Select(word => word!.Word!).ToArray();

        var tokens = new List<(string Token, int Owner)>();
        for (var index = 0; index < words.Length; index++)
            tokens.AddRange(BookTimings.Clean(words[index]).Split(' ', StringSplitOptions.RemoveEmptyEntries).Select(token => (token, index)));
        var expected = normalizedText.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        if (tokens.Count <= expected.Length) return raw;
        var removed = new HashSet<int>();
        var next = 0;
        var retained = new HashSet<int>();
        for (var index = 0; index < tokens.Count; index++)
        {
            var (token, owner) = tokens[index];
            if (next < expected.Length && token == expected[next])
            {
                next++;
                retained.Add(owner);
            }
            else
            {
                var duplicate = index > 0 && token == tokens[index - 1].Token ||
                    index + 1 < tokens.Count && token == tokens[index + 1].Token;
                if (!duplicate) return raw;
                removed.Add(owner);
            }
        }
        if (next != expected.Length || removed.Count == 0 || removed.Overlaps(retained) ||
            BookTimings.Clean(string.Concat(words.Where((_, index) => !removed.Contains(index)))) != normalizedText)
            return raw;

        // The view proved that every segment is an object with a words array of word objects, in this order.
        var corrected = raw.DeepClone().AsObject();
        var duplicates = new JsonArray();
        var fixedSegments = new JsonArray();
        var recordIndex = 0;
        foreach (var segment in raw["segments"]!.AsArray().Select(node => node!.AsObject()))
        {
            var kept = new JsonArray();
            foreach (var word in segment["words"]!.AsArray().Select(node => node!.AsObject()))
            {
                var copy = word.DeepClone().AsObject();
                if (removed.Contains(recordIndex))
                {
                    copy["original_index"] = recordIndex;
                    duplicates.Add(copy);
                }
                else kept.Add(copy);
                recordIndex++;
            }
            if (kept.Count == 0) continue;
            var newSegment = segment.DeepClone().AsObject();
            newSegment["words"] = kept;
            newSegment["text"] = string.Concat(kept.Select(word => word!["word"]!.GetValue<string>()));
            fixedSegments.Add(newSegment);
        }
        corrected["engine_duplicate_words"] = duplicates;
        corrected["segments"] = fixedSegments;
        return corrected;
    }

    /// <summary>
    /// Splits engine records that hold more than one text token. Stable-ts merges a free-standing punctuation token into its neighbour
    /// (" - cztery" for the source "- cztery"), which leaves one record for two tokens and fails the one-record-per-token word timings.
    /// It also returns runs of punctuation as one record (" - ." or " ( ”"). A record is split only when at most one of its tokens contains
    /// a letter or digit: that token, or the first token of a punctuation-only record, keeps the record's times, and every other token
    /// becomes a zero-duration record at the record's start (before the kept token) or end (after it). Speech timing is never shared out
    /// between words. The concatenated text is unchanged. Returns <paramref name="raw"/> itself when nothing is split.
    /// </summary>
    public static JsonObject SplitMergedWords(JsonObject raw)
    {
        var view = EngineAlignment.Read(raw);
        if (view.Segments is not { } blocks || blocks.Any(block => block?.Words is null)) return raw;
        var records = blocks.SelectMany(block => block!.Words!).ToArray();
        if (!records.Any(word => Splittable(word) is not null)) return raw;

        // The view proved that every segment is an object with a words array; records are edited as JSON to keep their other fields.
        var corrected = raw.DeepClone().AsObject();
        var split = new JsonArray();
        var recordIndex = 0;
        foreach (var segment in corrected["segments"]!.AsArray().Select(node => node!.AsObject()))
        {
            var words = new JsonArray();
            foreach (var word in segment["words"]!.AsArray().Select(node => node!.AsObject()))
            {
                var record = records[recordIndex];
                if (Splittable(record) is not { } tokens)
                {
                    words.Add(word.DeepClone());
                    recordIndex++;
                    continue;
                }
                var spoken = Math.Max(0, Array.FindIndex(tokens, IsSpoken));
                for (var index = 0; index < tokens.Length; index++)
                {
                    var copy = word.DeepClone().AsObject();
                    copy["word"] = " " + tokens[index];
                    if (index != spoken)
                    {
                        var at = index < spoken ? record!.Start!.Value : record!.End!.Value;
                        copy["start"] = at;
                        copy["end"] = at;
                    }
                    words.Add(copy);
                }
                var original = word.DeepClone().AsObject();
                original["original_index"] = recordIndex++;
                split.Add(original);
            }
            segment["words"] = words;
        }
        corrected["engine_split_words"] = split;
        return corrected;
    }

    /// <summary>The tokens of a record that <see cref="SplitMergedWords"/> splits, or null when it stays whole.</summary>
    private static string[]? Splittable(EngineWord? word)
    {
        if (word is not { Word: { } text, Start: { } start, End: { } end } || !double.IsFinite(start) || !double.IsFinite(end) || end < start) return null;
        var tokens = BookTimings.Clean(text).Split(' ', StringSplitOptions.RemoveEmptyEntries);
        return tokens.Length > 1 && tokens.Count(IsSpoken) <= 1 ? tokens : null;
    }

    private static bool IsSpoken(string token) => token.Any(char.IsLetterOrDigit);
}
