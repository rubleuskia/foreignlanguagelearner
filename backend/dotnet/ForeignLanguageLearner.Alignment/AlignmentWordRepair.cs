using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Alignment;

/// <summary>Remove complete timing records for extra adjacent repetitions, only when the source proves them redundant.</summary>
public static class AlignmentWordRepair
{
    public static JsonObject RemoveEngineDuplicates(JsonObject raw, string normalizedText)
    {
        if (raw["segments"] is not JsonArray segments) return raw;
        var blocks = segments.OfType<JsonObject>().ToArray();
        if (blocks.Length != segments.Count || blocks.Any(block => block["words"] is not JsonArray)) return raw;
        var records = blocks.SelectMany(block => block["words"]!.AsArray()).OfType<JsonObject>().ToArray();
        if (records.Length != blocks.Sum(block => block["words"]!.AsArray().Count) || records.Any(word => word["word"] is not JsonValue value || !value.TryGetValue<string>(out _))) return raw;

        var tokens = new List<(string Token, int Owner)>();
        for (var index = 0; index < records.Length; index++)
        {
            var text = BookTimings.Clean(records[index]["word"]!.GetValue<string>());
            tokens.AddRange(text.Split(' ', StringSplitOptions.RemoveEmptyEntries).Select(token => (token, index)));
        }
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
            BookTimings.Clean(string.Concat(records.Where((_, index) => !removed.Contains(index)).Select(word => word["word"]!.GetValue<string>()))) != normalizedText)
            return raw;

        var corrected = raw.DeepClone().AsObject();
        var duplicates = new JsonArray();
        var fixedSegments = new JsonArray();
        var recordIndex = 0;
        foreach (var segment in blocks)
        {
            var kept = new JsonArray();
            foreach (var word in segment["words"]!.AsArray().OfType<JsonObject>())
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
}
