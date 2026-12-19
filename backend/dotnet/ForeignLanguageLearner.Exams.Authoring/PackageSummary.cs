using System.Text.Json;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>
/// Reads review states already recorded in a package (decision 4): turns flags, section statuses,
/// key interpretations, unresolved AI-source notes and audio review states into system notes and
/// a compact summary for the dashboard. Tolerates older package shapes: it only reads.
/// </summary>
/// <remarks>
/// The package documents are read as JSON trees on purpose: digitized packages of different generations record review states in
/// different shapes (a pending flag is a code or an object with <c>code</c>, a source issue is text or an object with
/// <c>note</c>/<c>text</c>), and a missing or mistyped field must not fail the dashboard. The results are typed.
/// </remarks>
public static class PackageSummary
{
    private static readonly string[] SectionIds = ["listening", "reading", "grammar", "writing", "speaking"];

    public static IReadOnlyList<SystemNote> SystemNotes(JsonObject exam, JsonObject? audio, JsonObject? qualityReport = null)
    {
        var notes = new List<SystemNote>();
        var sectionIds = Objects(exam, "sections").Select(section => Str(section, "id")).OfType<string>().ToHashSet(StringComparer.Ordinal);
        string Target(FlagDescription flag) => flag.Section is { } id && sectionIds.Contains(id) ? $"section:{id}" : "exam";
        void Add(string target, FlagDescription flag, string source, string? description = null) =>
            notes.Add(new SystemNote(target, flag.Code, flag.Severity, flag.Title, description ?? flag.Description, source));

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
            notes.Add(new SystemNote("exam", "source_issue", Severity.Info, "Особенность оригинала", text, "review.source_issues"));
        }
        if (exam["session"]?["date_provenance_note"]?.ToString() is { Length: > 0 } provenance)
            notes.Add(new SystemNote("exam", "session_date_provenance", Severity.Info, "Расхождение дат сессии", provenance, "session.date_provenance_note"));

        foreach (var section in Objects(exam, "sections"))
        {
            var sectionTarget = $"section:{Str(section, "id")}";
            if (Str(section, "status") is { } status && status != "ready")
                Add(sectionTarget, FlagCodes.SectionStatus(status), "section.status", Str(section, "note") is { Length: > 0 } note ? $"{FlagCodes.SectionStatus(status).Description} {note}" : null);
            if (Str(section, "max_score_source_status") is { } maximum)
                notes.Add(new SystemNote(sectionTarget, maximum, Severity.Info, "Максимум баллов", FlagCodes.MaxScoreSourceTitle(maximum), "section.max_score_source_status"));
            foreach (var task in Objects(section, "tasks"))
            {
                foreach (var unresolved in task["ai_assessment"]?["prompt_verification"]?["unresolved_source_notes"] as JsonArray ?? [])
                {
                    var itemId = unresolved?["item_id"]?.ToString();
                    notes.Add(new SystemNote(itemId is null ? $"task:{Str(task, "id")}" : $"item:{itemId}", "unresolved_source_note",
                        Severity.Warning, "Нерешённое место ключа (AI)", unresolved?["note"]?.ToString() ?? unresolved?.ToJsonString() ?? "",
                        "ai_assessment.prompt_verification"));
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
                notes.Add(new SystemNote($"audio:{label}", "occurrence_review_pending", Severity.Info,
                    "Фрагменты без проверки слухом", $"Фрагментов без проверки: {pending}.", "audio.tasks.occurrences"));
        }
        return notes.OrderBy(note => FlagCodes.Rank(note.Severity)).ToArray();
    }

    /// <summary>Dashboard summary of one package: header, review, sections, counters, audio.</summary>
    public static PackageSummaryDocument Build(JsonObject exam, JsonObject? audio, JsonObject? qualityReport = null)
    {
        var notes = SystemNotes(exam, audio, qualityReport);
        var review = exam["review"] as JsonObject ?? [];
        var interactive = StringsOf(exam["interactive_section_ids"]).ToHashSet(StringComparer.Ordinal);
        var taskSection = new Dictionary<string, string>(StringComparer.Ordinal);
        var itemSection = new Dictionary<string, string>(StringComparer.Ordinal);
        int items = 0, manual = 0, ai = 0, ambiguous = 0;
        var sections = new List<SectionSummary>();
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
            sections.Add(new SectionSummary
            {
                Id = id, Title = Str(section, "title"), Status = Str(section, "status"), Note = Str(section, "note"),
                MaxScoreSourceStatus = Str(section, "max_score_source_status"), Interactive = interactive.Contains(id),
                TaskCount = tasks.Length, ItemCount = sectionItems.Length, Blockers = 0, Warnings = 0,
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
        var counted = sections.Select(row =>
        {
            var mine = notes.Where(note => SectionOf(note.Target) == row.Id).ToArray();
            return row with { Blockers = mine.Count(note => note.Severity == Severity.Blocker), Warnings = mine.Count(note => note.Severity == Severity.Warning) };
        }).ToArray();
        var state = Str(review, "state") ?? Str(review, "status");
        return new PackageSummaryDocument
        {
            ExamId = Str(exam, "id"), Title = Str(exam, "title"), Level = Str(exam, "level"), Audience = Str(exam, "audience"),
            Session = Element(exam["session"]),
            Review = new PackageReview
            {
                State = state, StateTitle = FlagCodes.ReviewStateTitle(state),
                ReadyForImport = review["ready_for_import"]?.GetValueKind() == JsonValueKind.True,
                HumanListeningReviewPerformed = review["human_listening_review_performed"]?.GetValueKind() == JsonValueKind.True,
                Flags = notes.Where(note => note.Source is "review.quality_flags" or "review.pending")
                    .Select(note => new FlagReference(note.Code, note.Severity, note.Title)).ToArray(),
            },
            Sections = counted,
            Counts = new PackageCounts
            {
                Items = items, Manual = manual, Ai = ai, Ambiguous = ambiguous,
                UnresolvedSourceNotes = notes.Count(note => note.Code == "unresolved_source_note"),
                SystemBlockers = notes.Count(note => note.Severity == Severity.Blocker),
                SystemWarnings = notes.Count(note => note.Severity == Severity.Warning),
            },
            Audio = new AudioSummary(Str(audio, "review_status") ?? qualityReport?["audio"]?["review_status"]?.ToString(), Objects(audio, "tasks").Count()),
        };
    }

    /// <summary>A package field copied as it is; JSON null and absence both give null.</summary>
    public static JsonElement? Element(JsonNode? node) => node is null ? null : JsonSerializer.SerializeToElement(node);

    public static IEnumerable<string> KnownSections => SectionIds;

    public static IEnumerable<JsonObject> Objects(JsonObject? row, string field) =>
        (row?[field] as JsonArray ?? []).OfType<JsonObject>();
    public static IEnumerable<string> StringsOf(JsonNode? node) =>
        (node as JsonArray ?? []).OfType<JsonValue>().Select(value => value.TryGetValue<string>(out var text) ? text : null).OfType<string>();
    public static string? Str(JsonObject? row, string field) =>
        row?[field] is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;
}
