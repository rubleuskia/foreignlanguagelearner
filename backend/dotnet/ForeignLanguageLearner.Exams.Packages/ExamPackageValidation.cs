using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Exams;
using Json.Schema;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.Exams.Packages.PackageField;

namespace ForeignLanguageLearner.Exams.Packages;

/// <summary>
/// Validates exam package documents. The JSON schema runs on the document, and two checks walk it as an open JSON tree: source
/// references and content IDs may occur in any nested object. Everything else is read through the typed package models
/// (<see cref="PackageExam"/>, <see cref="PackageAudio"/>), whose diagnostics name the document fields.
/// </summary>
public static partial class ExamPackageValidation
{
    public static string SchemaPath => Path.Combine(AppContext.BaseDirectory, "exam.schema.json");
    private static readonly Lazy<JsonSchema> Schema = new(() => JsonSchema.FromFile(SchemaPath));

    public static ExamValidationReport Check(JsonObject exam, string? root = null)
    {
        var evaluated = Schema.Value.Evaluate(JsonSerializer.SerializeToElement(exam), new EvaluationOptions { RequireFormatValidation = true, OutputFormat = OutputFormat.List });
        if (!evaluated.IsValid)
        {
            var diagnostics = (evaluated.Details ?? []).Prepend(evaluated)
                .SelectMany(detail => detail.Errors?.Select(error => $"{detail.InstanceLocation}: {error.Value}") ?? []).Take(8);
            throw new InvalidDataException($"Exam schema validation failed. {string.Join(" | ", diagnostics)}");
        }
        var document = PackageExam.Read(exam);
        var rows = Objects(document.Sources).ToArray();
        var sources = new Dictionary<string, PackageSource>(StringComparer.Ordinal);
        foreach (var row in rows)
            if (!sources.TryAdd(Text(row.Id, "id"), row)) throw new InvalidDataException("Duplicate source ID");
        if (!sources.Keys.ToHashSet(StringComparer.Ordinal).SetEquals(["paper", "keys", "audio"]))
            throw new InvalidDataException("Source IDs must be paper, keys, audio");
        foreach (var source in rows)
            if (!Uri.TryCreate(Text(source.Url, "url"), UriKind.Absolute, out var url) || url.Scheme != "https" || url.Host.Length == 0 || url.UserInfo.Length != 0)
                throw new InvalidDataException("Invalid official source URL");
        // Source references may be attached to any object of the document (tasks, items, blocks, rubrics, notes, ...).
        foreach (var node in Descendants(exam))
            foreach (var reference in NodeObjects(node, "source_refs"))
            {
                if (!sources.TryGetValue(NodeText(reference, "source_id"), out var source))
                    throw new InvalidDataException($"Unknown source reference: {reference}");
                if (Text(source.MediaType, "media_type") == "application/pdf" &&
                    (reference["page"]?.GetValue<int>() is not { } page || Value(source.PageCount) is not { } count || page < 1 || page > count))
                    throw new InvalidDataException($"Invalid physical PDF page: {reference}");
            }
        // Content IDs are unique across every object under the sections, whatever its kind.
        var ids = new HashSet<string>(StringComparer.Ordinal);
        foreach (var node in Descendants(exam["sections"]))
            if (node["id"]?.ToString() is { } id && !ids.Add(id)) throw new InvalidDataException($"Duplicate content ID: {id}");
        var sections = Objects(document.Sections).ToArray();
        UniquePositions(sections.Select(section => section.Position), sections.Length, "sections");
        var available = sections.Where(section => Optional(section.Status) != "source_missing").Select(section => Text(section.Id, "id")).ToHashSet(StringComparer.Ordinal);
        if (!Strings(document.InteractiveSectionIds).All(id => available.Contains(id) && id is "listening" or "reading" or "grammar"))
            throw new InvalidDataException("Interactive modules must exist in the supplied originals");

        var modes = new Dictionary<string, int>(StringComparer.Ordinal);
        var taskCount = 0;
        var itemsCount = 0;
        foreach (var section in sections)
        {
            var tasks = Members(section.Tasks).ToArray();
            var sectionId = Text(section.Id, "id");
            taskCount += tasks.Length;
            UniquePositions(tasks.Select(task => task.Value.Position), tasks.Length, $"tasks in {sectionId}");
            if (Optional(section.Status) == "source_missing")
            {
                if (tasks.Length > 0) throw new InvalidDataException("A source_missing section cannot contain invented tasks");
                continue;
            }
            if (tasks.Length == 0) throw new InvalidDataException($"Empty section without source_missing: {sectionId}");
            var maximum = Number(section.MaxScoreUnits, "max_score_units");
            if (section.Selection.TryGet(out var alternatives))
            {
                if (!Strings(alternatives.TaskIds).ToHashSet(StringComparer.Ordinal).SetEquals(tasks.Select(task => Text(task.Value.Id, "id"))) ||
                    tasks.Any(task => Number(task.Value.MaxScoreUnits, "max_score_units") != maximum))
                    throw new InvalidDataException($"Selection and score must match alternative task sets: {sectionId}");
            }
            else if (tasks.Sum(task => Number(task.Value.MaxScoreUnits, "max_score_units")) != maximum)
                throw new InvalidDataException($"Task totals differ from section maximum: {sectionId}");
            foreach (var task in tasks) itemsCount += Task(task, Text(document.Id, "id"), modes);
        }
        if (root is not null)
        {
            root = RealPath(root);
            foreach (var row in rows)
            {
                var name = Text(row.Path, "path");
                var path = Inside(root, name);
                if (!File.Exists(path) || new FileInfo(path).Length != Value(row.Bytes) || Digest(path) != Text(row.Sha256, "sha256"))
                    throw new InvalidDataException($"Package source is missing or changed: {name}");
            }
            var audioPath = Inside(root, "audio.json");
            var audio = File.Exists(audioPath) ? Read<JsonObject>(audioPath) : null;
            if (Revision(exam, audio) != Text(document.Revision, "revision"))
                throw new InvalidDataException("Content revision differs from canonical exam/audio material");
        }
        return new ExamValidationReport
        {
            SectionCount = sections.Length, TaskCount = taskCount, ItemCount = itemsCount, GradingModes = modes,
            SourceMissingSections = [.. sections.Where(section => Optional(section.Status) == "source_missing").Select(section => Text(section.Id, "id"))],
        };
    }

