using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams.Packages;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>
/// JSON Patch (RFC 6902: add, remove, replace, move, copy, test) over the draft document
/// {"exam": …, "audio": …}. A path segment "@id" selects the array element whose "id"
/// (or, in audio tasks, "task_label") equals id, so edits stay bound to stable ids.
/// The document and the operations' values are open JSON by definition of JSON Patch, so this works on JSON trees.
/// </summary>
public static class DraftPatch
{
    public const int MaxOperations = 500;

    public static void Apply(JsonObject document, JsonArray operations)
    {
        if (operations.Count is 0 or > MaxOperations) throw Invalid("Operations must contain 1..500 entries");
        var index = 0;
        foreach (var node in operations)
        {
            if (node is not JsonObject operation) throw Invalid("Operation must be an object", index);
            var op = String(operation, "op", index);
            var path = Parse(String(operation, "path", index), index);
            if (path.Length == 0 || path[0] is not ("exam" or "audio")) throw Invalid("Path must start with /exam or /audio", index);
            switch (op)
            {
                case "add": Add(document, path, Value(operation, index), index); break;
                case "remove": Remove(document, path, index); break;
                case "replace": Replace(document, path, Value(operation, index), index); break;
                case "move":
                {
                    var from = Parse(String(operation, "from", index), index);
                    if (path.Length > from.Length && path.Take(from.Length).SequenceEqual(from)) throw Invalid("Cannot move a value into itself", index);
                    var value = Remove(document, from, index);
                    Add(document, path, value, index);
                    break;
                }
                case "copy": Add(document, path, Get(document, Parse(String(operation, "from", index), index), index)?.DeepClone(), index); break;
                case "test":
                    if (!JsonNode.DeepEquals(Get(document, path, index), Value(operation, index))) throw new ExamException("DRAFT_PATCH_TEST_FAILED", 409, Details(index));
                    break;
                default: throw Invalid($"Unsupported op {op}", index);
            }
            index++;
        }
    }

    /// <summary>Renumbers positions after structural edits and recompiles derived AI contracts.</summary>
    public static void Normalize(JsonObject exam)
    {
        Renumber(exam["sections"] as JsonArray);
        var examId = exam["id"]?.ToString() ?? "";
        foreach (var section in exam["sections"] as JsonArray ?? [])
        foreach (var task in section?["tasks"] as JsonArray ?? [])
        {
            if (task is not JsonObject row) continue;
            Renumber(row["items"] as JsonArray);
            try
            {
                var source = ExamJson.Read<AssessmentTaskSource>(row);
                if (AssessmentContract.IsAssessmentTask(source) || row["ai_assessment"] is not null)
                    row["ai_assessment"] = JsonSerializer.SerializeToNode(AssessmentContract.Compile(source, examId), ExamJson.Options);
            }
            catch (Exception error) when (error is InvalidDataException or InvalidOperationException or ExamException or KeyNotFoundException or FormatException
                or InvalidAssessmentException or JsonException)
            {
                // Left as is; validation reports the problem at the task.
            }
        }
        foreach (var section in exam["sections"] as JsonArray ?? []) Renumber(section?["tasks"] as JsonArray);
    }

    /// <summary>All ids of elements under sections (the stable ids notes and attempts refer to).</summary>
    public static HashSet<string> Ids(JsonObject exam)
    {
        var ids = new HashSet<string>(StringComparer.Ordinal);
        void Walk(JsonNode? node)
        {
            if (node is JsonObject row)
            {
                if (row["id"] is JsonValue value && value.TryGetValue<string>(out var id)) ids.Add(id);
                foreach (var (_, child) in row) Walk(child);
            }
            else if (node is JsonArray array) foreach (var child in array) Walk(child);
        }
        Walk(exam["sections"]);
        return ids;
    }

    private static void Renumber(JsonArray? rows)
    {
        if (rows is null || rows.Count == 0 || !rows.All(row => row is JsonObject obj && obj.ContainsKey("position"))) return;
        for (var position = 0; position < rows.Count; position++) rows[position]!["position"] = position + 1;
    }

    private static string[] Parse(string pointer, int index)
    {
        if (pointer.Length == 0) return [];
        if (pointer[0] != '/') throw Invalid("Path must be a JSON Pointer", index);
        return pointer[1..].Split('/').Select(part => part.Replace("~1", "/").Replace("~0", "~")).ToArray();
    }

    private static JsonNode? Get(JsonObject document, string[] path, int index)
    {
        JsonNode? current = document;
        foreach (var segment in path) current = Child(current, segment, index, create: false).Value;
        return current;
    }

