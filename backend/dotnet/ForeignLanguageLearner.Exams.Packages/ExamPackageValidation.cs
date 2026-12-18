using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Exams;
using Json.Schema;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

namespace ForeignLanguageLearner.Exams.Packages;

public static partial class ExamPackageValidation
{
    public static string SchemaPath => Path.Combine(AppContext.BaseDirectory, "exam.schema.json");
    private static readonly Lazy<JsonSchema> Schema = new(() => JsonSchema.FromFile(SchemaPath));

    public static JsonObject Validate(JsonObject exam, string? root = null)
    {
        var evaluated = Schema.Value.Evaluate(JsonSerializer.SerializeToElement(exam), new EvaluationOptions { RequireFormatValidation = true, OutputFormat = OutputFormat.List });
        if (!evaluated.IsValid)
        {
            var diagnostics = (evaluated.Details ?? []).Prepend(evaluated)
                .SelectMany(detail => detail.Errors?.Select(error => $"{detail.InstanceLocation}: {error.Value}") ?? []).Take(8);
            throw new InvalidDataException($"Exam schema validation failed. {string.Join(" | ", diagnostics)}");
        }
        var rows = Objects(exam, "sources").ToArray();
        var sources = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
        foreach (var row in rows)
            if (!sources.TryAdd(Text(row, "id"), row)) throw new InvalidDataException("Duplicate source ID");
        if (!sources.Keys.ToHashSet(StringComparer.Ordinal).SetEquals(["paper", "keys", "audio"]))
            throw new InvalidDataException("Source IDs must be paper, keys, audio");
        foreach (var source in rows)
            if (!Uri.TryCreate(Text(source, "url"), UriKind.Absolute, out var url) || url.Scheme != "https" || url.Host.Length == 0 || url.UserInfo.Length != 0)
                throw new InvalidDataException("Invalid official source URL");
        foreach (var node in Descendants(exam))
            foreach (var reference in Objects(node, "source_refs"))
            {
                if (!sources.TryGetValue(Text(reference, "source_id"), out var source))
                    throw new InvalidDataException($"Unknown source reference: {reference}");
                if (Text(source, "media_type") == "application/pdf" &&
                    (reference["page"]?.GetValue<int>() is not { } page || source["page_count"]?.GetValue<int>() is not { } count || page < 1 || page > count))
                    throw new InvalidDataException($"Invalid physical PDF page: {reference}");
            }
        var ids = new HashSet<string>(StringComparer.Ordinal);
        foreach (var node in Descendants(exam["sections"]))
            if (node["id"]?.ToString() is { } id && !ids.Add(id)) throw new InvalidDataException($"Duplicate content ID: {id}");
        var sections = Objects(exam, "sections").ToArray();
        UniquePositions(sections, "sections");
        var available = sections.Where(section => Optional(section, "status") != "source_missing").Select(section => Text(section, "id")).ToHashSet(StringComparer.Ordinal);
        if (!Strings(exam, "interactive_section_ids").All(id => available.Contains(id) && id is "listening" or "reading" or "grammar"))
            throw new InvalidDataException("Interactive modules must exist in the supplied originals");

        var modes = new Dictionary<string, int>(StringComparer.Ordinal);
        var taskCount = 0;
        var itemsCount = 0;
        foreach (var section in sections)
        {
            var tasks = Objects(section, "tasks").ToArray();
            var sectionId = Text(section, "id");
            taskCount += tasks.Length;
            UniquePositions(tasks, $"tasks in {sectionId}");
            if (Optional(section, "status") == "source_missing")
            {
                if (tasks.Length > 0) throw new InvalidDataException("A source_missing section cannot contain invented tasks");
                continue;
            }
            if (tasks.Length == 0) throw new InvalidDataException($"Empty section without source_missing: {sectionId}");
            var maximum = Number(section, "max_score_units");
            if (section["selection"] is JsonObject alternatives)
            {
                if (!Strings(alternatives, "task_ids").ToHashSet(StringComparer.Ordinal).SetEquals(tasks.Select(task => Text(task, "id"))) ||
                    tasks.Any(task => Number(task, "max_score_units") != maximum))
                    throw new InvalidDataException($"Selection and score must match alternative task sets: {sectionId}");
            }
            else if (tasks.Sum(task => Number(task, "max_score_units")) != maximum)
                throw new InvalidDataException($"Task totals differ from section maximum: {sectionId}");
            foreach (var task in tasks) itemsCount += Task(task, Text(exam, "id"), modes);
        }
        if (root is not null)
        {
            root = RealPath(root);
            foreach (var row in rows)
            {
                var name = Text(row, "path");
                var path = Inside(root, name);
                if (!File.Exists(path) || new FileInfo(path).Length != row["bytes"]!.GetValue<long>() || Digest(path) != Text(row, "sha256"))
                    throw new InvalidDataException($"Package source is missing or changed: {name}");
            }
            var audioPath = Inside(root, "audio.json");
            var audio = File.Exists(audioPath) ? Read<JsonObject>(audioPath) : null;
            if (Revision(exam, audio) != Text(exam, "revision"))
                throw new InvalidDataException("Content revision differs from canonical exam/audio material");
        }
        return new JsonObject
        {
            ["section_count"] = sections.Length, ["task_count"] = taskCount, ["item_count"] = itemsCount,
            ["grading_modes"] = Node(modes), ["source_missing_sections"] = Node(sections
                .Where(section => Optional(section, "status") == "source_missing").Select(section => Text(section, "id")).ToArray()),
        };
    }

