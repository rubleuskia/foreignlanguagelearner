using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>
/// Reads review states already recorded in a package (decision 4): turns flags, section statuses,
/// key interpretations, unresolved AI-source notes and audio review states into system notes and
/// a compact summary for the dashboard. Tolerates older package shapes: it only reads.
/// </summary>
public static class PackageSummary
{
    private static readonly string[] SectionIds = ["listening", "reading", "grammar", "writing", "speaking"];

    public static JsonArray SystemNotes(JsonObject exam, JsonObject? audio, JsonObject? qualityReport = null)
    {
        var notes = new List<JsonObject>();
        var sectionIds = Objects(exam, "sections").Select(section => Str(section, "id")).OfType<string>().ToHashSet(StringComparer.Ordinal);
        string Target(FlagDescription flag) => flag.Section is { } id && sectionIds.Contains(id) ? $"section:{id}" : "exam";
        void Add(string target, FlagDescription flag, string source, string? description = null) => notes.Add(new JsonObject
        {
            ["target"] = target, ["code"] = flag.Code, ["severity"] = flag.Severity, ["title"] = flag.Title,
            ["description"] = description ?? flag.Description, ["source"] = source,
        });

        var review = exam["review"] as JsonObject ?? [];
        foreach (var code in StringsOf(review["quality_flags"]))
            Add(Target(FlagCodes.Flag(code)), FlagCodes.Flag(code), "review.quality_flags");
        foreach (var pending in review["pending"] as JsonArray ?? [])
        {
            var code = pending is JsonValue value && value.TryGetValue<string>(out var text) ? text : pending?["code"]?.ToString() ?? pending?.ToJsonString() ?? "";
            Add(Target(FlagCodes.Flag(code)), FlagCodes.Flag(code), "review.pending");
        }
        foreach (var issue in review["source_issues"] as JsonArray ?? [])
        {
            var text = issue is JsonValue value && value.TryGetValue<string>(out var plain) ? plain : issue?["note"]?.ToString() ?? issue?["text"]?.ToString() ?? issue?.ToJsonString();
            if (text is null) continue;
            notes.Add(new JsonObject { ["target"] = "exam", ["code"] = "source_issue", ["severity"] = FlagCodes.Info, ["title"] = "Особенность оригинала", ["description"] = text, ["source"] = "review.source_issues" });
        }
        if (exam["session"]?["date_provenance_note"]?.ToString() is { Length: > 0 } provenance)
            notes.Add(new JsonObject { ["target"] = "exam", ["code"] = "session_date_provenance", ["severity"] = FlagCodes.Info, ["title"] = "Расхождение дат сессии", ["description"] = provenance, ["source"] = "session.date_provenance_note" });

        foreach (var section in Objects(exam, "sections"))
        {
            var sectionTarget = $"section:{Str(section, "id")}";
            if (Str(section, "status") is { } status && status != "ready")
                Add(sectionTarget, FlagCodes.SectionStatus(status), "section.status", Str(section, "note") is { Length: > 0 } note ? $"{FlagCodes.SectionStatus(status).Description} {note}" : null);
            if (Str(section, "max_score_source_status") is { } maximum)
                notes.Add(new JsonObject { ["target"] = sectionTarget, ["code"] = maximum, ["severity"] = FlagCodes.Info, ["title"] = "Максимум баллов", ["description"] = FlagCodes.MaxScoreSourceTitle(maximum), ["source"] = "section.max_score_source_status" });
            foreach (var task in Objects(section, "tasks"))
            {
                foreach (var unresolved in task["ai_assessment"]?["prompt_verification"]?["unresolved_source_notes"] as JsonArray ?? [])
                {
                    var itemId = unresolved?["item_id"]?.ToString();
                    notes.Add(new JsonObject
                    {
                        ["target"] = itemId is null ? $"task:{Str(task, "id")}" : $"item:{itemId}", ["code"] = "unresolved_source_note",
                        ["severity"] = FlagCodes.Warning, ["title"] = "Нерешённое место ключа (AI)",
                        ["description"] = unresolved?["note"]?.ToString() ?? unresolved?.ToJsonString() ?? "", ["source"] = "ai_assessment.prompt_verification",
                    });
                }
                foreach (var item in Objects(task, "items"))
                    if (item["grading"]?["rubric"] is JsonObject rubric && Str(rubric, "interpretation_status") is { } interpretation)
                        Add($"item:{Str(item, "id")}", FlagCodes.Interpretation(interpretation), "grading.rubric.interpretation_status");
            }
        }

        var audioStatus = Str(audio, "review_status") ?? qualityReport?["audio"]?["review_status"]?.ToString();
        if (audioStatus is not null && sectionIds.Contains("listening"))
            Add("section:listening", FlagCodes.AudioStatus(audioStatus), "audio.review_status");
        foreach (var task in Objects(audio, "tasks"))
        {
            var pending = Objects(task, "occurrences").Count(occurrence => Str(occurrence, "review_status") is { } state && state != "human_reviewed");
            if (pending > 0 && Str(task, "task_label") is { } label)
                notes.Add(new JsonObject
                {
                    ["target"] = $"audio:{label}", ["code"] = "occurrence_review_pending", ["severity"] = FlagCodes.Info,
                    ["title"] = "Фрагменты без проверки слухом", ["description"] = $"Фрагментов без проверки: {pending}.", ["source"] = "audio.tasks.occurrences",
                });
        }
        return new JsonArray(notes.OrderBy(note => FlagCodes.Rank(note["severity"]!.ToString())).ToArray<JsonNode?>());
    }

