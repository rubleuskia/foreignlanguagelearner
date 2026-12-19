using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;
using ForeignLanguageLearner.Exams.Packages;
using static ForeignLanguageLearner.Exams.Packages.PackageField;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static partial class NativeGaps
{
    /// <summary>Rewrites printed gap tasks of a reviewed exam profile as native gap fills. The profile is an exam document (read
    /// through the package models of <c>ForeignLanguageLearner.Exams.Packages</c>) that is rewritten in place: every field it does not
    /// convert is kept as authored, so its tasks are replaced in the JSON document.</summary>
    public static async Task<NativeGapReport> Convert(string profile, string output, CancellationToken cancellation)
    {
        var result = Read<JsonObject>(profile);
        var converted = new List<string>();
        var pending = new List<PendingGapTask>();
        var sections = (result["sections"] as JsonArray ?? []).Select(section => section!.AsObject());
        foreach (var section in sections.Where(section => Text(Exams.ExamJson.Read<PackageSection>(section).Id, "id") is "listening" or "reading" or "grammar"))
        {
            var tasks = section["tasks"]!.AsArray();
            for (var index = 0; index < tasks.Count; index++)
            {
                var task = tasks[index]!.AsObject();
                if (!PresentationAudit.Task(task).RequiresCuration) continue;
                var id = Text(Exams.ExamJson.Read<PackageTask>(task).Id, "id");
                try
                {
                    tasks[index] = Numbered(task);
                    converted.Add(id);
                }
                catch (NeedsCuration error)
                {
                    pending.Add(new PendingGapTask(id, error.Message));
                }
            }
        }
        result["review"] ??= new JsonObject();
        result["review"]!["state"] = "native_gap_conversion_pending_visual_review";
        result["review"]!["ready_for_import"] = false;
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(output))!);
        await using var target = new FileStream(output, FileMode.CreateNew);
        await JsonSerializer.SerializeAsync(target, result, JsonOptions, cancellation);
        target.WriteByte((byte)'\n');
        return new NativeGapReport(Text(PackageExam.Read(result).Id, "id"), converted, pending);
    }

    internal static JsonObject Numbered(JsonObject task)
    {
        var printed = Exams.ExamJson.Read<PackageTask>(task);
        var instruction = Text(printed.Instruction, "instruction");
        if (!instruction.Contains("uzupełni", StringComparison.OrdinalIgnoreCase)) throw new NeedsCuration("Not an explicit fill-in instruction");
        if (new[] { "tabel", "podkreśl", "połącz" }.Any(word => instruction.Contains(word, StringComparison.OrdinalIgnoreCase)))
            throw new NeedsCuration("Spatial/selection layout needs separate curation");
        var items = Objects(printed.Items).ToArray();
        if (items.Any(item => Text(item.ResponseType, "response_type") is not ("text" or "long_text"))) throw new NeedsCuration("Not a text-response task");
        var raw = Optional(printed.SourceTextRaw) ?? "";
        var headings = PresentationAudit.Heading().Matches(raw);
        var starts = headings.Where(match => match.Groups[1].Value == Text(printed.Label, "label")).ToArray();
        if (starts.Length != 1) throw new NeedsCuration("Task boundary is not unique");
        var start = starts[0].Index;
        var end = headings.FirstOrDefault(match => match.Index > start)?.Index ?? raw.Length;
        var source = PageFooter().Replace(raw[start..end], "\n");
        var score = Score().Match(source);
        if (!score.Success) throw new NeedsCuration("Missing original score line");
        var text = source[(score.Index + score.Length)..].Trim();
        var labels = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var item in items)
        {
            var label = Text(item.Label, "label");
            if (label.Length == 0 || !label.All(char.IsDigit) || !labels.TryAdd(label, Text(item.Id, "id")))
                throw new NeedsCuration("Labels must be unique printed integers");
        }
        var matches = PrintedGap().Matches(text);
        if (matches.Count != labels.Count || !labels.Keys.ToHashSet(StringComparer.Ordinal).SetEquals(matches.Select(match => match.Groups["label"].Value)))
            throw new NeedsCuration("Printed gaps do not match all reviewed response labels exactly once");
        string Field(Match match) => "{{" + labels[match.Groups["label"].Value] + "}}" + match.Groups["closing_quote"].Value;
        var native = PrintedGap().Replace(text, Field);
        var restored = native;
        foreach (Match match in matches)
        {
            var field = Field(match);
            var offset = restored.IndexOf(field, StringComparison.Ordinal);
            restored = string.Concat(restored.AsSpan(0, offset), match.Value, restored.AsSpan(offset + field.Length));
        }
        if (restored != text) throw new NeedsCuration("Text conservation check failed");
        if (Remaining().IsMatch(native)) throw new NeedsCuration("Unnumbered dotted response space remains");
        var result = task.DeepClone().AsObject();
        result["source_text_raw"] = source;
        result["interaction_type"] = "gap_fill";
        result["presentation"] = new JsonObject { ["layout"] = "inline_text", ["source_refs"] = task["source_refs"]?.DeepClone() };
        result["blocks"] = new JsonArray(new JsonObject
        {
            ["id"] = $"{Text(printed.Id, "id")}-native-text", ["type"] = "paragraph", ["text"] = native, ["source_refs"] = task["source_refs"]?.DeepClone(),
        });
        foreach (var (item, label) in result["items"]!.AsArray().Select(item => item!.AsObject()).Zip(items.Select(item => Text(item.Label, "label"))))
        {
            item.Remove("prompt_origin");
            item["prompt"] = $"Luka {label}";
            item["context"] = native;
        }
        return result;
    }

    internal sealed class NeedsCuration(string message) : Exception(message);

    [GeneratedRegex(@"(?m)^\s*POZIOM\s+[ABC][12]\s*\n(?:\s*EGZAMIN W GRUPIE[^\n]*\n)?[^\n]*20[ \t]*\d[ \t]*\d\s*\n\s*\d+\s*(?:\n|$)", RegexOptions.CultureInvariant)]
    private static partial Regex PageFooter();

    [GeneratedRegex(@"(?m)^\s*[_−–-]{3,}\s*/[^\n]*(?:\n|$)", RegexOptions.CultureInvariant)]
    private static partial Regex Score();

    [GeneratedRegex("""(?<dots>(?=(?:\s*[.…_]){4})[.…_](?:[.…_]|\s){3,})(?<closing_quote>[”»"]?)(?<label>\d+)(?!\d)""", RegexOptions.CultureInvariant)]
    private static partial Regex PrintedGap();

    [GeneratedRegex(@"[.…_]{5,}", RegexOptions.CultureInvariant)]
    private static partial Regex Remaining();
}