    public static AudioValidationReport CheckAudio(JsonObject audio, JsonObject exam)
    {
        var document = PackageExam.Read(exam);
        var alignment = PackageAudio.Read(audio);
        var source = Objects(document.Sources).Single(row => Text(row.Id, "id") == "audio");
        var aligned = alignment.Source.TryGet(out var identity) ? identity : throw new InvalidDataException("Missing audio identity");
        if (Text(aligned.Sha256, "sha256") != Text(source.Sha256, "sha256"))
            throw new InvalidDataException("Audio alignment does not match the original MP3 SHA-256");
        var duration = Number(aligned.DurationMs, "duration_ms");
        if (duration <= 0) throw new InvalidDataException("Audio duration must be positive integer milliseconds");
        var expected = Objects(document.Sections).Where(section => Text(section.Id, "id") == "listening")
            .SelectMany(section => Objects(section.Tasks)).Select(task => Text(task.Label, "label")).ToHashSet(StringComparer.Ordinal);
        var tasks = Objects(alignment.Tasks).ToArray();
        if (tasks.Length != expected.Count || !expected.SetEquals(tasks.Select(task => Text(task.TaskLabel, "task_label"))))
            throw new InvalidDataException("Audio alignment must identify every listening task exactly once");
        var intervals = new List<(int Start, int End)>();
        foreach (var task in tasks)
        {
            var occurrences = Objects(task.Occurrences).ToArray();
            if (occurrences.Length == 0) throw new InvalidDataException($"Missing actual audio occurrences for task {Text(task.TaskLabel, "task_label")}");
            foreach (var occurrence in occurrences)
            {
                var start = Number(occurrence.StartMs, "start_ms");
                var end = Number(occurrence.EndMs, "end_ms");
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
        var summary = OptionalObject(alignment.Report)?.QualitySummary;
        return new AudioValidationReport
        {
            TaskCount = tasks.Length, OccurrenceCount = intervals.Count, DurationMs = duration,
            ReviewStatus = Optional(alignment.ReviewStatus) ?? "see_audio_report",
            QualitySummary = summary is { IsPresent: true, IsNull: false } quality ? quality.Raw : EmptyObject,
        };
    }

    public static string Revision(JsonObject exam, JsonObject? audio) => ExamRevision.ContentFingerprint(exam, audio);

    private static readonly JsonElement EmptyObject = JsonDocument.Parse("{}").RootElement.Clone();

    private static int Task(JsonField<PackageTask> entry, string examId, Dictionary<string, int> modes)
    {
        var task = entry.Value;
        var id = Text(task.Id, "id");
        var assessment = ExamJson.Read<AssessmentTaskSource>(entry.Raw);
        if (AssessmentContract.IsAssessmentTask(assessment) || task.AiAssessment is { IsPresent: true, IsNull: false })
        {
            if (task.AiAssessment is not { IsPresent: true, IsNull: false } contract) throw new InvalidDataException($"Missing source-bound AI contract: {id}");
            if (!JsonElement.DeepEquals(contract.Raw, ExamJson.ToElement(AssessmentContract.Compile(assessment, examId))))
                throw new InvalidDataException($"AI contract differs from official task material: {id}");
        }
        var options = Objects(task.Options).Select(option => Text(option.Id, "id")).ToHashSet(StringComparer.Ordinal);
        var presentation = OptionalObject(task.Presentation);
        var codes = presentation is not null && presentation.DisplayCodes.TryGet(out var mapping) ? mapping : [];
        if (codes.Any(pair => !options.Contains(pair.Key)) || codes.Select(pair => Optional(pair.Value)).Distinct(StringComparer.Ordinal).Count() != codes.Count)
            throw new InvalidDataException($"Invalid original-to-display code mapping: {id}");
        var items = Members(task.Items).ToArray();
        UniquePositions(items.Select(item => item.Value.Position), items.Length, $"items in {id}");
        if (items.Length == 0) throw new InvalidDataException($"Task has no answer fields: {id}");
        if (items.All(item => item.Value.MaxScoreUnits is { IsPresent: true, IsNull: false }))
        {
            if (items.Sum(item => Number(item.Value.MaxScoreUnits, "max_score_units")) != Number(task.MaxScoreUnits, "max_score_units"))
                throw new InvalidDataException($"Item totals differ from task maximum: {id}");
        }
        else if (items.Any(item => Text(Object(item.Value.Grading).Value.Mode, "mode") is not ("ai_stub" or "manual")))
            throw new InvalidDataException("Shared task-level scoring is only allowed for AI/manual tasks");
        var itemIds = items.Select(item => Text(item.Value.Id, "id")).ToHashSet(StringComparer.Ordinal);
        foreach (var block in Objects(task.Blocks))
        {
            if (Optional(block.ItemId) is { } item && !itemIds.Contains(item)) throw new InvalidDataException("Unknown illustration item");
            if (block.ImageRegion.TryGet(out var region))
            {
                var values = region.Select(Value<double>).ToArray();
                if (Text(block.Type, "type") != "image" || values.Length != 4 || values[2] <= 0 || values[3] <= 0 ||
                    values[0] + values[2] > 1 || values[1] + values[3] > 1)
                    throw new InvalidDataException("Invalid normalized illustration region");
            }
            if (Text(block.Type, "type") == "example" && Value(block.IsScored) == true)
                throw new InvalidDataException("An example cannot be scored");
            foreach (Match gap in Gap().Matches(Text(block.Text, "text")))
                if (!itemIds.Contains(gap.Groups[1].Value)) throw new InvalidDataException($"Unknown gap {gap.Groups[1].Value} in {id}");
        }
        foreach (var item in items) Item(item, options, codes, modes);
        return items.Length;
    }

    private static void Item(JsonField<PackageItem> entry, HashSet<string> options, Dictionary<string, JsonElement> codes, Dictionary<string, int> modes)
    {
        var item = entry.Value;
        var id = Text(item.Id, "id");
        var type = Text(item.ResponseType, "response_type");
        var grading = Object(item.Grading).Value;
        var mode = Text(grading.Mode, "mode");
        modes[mode] = modes.GetValueOrDefault(mode) + 1;
        var allowed = Strings(item.OptionIds).ToHashSet(StringComparer.Ordinal);
        if (!allowed.IsSubsetOf(options)) throw new InvalidDataException($"Unknown option in {id}");
        if (type is "single_choice" or "multi_choice" && allowed.Count == 0) throw new InvalidDataException($"Choice item needs options: {id}");
        var accepted = grading.AcceptedAnswers.IsValid ? grading.AcceptedAnswers.Value
            : !grading.AcceptedAnswers.IsPresent || grading.AcceptedAnswers.IsNull ? throw new NullReferenceException()
            : throw new InvalidOperationException("The node must be of type 'JsonArray'.");
        if (mode is "exact" or "set" or "token_membership" && (accepted.Count == 0 || item.MaxScoreUnits is not { IsPresent: true, IsNull: false }))
            throw new InvalidDataException($"Objective items require a verified accepted answer and maximum: {id}");
        var original = Strings(grading.SourceAcceptedOptionIds).ToArray();
        if (codes.Count > 0 && original.Length > 0)
        {
            if (original.Any(answer => !codes.ContainsKey(answer)) ||
                !accepted.Select(Value<string>).ToHashSet(StringComparer.Ordinal).SetEquals(original.Select(answer => Optional(codes[answer]) ?? throw new NullReferenceException())))
                throw new InvalidDataException("Renumbered key differs from the original answer");
        }
        if (mode == "token_membership") ExamGrading.ValidateMembership(ExamJson.Read<ExamItem>(entry.Raw));
        foreach (var answer in accepted)
        {
            if (mode == "set" && (answer.ValueKind != JsonValueKind.Array || answer.EnumerateArray().Any(choice => !allowed.Contains(Value<string>(choice)))))
                throw new InvalidDataException($"Invalid accepted option set: {id}");
            if (mode == "exact" && (answer.ValueKind != JsonValueKind.String || (allowed.Count > 0 && !allowed.Contains(answer.GetString()!))))
                throw new InvalidDataException($"Invalid exact answer for {id}");
        }
    }

    private static void UniquePositions(IEnumerable<JsonField<int>> positions, int count, string label)
    {
        if (positions.Select(position => Number(position, "position")).Distinct().Count() != count)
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

    // The open-tree walk above reads these two fields of any object as JSON.
    private static IEnumerable<JsonObject> NodeObjects(JsonObject row, string field) => (row[field] as JsonArray ?? []).Select(value => value!.AsObject());
    private static string NodeText(JsonObject row, string field) => row[field]?.ToString() ?? throw new InvalidDataException($"Missing exam field {field}");

    [GeneratedRegex(@"\{\{([^{}]+)\}\}", RegexOptions.CultureInvariant)]
    public static partial Regex Gap();
}

/// <summary>Structure counts of a valid exam package.</summary>
public sealed record ExamValidationReport
{
    [JsonPropertyName("section_count")] public required int SectionCount { get; init; }
    [JsonPropertyName("task_count")] public required int TaskCount { get; init; }
    [JsonPropertyName("item_count")] public required int ItemCount { get; init; }
    /// <summary>Item count by grading mode, in the order modes first occur.</summary>
    [JsonPropertyName("grading_modes")] public required Dictionary<string, int> GradingModes { get; init; }
    [JsonPropertyName("source_missing_sections")] public required string[] SourceMissingSections { get; init; }
}

/// <summary>Summary of a valid audio alignment.</summary>
public sealed record AudioValidationReport
{
    [JsonPropertyName("task_count")] public required int TaskCount { get; init; }
    [JsonPropertyName("occurrence_count")] public required int OccurrenceCount { get; init; }
    [JsonPropertyName("duration_ms")] public required int DurationMs { get; init; }
    [JsonPropertyName("review_status")] public required string ReviewStatus { get; init; }
    /// <summary>The alignment report's own quality summary, copied as it is: its shape belongs to the audio tooling.</summary>
    [JsonPropertyName("quality_summary")] public required JsonElement QualitySummary { get; init; }
}