    public static JsonObject ValidateAudio(JsonObject audio, JsonObject exam)
    {
        var source = Objects(exam, "sources").Single(row => Text(row, "id") == "audio");
        var aligned = audio["source"] as JsonObject ?? throw new InvalidDataException("Missing audio identity");
        if (Text(aligned, "sha256") != Text(source, "sha256"))
            throw new InvalidDataException("Audio alignment does not match the original MP3 SHA-256");
        var duration = Number(aligned, "duration_ms");
        if (duration <= 0) throw new InvalidDataException("Audio duration must be positive integer milliseconds");
        var expected = Objects(exam, "sections").Where(section => Text(section, "id") == "listening")
            .SelectMany(section => Objects(section, "tasks")).Select(task => Text(task, "label")).ToHashSet(StringComparer.Ordinal);
        var tasks = Objects(audio, "tasks").ToArray();
        if (tasks.Length != expected.Count || !expected.SetEquals(tasks.Select(task => Text(task, "task_label"))))
            throw new InvalidDataException("Audio alignment must identify every listening task exactly once");
        var intervals = new List<(int Start, int End)>();
        foreach (var task in tasks)
        {
            var occurrences = Objects(task, "occurrences").ToArray();
            if (occurrences.Length == 0) throw new InvalidDataException($"Missing actual audio occurrences for task {Text(task, "task_label")}");
            foreach (var occurrence in occurrences)
            {
                var start = Number(occurrence, "start_ms");
                var end = Number(occurrence, "end_ms");
                if (start < 0 || start >= end || end > duration) throw new InvalidDataException("Invalid audio interval");
                intervals.Add((start, end));
            }
        }
        var endPrevious = 0;
        foreach (var (start, end) in intervals)
        {
            if (start < endPrevious) throw new InvalidDataException("Task playback intervals overlap");
            endPrevious = end;
        }
        return new JsonObject
        {
            ["task_count"] = tasks.Length, ["occurrence_count"] = intervals.Count, ["duration_ms"] = duration,
            ["review_status"] = Optional(audio, "review_status") ?? "see_audio_report",
            ["quality_summary"] = audio["report"]?["quality_summary"]?.DeepClone() ?? new JsonObject(),
        };
    }

    public static string Revision(JsonObject exam, JsonObject? audio)
    {
        var material = exam.DeepClone().AsObject();
        material.Remove("revision");
        return ExamApplicationService.Fingerprint(new JsonObject { ["exam"] = material, ["audio"] = audio?.DeepClone() });
    }

    private static int Task(JsonObject task, string examId, Dictionary<string, int> modes)
    {
        var id = Text(task, "id");
        if (AssessmentContract.IsAssessmentTask(task) || task["ai_assessment"] is not null)
        {
            if (task["ai_assessment"] is not { } contract) throw new InvalidDataException($"Missing source-bound AI contract: {id}");
            if (!JsonNode.DeepEquals(contract, AssessmentContract.Compile(task, examId)))
                throw new InvalidDataException($"AI contract differs from official task material: {id}");
        }
        var options = Objects(task, "options").Select(option => Text(option, "id")).ToHashSet(StringComparer.Ordinal);
        var codes = task["presentation"]?["display_codes"] as JsonObject ?? new JsonObject();
        if (codes.Any(pair => !options.Contains(pair.Key)) || codes.Select(pair => pair.Value?.ToString()).Distinct(StringComparer.Ordinal).Count() != codes.Count)
            throw new InvalidDataException($"Invalid original-to-display code mapping: {id}");
        var items = Objects(task, "items").ToArray();
        UniquePositions(items, $"items in {id}");
        if (items.Length == 0) throw new InvalidDataException($"Task has no answer fields: {id}");
        if (items.All(item => item["max_score_units"] is not null))
        {
            if (items.Sum(item => Number(item, "max_score_units")) != Number(task, "max_score_units"))
                throw new InvalidDataException($"Item totals differ from task maximum: {id}");
        }
        else if (items.Any(item => Text(item["grading"]!.AsObject(), "mode") is not ("ai_stub" or "manual")))
            throw new InvalidDataException("Shared task-level scoring is only allowed for AI/manual tasks");
        var itemIds = items.Select(item => Text(item, "id")).ToHashSet(StringComparer.Ordinal);
        foreach (var block in Objects(task, "blocks"))
        {
            if (Optional(block, "item_id") is { } item && !itemIds.Contains(item)) throw new InvalidDataException("Unknown illustration item");
            if (block["image_region"] is JsonArray region)
            {
                var values = region.Select(value => value!.GetValue<double>()).ToArray();
                if (Text(block, "type") != "image" || values.Length != 4 || values[2] <= 0 || values[3] <= 0 ||
                    values[0] + values[2] > 1 || values[1] + values[3] > 1)
                    throw new InvalidDataException("Invalid normalized illustration region");
            }
            if (Text(block, "type") == "example" && block["is_scored"]?.GetValue<bool>() == true)
                throw new InvalidDataException("An example cannot be scored");
            foreach (Match gap in Gap().Matches(Text(block, "text")))
                if (!itemIds.Contains(gap.Groups[1].Value)) throw new InvalidDataException($"Unknown gap {gap.Groups[1].Value} in {id}");
        }
        foreach (var item in items) Item(item, options, codes, modes);
        return items.Length;
    }