    /// <summary>Dashboard summary of one package: header, review, sections, counters, audio.</summary>
    public static JsonObject Build(JsonObject exam, JsonObject? audio, JsonObject? qualityReport = null)
    {
        var notes = SystemNotes(exam, audio, qualityReport).Select(node => node!.AsObject()).ToArray();
        var review = exam["review"] as JsonObject ?? [];
        var interactive = StringsOf(exam["interactive_section_ids"]).ToHashSet(StringComparer.Ordinal);
        var taskSection = new Dictionary<string, string>(StringComparer.Ordinal);
        var itemSection = new Dictionary<string, string>(StringComparer.Ordinal);
        int items = 0, manual = 0, ai = 0, ambiguous = 0;
        var sections = new JsonArray();
        foreach (var section in Objects(exam, "sections"))
        {
            var id = Str(section, "id") ?? "";
            var tasks = Objects(section, "tasks").ToArray();
            var sectionItems = tasks.SelectMany(task => Objects(task, "items")).ToArray();
            foreach (var task in tasks) taskSection[Str(task, "id") ?? ""] = id;
            foreach (var item in sectionItems)
            {
                itemSection[Str(item, "id") ?? ""] = id;
                items++;
                switch (Str(item["grading"] as JsonObject, "mode"))
                {
                    case "manual": manual++; break;
                    case "ai_stub": ai++; break;
                }
                if (item["grading"]?["rubric"]?["interpretation_status"]?.ToString() == "needs_review") ambiguous++;
            }
            sections.Add(new JsonObject
            {
                ["id"] = id, ["title"] = Str(section, "title"), ["status"] = Str(section, "status"), ["note"] = Str(section, "note"),
                ["max_score_source_status"] = Str(section, "max_score_source_status"), ["interactive"] = interactive.Contains(id),
                ["task_count"] = tasks.Length, ["item_count"] = sectionItems.Length,
            });
        }
        string? SectionOf(string target)
        {
            var (kind, id) = target.IndexOf(':') is var colon and > 0 ? (target[..colon], target[(colon + 1)..].Split('#')[0]) : (target, "");
            return kind switch
            {
                "section" => id,
                "task" => taskSection.GetValueOrDefault(id),
                "item" => itemSection.GetValueOrDefault(id),
                "audio" => "listening",
                _ => null,
            };
        }
        foreach (var row in sections.Select(node => node!.AsObject()))
        {
            var mine = notes.Where(note => SectionOf(note["target"]!.ToString()) == row["id"]!.ToString()).ToArray();
            row["blockers"] = mine.Count(note => note["severity"]!.ToString() == FlagCodes.Blocker);
            row["warnings"] = mine.Count(note => note["severity"]!.ToString() == FlagCodes.Warning);
        }
        var state = Str(review, "state") ?? Str(review, "status");
        return new JsonObject
        {
            ["exam_id"] = Str(exam, "id"), ["title"] = Str(exam, "title"), ["level"] = Str(exam, "level"),
            ["audience"] = Str(exam, "audience"), ["session"] = exam["session"]?.DeepClone(),
            ["review"] = new JsonObject
            {
                ["state"] = state, ["state_title"] = FlagCodes.ReviewStateTitle(state),
                ["ready_for_import"] = review["ready_for_import"]?.GetValueKind() == System.Text.Json.JsonValueKind.True,
                ["human_listening_review_performed"] = review["human_listening_review_performed"]?.GetValueKind() == System.Text.Json.JsonValueKind.True,
                ["flags"] = new JsonArray(notes.Where(note => note["source"]!.ToString() is "review.quality_flags" or "review.pending")
                    .Select(note => (JsonNode)new JsonObject { ["code"] = note["code"]!.DeepClone(), ["severity"] = note["severity"]!.DeepClone(), ["title"] = note["title"]!.DeepClone() }).ToArray()),
            },
            ["sections"] = sections,
            ["counts"] = new JsonObject
            {
                ["items"] = items, ["manual"] = manual, ["ai"] = ai, ["ambiguous"] = ambiguous,
                ["unresolved_source_notes"] = notes.Count(note => note["code"]!.ToString() == "unresolved_source_note"),
                ["system_blockers"] = notes.Count(note => note["severity"]!.ToString() == FlagCodes.Blocker),
                ["system_warnings"] = notes.Count(note => note["severity"]!.ToString() == FlagCodes.Warning),
            },
            ["audio"] = new JsonObject
            {
                ["review_status"] = Str(audio, "review_status") ?? qualityReport?["audio"]?["review_status"]?.ToString(),
                ["task_count"] = Objects(audio, "tasks").Count(),
            },
        };
    }

    public static IEnumerable<string> KnownSections => SectionIds;

    public static IEnumerable<JsonObject> Objects(JsonObject? row, string field) =>
        (row?[field] as JsonArray ?? []).OfType<JsonObject>();
    public static IEnumerable<string> StringsOf(JsonNode? node) =>
        (node as JsonArray ?? []).OfType<JsonValue>().Select(value => value.TryGetValue<string>(out var text) ? text : null).OfType<string>();
    public static string? Str(JsonObject? row, string field) =>
        row?[field] is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;
}