    private static (JsonNode? Parent, JsonNode? Value) Child(JsonNode? current, string segment, int index, bool create)
    {
        switch (current)
        {
            case JsonObject obj:
                if (!obj.TryGetPropertyValue(segment, out var value)) throw new ExamException("DRAFT_PATH_NOT_FOUND", 409, Details(index));
                return (obj, value);
            case JsonArray array:
                return (array, array[Position(array, segment, index, forInsert: false)]);
            default:
                throw new ExamException("DRAFT_PATH_NOT_FOUND", 409, Details(index));
        }
    }

    private static int Position(JsonArray array, string segment, int index, bool forInsert)
    {
        if (forInsert && segment == "-") return array.Count;
        if (segment.StartsWith('@'))
        {
            var id = segment[1..];
            for (var position = 0; position < array.Count; position++)
                if (array[position] is JsonObject row && (Matches(row, "id", id) || Matches(row, "task_label", id))) return position;
            throw new ExamException("DRAFT_PATH_NOT_FOUND", 409, Details(index));
        }
        if (int.TryParse(segment, NumberStyles.None, CultureInfo.InvariantCulture, out var number) &&
            number >= 0 && (forInsert ? number <= array.Count : number < array.Count)) return number;
        throw new ExamException("DRAFT_PATH_NOT_FOUND", 409, Details(index));
    }

    private static bool Matches(JsonObject row, string field, string id) => row[field] is JsonValue value && value.TryGetValue<string>(out var text) && text == id;

    private static (JsonNode Parent, string Last) Parent(JsonObject document, string[] path, int index)
    {
        if (path.Length < 2) throw Invalid("Cannot replace the document root", index);
        var parent = Get(document, path[..^1], index) ?? throw new ExamException("DRAFT_PATH_NOT_FOUND", 409, Details(index));
        return (parent, path[^1]);
    }

    private static void Replace(JsonObject document, string[] path, JsonNode? value, int index)
    {
        if (path.Length == 1)
        {
            if (path[0] == "exam" && value is not JsonObject) throw Invalid("exam must be an object", index);
            document[path[0]] = value;
            return;
        }
        var (parent, last) = Parent(document, path, index);
        switch (parent)
        {
            case JsonObject obj when obj.ContainsKey(last): obj[last] = value; break;
            case JsonArray array: array[Position(array, last, index, forInsert: false)] = value; break;
            default: throw new ExamException("DRAFT_PATH_NOT_FOUND", 409, Details(index));
        }
    }

    private static void Add(JsonObject document, string[] path, JsonNode? value, int index)
    {
        if (path.Length == 1)
        {
            if (path[0] == "exam" && value is not JsonObject) throw Invalid("exam must be an object", index);
            document[path[0]] = value;
            return;
        }
        var (parent, last) = Parent(document, path, index);
        switch (parent)
        {
            case JsonObject obj: obj[last] = value; break;
            case JsonArray array: array.Insert(Position(array, last, index, forInsert: true), value); break;
            default: throw new ExamException("DRAFT_PATH_NOT_FOUND", 409, Details(index));
        }
    }

    private static JsonNode? Remove(JsonObject document, string[] path, int index)
    {
        if (path.Length == 1)
        {
            if (path[0] == "exam") throw Invalid("exam cannot be removed", index);
            var removed = document["audio"];
            document["audio"] = null;
            return removed?.DeepClone();
        }
        var (parent, last) = Parent(document, path, index);
        switch (parent)
        {
            case JsonObject obj:
                if (!obj.TryGetPropertyValue(last, out var value)) throw new ExamException("DRAFT_PATH_NOT_FOUND", 409, Details(index));
                obj.Remove(last);
                return value;
            case JsonArray array:
                var position = Position(array, last, index, forInsert: false);
                var item = array[position];
                array.RemoveAt(position);
                return item;
            default: throw new ExamException("DRAFT_PATH_NOT_FOUND", 409, Details(index));
        }
    }

    private static string String(JsonObject operation, string field, int index) =>
        operation[field] is JsonValue value && value.TryGetValue<string>(out var text) ? text : throw Invalid($"Missing {field}", index);

    private static JsonNode? Value(JsonObject operation, int index) =>
        operation.TryGetPropertyValue("value", out var value) ? value?.DeepClone() : throw Invalid("Missing value", index);

    private static PatchErrorDetails Details(int index) => new(index);
    private static ExamException Invalid(string message, int index = -1) => new("INVALID_DRAFT_PATCH", 400, new PatchErrorDetails(index, message));
}
