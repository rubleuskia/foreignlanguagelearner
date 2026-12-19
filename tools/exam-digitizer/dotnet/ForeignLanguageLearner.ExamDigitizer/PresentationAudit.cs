using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Exams.Packages;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.Exams.Packages.PackageField;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static partial class PresentationAudit
{
    /// <summary>Audits an exam document (a package or a profile), read through the package models of
    /// <c>ForeignLanguageLearner.Exams.Packages</c>.</summary>
    public static PresentationReport Examine(JsonObject exam)
    {
        var document = PackageExam.Read(exam);
        var sections = document.InteractiveSectionIds.IsValid
            ? Strings(document.InteractiveSectionIds).ToHashSet(StringComparer.Ordinal)
            : new HashSet<string>(["listening", "reading", "grammar"], StringComparer.Ordinal);
        var tasks = Objects(document.Sections).Where(section => sections.Contains(Text(section.Id, "id")))
            .SelectMany(section => Objects(section.Tasks)).Select(Task).ToArray();
        return new PresentationReport
        {
            ExamId = Text(document.Id, "id"), Revision = Optional(document.Revision), TaskCount = tasks.Length, ItemCount = tasks.Sum(task => task.ItemCount),
            TasksRequiringCuration = tasks.Count(task => task.RequiresCuration), Tasks = tasks,
        };
    }

    public static PresentationInventory Inventory(string root)
    {
        var packages = Directory.EnumerateDirectories(root).Select(folder => Path.Combine(folder, "exam.json"))
            .Where(File.Exists).Order(StringComparer.Ordinal)
            .Select(file => Examine(Read<JsonObject>(file)) with { Package = RealPath(Path.GetDirectoryName(file)!) }).ToArray();
        var exams = packages.GroupBy(package => package.ExamId, StringComparer.Ordinal).OrderBy(group => group.Key, StringComparer.Ordinal)
            .Select(group => new ExamPresentation(group.Key, group.Min(package => package.TasksRequiringCuration), group.ToArray())).ToArray();
        return new PresentationInventory { ExamCount = exams.Length, PackageCount = packages.Length, Exams = exams };
    }

    /// <summary>Audits a task of a profile that is being completed in place.</summary>
    internal static TaskPresentation Task(JsonObject task) => Task(Exams.ExamJson.Read<PackageTask>(task));

    internal static TaskPresentation Task(PackageTask task)
    {
        var issues = new List<string>();
        var presentation = task.Presentation.TryGet(out var shown) ? shown : new PackagePresentation();
        if (Optional(task.InteractionType) == "source_page_response_fields" ||
            presentation.SourcePageBacked is { IsPresent: true, Raw.ValueKind: JsonValueKind.True })
            issues.Add("source_page_response_fields");
        var blocks = Objects(task.Blocks).ToArray();
        foreach (var block in blocks)
        {
            if (Optional(block.Type) == "image" && block.ImageRegion is not { IsPresent: true, IsNull: false }) issues.Add($"uncurated_image:{Text(block.Id, "id")}");
            if (block.UnderlinedTexts.IsPresent &&
                (!block.UnderlinedTexts.TryGet(out var fragments) || fragments.Any(fragment =>
                    fragment.ValueKind != JsonValueKind.String || fragment.GetString() is not { Length: > 0 } text ||
                    !AppearsOnce(Optional(block.Text) ?? "", text))))
                issues.Add($"ambiguous_source_underline:{Text(block.Id, "id")}");
        }
        var items = Objects(task.Items).ToArray();
        foreach (var item in items)
        {
            var origin = Optional(item.PromptOrigin);
            if (origin == "source_response_label" || (origin == "derived_response_label" &&
                (Optional(item.Prompt) ?? "").Contains("zobacz oryginalne zadanie", StringComparison.OrdinalIgnoreCase)))
                issues.Add($"response_label_only:{Text(item.Id, "id")}");
        }
        var layout = Optional(presentation.Layout);
        if (layout is "inline_text" or "inline_bank" or "inline_choices")
        {
            var gaps = ExamPackageValidation.Gap().Matches(string.Join('\n', blocks.Select(block => Optional(block.Text) ?? "")))
                .GroupBy(match => match.Groups[1].Value, StringComparer.Ordinal).ToDictionary(group => group.Key, group => group.Count());
            foreach (var item in items)
            {
                var id = Text(item.Id, "id");
                if (gaps.GetValueOrDefault(id) != 1) issues.Add($"inline_field_not_unique:{id}");
                if (layout != "inline_choices" && Optional(item.ResponseType) is "single_choice" or "multi_choice")
                    issues.Add($"inline_text_expects_choice_id:{id}");
            }
        }
        if (layout == "true_false_table")
        {
            var choices = Objects(task.Options).Select(option => Text(option.Id, "id")).ToHashSet(StringComparer.Ordinal);
            foreach (var item in items)
                if (!choices.SetEquals(Strings(item.OptionIds))) issues.Add($"statement_bank_mismatch:{Text(item.Id, "id")}");
        }
        if (Heading().Matches(Optional(task.SourceTextRaw) ?? "").Any(match => match.Groups[1].Value != Optional(task.Label)))
            issues.Add("raw_text_includes_other_tasks");
        return new TaskPresentation(Text(task.Id, "id"), items.Length, issues, issues.Count > 0);
    }

    private static bool AppearsOnce(string content, string fragment)
    {
        var first = content.IndexOf(fragment, StringComparison.Ordinal);
        return first >= 0 && content.IndexOf(fragment, first + fragment.Length, StringComparison.Ordinal) < 0;
    }

    [GeneratedRegex(@"(?m)^\s*([IVX]+)\.\s*(?:Proszę|Przeczytaj|Uzupełnij|Wysłuchaj|Posłuchaj|Połącz|Zaznacz|Wpisz|Wybierz|Podkreśl|Przekształć|Dopasuj)\b", RegexOptions.CultureInvariant)]
    internal static partial Regex Heading();
}
