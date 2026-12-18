using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;
using static ForeignLanguageLearner.Exams.Packages.ExamPackageValidation;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static partial class PresentationAudit
{
    public static JsonObject Examine(JsonObject exam)
    {
        var sections = exam["interactive_section_ids"] is JsonArray
            ? Strings(exam, "interactive_section_ids").ToHashSet(StringComparer.Ordinal)
            : new HashSet<string>(["listening", "reading", "grammar"], StringComparer.Ordinal);
        var tasks = Objects(exam, "sections").Where(section => sections.Contains(Text(section, "id")))
            .SelectMany(section => Objects(section, "tasks")).Select(Task).ToArray();
        return new JsonObject
        {
            ["exam_id"] = Text(exam, "id"), ["revision"] = exam["revision"]?.DeepClone(),
            ["task_count"] = tasks.Length, ["item_count"] = tasks.Sum(task => Number(task, "item_count")),
            ["tasks_requiring_curation"] = tasks.Count(task => task["requires_curation"]!.GetValue<bool>()),
            ["tasks"] = new JsonArray(tasks),
        };
    }

    public static JsonObject Inventory(string root)
    {
        var packages = Directory.EnumerateDirectories(root).Select(folder => Path.Combine(folder, "exam.json"))
            .Where(File.Exists).Order(StringComparer.Ordinal).Select(file =>
            {
                var report = Examine(Read<JsonObject>(file));
                report["package"] = RealPath(Path.GetDirectoryName(file)!);
                return report;
            }).ToArray();
        var exams = packages.GroupBy(package => Text(package, "exam_id"), StringComparer.Ordinal).OrderBy(group => group.Key, StringComparer.Ordinal)
            .Select(group => (JsonNode)new JsonObject
            {
                ["exam_id"] = group.Key, ["minimum_remaining_tasks"] = group.Min(package => Number(package, "tasks_requiring_curation")),
                ["packages"] = new JsonArray(group.ToArray()),
            }).ToArray();
        return new JsonObject
        {
            ["scope"] = "local immutable packages; does not inspect the live catalog", ["semantic_review_performed"] = false,
            ["exam_count"] = exams.Length, ["package_count"] = packages.Length, ["exams"] = new JsonArray(exams),
        };
    }

    internal static JsonObject Task(JsonObject task)
    {
        var issues = new List<string>();
        var presentation = task["presentation"] as JsonObject ?? new JsonObject();
        if (Optional(task, "interaction_type") == "source_page_response_fields" ||
            presentation["source_page_backed"]?.GetValueKind() == JsonValueKind.True)
            issues.Add("source_page_response_fields");
        var blocks = Objects(task, "blocks").ToArray();
        foreach (var block in blocks)
        {
            if (Optional(block, "type") == "image" && block["image_region"] is null) issues.Add($"uncurated_image:{Text(block, "id")}");
            if (block.ContainsKey("underlined_texts") &&
                (block["underlined_texts"] is not JsonArray fragments || fragments.Any(fragment =>
                    fragment is not JsonValue value || !value.TryGetValue<string>(out var text) || text.Length == 0 ||
                    !AppearsOnce(Optional(block, "text") ?? "", text))))
                issues.Add($"ambiguous_source_underline:{Text(block, "id")}");
        }
        var items = Objects(task, "items").ToArray();
        foreach (var item in items)
        {
            var origin = Optional(item, "prompt_origin");
            if (origin == "source_response_label" || (origin == "derived_response_label" &&
                (Optional(item, "prompt") ?? "").Contains("zobacz oryginalne zadanie", StringComparison.OrdinalIgnoreCase)))
                issues.Add($"response_label_only:{Text(item, "id")}");
        }
        var layout = Optional(presentation, "layout");
        if (layout is "inline_text" or "inline_bank" or "inline_choices")
        {
            var gaps = Gap().Matches(string.Join('\n', blocks.Select(block => Optional(block, "text") ?? "")))
                .GroupBy(match => match.Groups[1].Value, StringComparer.Ordinal).ToDictionary(group => group.Key, group => group.Count());
            foreach (var item in items)
            {
                var id = Text(item, "id");
                if (gaps.GetValueOrDefault(id) != 1) issues.Add($"inline_field_not_unique:{id}");
                if (layout != "inline_choices" && Optional(item, "response_type") is "single_choice" or "multi_choice")
                    issues.Add($"inline_text_expects_choice_id:{id}");
            }
        }
        if (layout == "true_false_table")
        {
            var choices = Objects(task, "options").Select(option => Text(option, "id")).ToHashSet(StringComparer.Ordinal);
            foreach (var item in items)
                if (!choices.SetEquals(Strings(item, "option_ids"))) issues.Add($"statement_bank_mismatch:{Text(item, "id")}");
        }
        if (Heading().Matches(Optional(task, "source_text_raw") ?? "").Any(match => match.Groups[1].Value != Optional(task, "label")))
            issues.Add("raw_text_includes_other_tasks");
        return new JsonObject { ["task_id"] = Text(task, "id"), ["item_count"] = items.Length, ["issues"] = Node(issues), ["requires_curation"] = issues.Count > 0 };
    }

    private static bool AppearsOnce(string content, string fragment)
    {
        var first = content.IndexOf(fragment, StringComparison.Ordinal);
        return first >= 0 && content.IndexOf(fragment, first + fragment.Length, StringComparison.Ordinal) < 0;
    }

    [GeneratedRegex(@"(?m)^\s*([IVX]+)\.\s*(?:Proszę|Przeczytaj|Uzupełnij|Wysłuchaj|Posłuchaj|Połącz|Zaznacz|Wpisz|Wybierz|Podkreśl|Przekształć|Dopasuj)\b", RegexOptions.CultureInvariant)]
    internal static partial Regex Heading();
}