    private static void Item(JsonObject item, HashSet<string> options, JsonObject codes, Dictionary<string, int> modes)
    {
        var id = Text(item, "id");
        var type = Text(item, "response_type");
        var grading = item["grading"]!.AsObject();
        var mode = Text(grading, "mode");
        modes[mode] = modes.GetValueOrDefault(mode) + 1;
        var allowed = Strings(item, "option_ids").ToHashSet(StringComparer.Ordinal);
        if (!allowed.IsSubsetOf(options)) throw new InvalidDataException($"Unknown option in {id}");
        if (type is "single_choice" or "multi_choice" && allowed.Count == 0) throw new InvalidDataException($"Choice item needs options: {id}");
        var accepted = grading["accepted_answers"]!.AsArray();
        if (mode is "exact" or "set" or "token_membership" && (accepted.Count == 0 || item["max_score_units"] is null))
            throw new InvalidDataException($"Objective items require a verified accepted answer and maximum: {id}");
        var original = Strings(grading, "source_accepted_option_ids").ToArray();
        if (codes.Count > 0 && original.Length > 0)
        {
            if (original.Any(answer => !codes.ContainsKey(answer)) ||
                !Strings(grading, "accepted_answers").ToHashSet(StringComparer.Ordinal).SetEquals(original.Select(answer => codes[answer]!.ToString())))
                throw new InvalidDataException("Renumbered key differs from the original answer");
        }
        if (mode == "token_membership") ExamGrading.ValidateMembership(item);
        foreach (var answer in accepted)
        {
            if (mode == "set" && (answer is not JsonArray group || group.Any(choice => !allowed.Contains(choice!.GetValue<string>()))))
                throw new InvalidDataException($"Invalid accepted option set: {id}");
            if (mode == "exact" && (answer is not JsonValue value || !value.TryGetValue<string>(out var text) || (allowed.Count > 0 && !allowed.Contains(text))))
                throw new InvalidDataException($"Invalid exact answer for {id}");
        }
    }

    private static void UniquePositions(JsonObject[] rows, string label)
    {
        if (rows.Select(row => Number(row, "position")).Distinct().Count() != rows.Length)
            throw new InvalidDataException($"Repeated positions in {label}");
    }

    private static IEnumerable<JsonObject> Descendants(JsonNode? value)
    {
        if (value is JsonObject obj)
        {
            yield return obj;
            foreach (var child in obj.SelectMany(pair => Descendants(pair.Value))) yield return child;
        }
        else if (value is JsonArray array)
            foreach (var child in array.SelectMany(Descendants)) yield return child;
    }

    public static IEnumerable<JsonObject> Objects(JsonObject row, string field) => (row[field] as JsonArray ?? []).Select(value => value!.AsObject());
    public static IEnumerable<string> Strings(JsonObject row, string field) => (row[field] as JsonArray ?? []).Select(value => value!.GetValue<string>());
    public static string? Optional(JsonObject row, string field) => row[field]?.ToString();
    public static string Text(JsonObject row, string field) => Optional(row, field) ?? throw new InvalidDataException($"Missing exam field {field}");
    public static int Number(JsonObject row, string field) => row[field] is JsonValue value && value.TryGetValue<int>(out var number)
        ? number : throw new InvalidDataException($"Missing or invalid integer exam field {field}");

    [GeneratedRegex(@"\{\{([^{}]+)\}\}", RegexOptions.CultureInvariant)]
    public static partial Regex Gap();
}
