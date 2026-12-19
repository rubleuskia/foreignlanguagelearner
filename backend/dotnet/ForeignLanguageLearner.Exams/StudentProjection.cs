using System.Text.Json;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams;

/// <summary>
/// Creates the public exam representation from a validated, private package.
/// This is deliberately an allowlist: new source fields are private by default.
/// The projection works on the package's JSON documents because it copies their open presentation fields (blocks, presentation
/// rows, regions, session) exactly as present or absent; it is the one place that reads them.
/// </summary>
public static class StudentProjection
{
    private static readonly HashSet<string> PublicSources = ["paper", "audio"];

    /// <summary>The projection with each public source's local download path replaced by where it can be fetched.</summary>
    public static JsonObject Exam(JsonObject exam, IReadOnlyDictionary<string, ExamDownload> downloads)
    {
        var projected = Exam(exam);
        foreach (var source in Objects(projected, "sources"))
        {
            source.Remove("download_path");
            foreach (var pair in JsonSerializer.SerializeToNode(downloads[RequiredString(source, "id")], ExamJson.Options)!.AsObject()) source[pair.Key] = pair.Value?.DeepClone();
        }
        return projected;
    }

    public static JsonObject Exam(JsonObject exam)
    {
        var result = Pick(exam, "schema_version", "id", "revision", "title", "language", "level", "audience", "session", "interactive_section_ids");
        var id = RequiredString(exam, "id");
        var revision = RequiredString(exam, "revision");
        var sources = new JsonArray();
        foreach (var source in Objects(exam, "sources"))
        {
            var sourceId = RequiredString(source, "id");
            if (!PublicSources.Contains(sourceId)) continue;
            var row = Pick(source, "id", "url", "path", "sha256", "bytes", "media_type", "page_count");
            row["download_path"] = $"/v1/exams/{Uri.EscapeDataString(id)}/revisions/{Uri.EscapeDataString(revision)}/sources/{sourceId}/content";
            sources.Add(row);
        }
        result["sources"] = sources;
        var sections = new JsonArray();
        foreach (var section in Objects(exam, "sections"))
        {
            var outputSection = Pick(section, "id", "title", "position", "time_limit_seconds", "max_score_units", "status", "selection");
            outputSection["source_refs"] = PublicRefs(section);
            var tasks = new JsonArray();
            foreach (var task in Objects(section, "tasks"))
            {
                var outputTask = Pick(task, "id", "label", "position", "title", "instruction", "interaction_type", "max_score_units");
                outputTask["source_refs"] = PublicRefs(task);
                if (task["presentation"] is JsonObject presentation) outputTask["presentation"] = Presentation(presentation);
                var blocks = new JsonArray();
                foreach (var block in Objects(task, "blocks"))
                {
                    var node = Pick(block, "id", "type", "text", "underlined_text", "underlined_texts", "is_scored", "item_id", "image_region", "image_page_size", "role");
                    if (block["type"]?.GetValue<string>() == "example" && block["is_scored"]?.GetValue<bool>() == false && block.ContainsKey("answer"))
                        node["answer"] = block["answer"]?.DeepClone();
                    node["source_refs"] = PublicRefs(block);
                    blocks.Add(node);
                }
                outputTask["blocks"] = blocks;
                outputTask["options"] = Project(task, "options", option => WithRefs(option, "id", "label", "text"));
                outputTask["items"] = Project(task, "items", item =>
                {
                    var node = WithRefs(item, "id", "label", "position", "prompt", "response_type", "option_ids", "max_score_units", "context", "underlined_text", "required_word", "selection");
                    if (item["input"] is JsonObject input)
                    {
                        var publicInput = Pick(input, "format", "slot_count", "max_tokens");
                        publicInput["source_refs"] = PublicRefs(input);
                        node["input"] = publicInput;
                    }
                    return node;
                });
                tasks.Add(outputTask);
            }
            outputSection["tasks"] = tasks;
            sections.Add(outputSection);
        }
        result["sections"] = sections;
        return result;
    }

    public static JsonObject? Audio(JsonObject? audio)
    {
        if (audio is null) return null;
        var result = Pick(audio, "schema_version", "timestamp_unit", "review_status");
        result["source"] = Pick((JsonObject)audio["source"]!, "source_id", "sha256", "duration_ms");
        result["tasks"] = Project(audio, "tasks", task => new JsonObject
        {
            ["task_label"] = task["task_label"]?.DeepClone(),
            ["occurrences"] = Project(task, "occurrences", occurrence => Pick(occurrence, "id", "source_id", "start_ms", "end_ms", "role", "review_status"))
        });
        return result;
    }

    private static JsonObject Presentation(JsonObject presentation)
    {
        var result = Pick(presentation, "layout", "columns", "show_example_in_table", "example_answer", "answer_label", "option_bank", "input_format", "example_option_ids", "suppress_example_blocks", "bank_position", "display_codes", "source_column_headers");
        result["source_refs"] = PublicRefs(presentation);
        if (presentation.ContainsKey("rows"))
            result["rows"] = Project(presentation, "rows", row => WithRefs(row, "label", "left", "right_label", "right", "right_option_id", "source_right_label", "left_item_id", "item_id", "statement", "underlined_text", "question_template", "answer_line", "required_word"));
        return result;
    }

    private static JsonObject WithRefs(JsonObject source, params string[] fields)
    {
        var result = Pick(source, fields);
        result["source_refs"] = PublicRefs(source);
        return result;
    }

    private static JsonArray PublicRefs(JsonObject node)
    {
        var result = new JsonArray();
        if (node["source_refs"] is not JsonArray refs) return result;
        foreach (var reference in refs.OfType<JsonObject>())
            if (reference["source_id"] is JsonValue id && id.TryGetValue<string>(out var value) && PublicSources.Contains(value))
                result.Add(Pick(reference, "source_id", "page", "start_ms", "end_ms"));
        return result;
    }

    private static JsonObject Pick(JsonObject source, params string[] fields)
    {
        var result = new JsonObject();
        foreach (var field in fields)
            if (source.TryGetPropertyValue(field, out var value)) result[field] = value?.DeepClone();
        return result;
    }

    private static IEnumerable<JsonObject> Objects(JsonObject source, string key) =>
        ((JsonArray)(source[key] ?? throw new InvalidDataException($"Missing array: {key}"))).Select(node =>
            node as JsonObject ?? throw new InvalidDataException($"Invalid item in {key}"));

    private static JsonArray Project(JsonObject source, string key, Func<JsonObject, JsonObject> project)
    {
        var result = new JsonArray();
        foreach (var node in Objects(source, key)) result.Add(project(node));
        return result;
    }

    private static string RequiredString(JsonObject source, string key) =>
        source[key]?.GetValue<string>() ?? throw new InvalidDataException($"Missing string: {key}");
}
