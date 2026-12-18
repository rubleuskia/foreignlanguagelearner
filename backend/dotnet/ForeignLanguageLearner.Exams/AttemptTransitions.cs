using System.Globalization;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams;

/// <summary>Pure transitions. The repository must atomically persist transitions and change identifiers.</summary>
public static class AttemptTransitions
{
    public static JsonObject New(string owner, string attemptId, string device, JsonObject exam, IReadOnlyList<string> selected, string mode, string fingerprint, DateTimeOffset now)
    {
        if (selected.Count == 0 || selected.Distinct(StringComparer.Ordinal).Count() != selected.Count || selected.Any(s => !Strings(exam, "interactive_section_ids").Contains(s)))
            throw new ExamException("INVALID_EXAM_SECTION_SELECTION");
        if (mode is not ("exam" or "training")) throw new ExamException("INVALID_EXAM_MODE");
        var first = selected[0];
        var section = Section(exam, first);
        var data = new JsonObject
        {
            ["id"] = attemptId, ["owner_id"] = owner, ["exam_id"] = Str(exam, "id"), ["revision"] = Str(exam, "revision"),
            ["mode"] = mode, ["device_id"] = device, ["active_device_id"] = device,
            ["section_ids"] = new JsonArray(selected.Select(s => (JsonNode?)JsonValue.Create(s)).ToArray()),
            ["version"] = 1, ["state"] = "in_progress", ["responses"] = new JsonObject(),
            ["progress"] = new JsonObject { ["section_id"] = first, ["task_id"] = Str(Objects(section, "tasks").First(), "id"), ["audio_cursor_ms"] = 0, ["elapsed_ms"] = new JsonObject() },
            ["submitted_section_ids"] = new JsonArray(), ["section_submission_reasons"] = new JsonObject(),
            ["section_started_at"] = new JsonObject(), ["section_deadlines"] = new JsonObject(), ["assessments"] = new JsonObject(),
            ["result"] = null, ["created_at"] = Iso(now), ["updated_at"] = Iso(now), ["started_at"] = Iso(now), ["creation_fingerprint"] = fingerprint
        };
        StartSection(data, exam, first, now);
        return data;
    }

    public static bool Expire(JsonObject data, JsonObject exam, DateTimeOffset now)
    {
        var submitted = Strings(data, "submitted_section_ids").ToHashSet(StringComparer.Ordinal);
        var due = Obj(data, "section_deadlines").Where(row => !submitted.Contains(row.Key) && DateTimeOffset.Parse(row.Value!.GetValue<string>(), CultureInfo.InvariantCulture) <= now).Select(row => row.Key).ToArray();
        foreach (var section in due)
        {
            Arr(data, "submitted_section_ids").Add(section);
            Obj(data, "section_submission_reasons")[section] = "deadline";
        }
        if (due.Length == 0) return false;
        data["version"] = Int(data, "version") + 1;
        data["updated_at"] = Iso(now);
        Refresh(data, exam);
        return true;
    }

    public static JsonObject Change(JsonObject data, JsonObject exam, JsonObject? audio, JsonObject payload, bool submit, string device, DateTimeOffset now)
    {
        if (Int(payload, "base_version") != Int(data, "version")) throw Conflict("EXAM_ATTEMPT_CONFLICT", data, now);
        if (device != Str(data, "active_device_id") && !OptionalBool(payload, "takeover")) throw Conflict("EXAM_DEVICE_CONFLICT", data, now);
        var selected = Strings(data, "section_ids").ToHashSet(StringComparer.Ordinal);
        var submitted = Strings(data, "submitted_section_ids").ToHashSet(StringComparer.Ordinal);
        if (!submit && submitted.SetEquals(selected)) throw new ExamException("EXAM_ATTEMPT_SUBMITTED", 409);
        var changed = (JsonObject)data.DeepClone();
        changed["active_device_id"] = device;
        if (submit)
        {
            var toSubmit = payload.ContainsKey("section_id") ? [Str(payload, "section_id")] : Strings(changed, "section_ids").ToArray();
            if (toSubmit.Any(section => !selected.Contains(section))) throw new ExamException("INVALID_EXAM_SECTION_SELECTION");
            foreach (var section in toSubmit)
                if (submitted.Add(section))
                {
                    Arr(changed, "submitted_section_ids").Add(section);
                    Obj(changed, "section_submission_reasons")[section] = "user";
                }
        }
        else
        {
            var patch = payload["responses"] as JsonObject;
            if (payload.ContainsKey("responses") && patch is null) throw new ExamException("INVALID_EXAM_RESPONSES");
            var lookup = new Dictionary<string, (string SectionId, JsonObject Item)>(StringComparer.Ordinal);
            foreach (var examSection in Objects(exam, "sections").Where(s => selected.Contains(Str(s, "id"))))
                foreach (var task in Objects(examSection, "tasks"))
                    foreach (var item in Objects(task, "items")) lookup.Add(Str(item, "id"), (Str(examSection, "id"), item));
            foreach (var pair in patch ?? new JsonObject())
            {
                if (!lookup.TryGetValue(pair.Key, out var item)) throw new ExamException("UNKNOWN_EXAM_RESPONSE");
                if (submitted.Contains(item.SectionId)) throw new ExamException("EXAM_SECTION_SUBMITTED", 409);
                if (pair.Value is null) throw new ExamException("INVALID_EXAM_RESPONSE");
                ExamGrading.ValidateResponse(item.Item, pair.Value);
                Obj(changed, "responses")[pair.Key] = pair.Value.DeepClone();
            }
            var progress = payload["progress"] as JsonObject;
            if (payload.ContainsKey("progress") && progress is null) throw new ExamException("INVALID_EXAM_REQUEST");
            progress ??= new JsonObject();
            if (progress.Any(entry => entry.Key is not ("section_id" or "task_id" or "audio_cursor_ms" or "elapsed_ms"))) throw new ExamException("INVALID_EXAM_REQUEST");
            var prior = Obj(changed, "progress");
            var sectionId = progress.ContainsKey("section_id") ? RequiredString(progress, "section_id", "INVALID_EXAM_SECTION_SELECTION") : Str(prior, "section_id");
            if (!selected.Contains(sectionId)) throw new ExamException("INVALID_EXAM_SECTION_SELECTION");
            if (submitted.Contains(sectionId) && progress.Count != 0) throw new ExamException("EXAM_SECTION_SUBMITTED", 409);
            var section = Section(exam, sectionId);
            var taskId = progress.ContainsKey("task_id") ? RequiredString(progress, "task_id", "INVALID_EXAM_PROGRESS_TASK") : (sectionId == Str(prior, "section_id") ? Str(prior, "task_id") : Str(Objects(section, "tasks").First(), "id"));
            if (!Objects(section, "tasks").Any(task => Str(task, "id") == taskId)) throw new ExamException("INVALID_EXAM_PROGRESS_TASK");
            var cursor = progress.ContainsKey("audio_cursor_ms") ? RequiredInt(progress, "audio_cursor_ms", "INVALID_EXAM_AUDIO_CURSOR") : Int(prior, "audio_cursor_ms");
            var duration = (audio?["source"] as JsonObject)?["duration_ms"]?.GetValue<int>() ?? 0;
            if (cursor < 0 || cursor > duration) throw new ExamException("INVALID_EXAM_AUDIO_CURSOR");
            var elapsed = progress["elapsed_ms"] as JsonObject ?? (!progress.ContainsKey("elapsed_ms") ? Obj(prior, "elapsed_ms") : throw new ExamException("INVALID_EXAM_ELAPSED_TIME"));
            var updatedElapsed = (JsonObject)Obj(prior, "elapsed_ms").DeepClone();
            foreach (var pair in elapsed)
            {
                if (!selected.Contains(pair.Key) || pair.Value is not JsonValue v || !v.TryGetValue<int>(out var ms) || ms < 0 || ms > 604800000)
                    throw new ExamException("INVALID_EXAM_ELAPSED_TIME");
                updatedElapsed[pair.Key] = ms;
            }
            StartSection(changed, exam, sectionId, now);
            changed["progress"] = new JsonObject { ["section_id"] = sectionId, ["task_id"] = taskId, ["audio_cursor_ms"] = cursor, ["elapsed_ms"] = updatedElapsed };
            var state = payload.ContainsKey("state") ? RequiredString(payload, "state", "INVALID_EXAM_ATTEMPT_STATE") : Str(changed, "state");
            if (state is not ("in_progress" or "interrupted")) throw new ExamException("INVALID_EXAM_ATTEMPT_STATE");
            changed["state"] = state;
        }
        changed["device_id"] = device;
        changed["version"] = Int(changed, "version") + 1;
        changed["updated_at"] = Iso(now);
        Refresh(changed, exam);
        return changed;
    }

    public static JsonObject Snapshot(JsonObject data, DateTimeOffset now)
    {
        var result = (JsonObject)data.DeepClone();
        result.Remove("creation_fingerprint");
        result["server_time"] = Iso(now);
        return result;
    }

    private static void StartSection(JsonObject data, JsonObject exam, string id, DateTimeOffset now)
    {
        var started = Obj(data, "section_started_at");
        if (started.ContainsKey(id)) return;
        started[id] = Iso(now);
        var limit = OptionalInt(Section(exam, id), "time_limit_seconds");
        if (Str(data, "mode") == "exam" && id is "reading" or "grammar" && limit is > 0)
            Obj(data, "section_deadlines")[id] = Iso(now.AddSeconds(limit.Value));
    }

    internal static void Refresh(JsonObject data, JsonObject exam)
    {
        var submitted = Strings(data, "submitted_section_ids").ToArray();
        var result = submitted.Length == 0 ? null : ExamGrading.Grade(exam, Obj(data, "responses"), submitted, Obj(data, "assessments"));
        data["result"] = result;
        if (submitted.ToHashSet(StringComparer.Ordinal).SetEquals(Strings(data, "section_ids")))
            data["state"] = Objects(result!, "sections").Any(s => Str(s, "status") == "pending") ? "grading_pending" : "graded";
    }

    private static ExamException Conflict(string code, JsonObject data, DateTimeOffset now) =>
        new(code, 409, new JsonObject { ["current_version"] = Int(data, "version"), ["attempt"] = Snapshot(data, now) });
    private static JsonObject Section(JsonObject exam, string id) => Objects(exam, "sections").First(s => Str(s, "id") == id);
    internal static string Iso(DateTimeOffset value) => value.UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture);
    private static JsonObject Obj(JsonObject parent, string key) => parent[key] as JsonObject ?? throw new InvalidDataException($"Missing object: {key}");
    private static JsonArray Arr(JsonObject parent, string key) => parent[key] as JsonArray ?? throw new InvalidDataException($"Missing array: {key}");
    private static IEnumerable<JsonObject> Objects(JsonObject parent, string key) => Arr(parent, key).Select(node => node as JsonObject ?? throw new InvalidDataException($"Invalid object in {key}"));
    private static IEnumerable<string> Strings(JsonObject parent, string key) => Arr(parent, key).Select(node => node?.GetValue<string>() ?? throw new InvalidDataException($"Invalid string in {key}"));
    private static string Str(JsonObject parent, string key) => parent[key]?.GetValue<string>() ?? throw new ExamException("INVALID_EXAM_REQUEST");
    private static int Int(JsonObject parent, string key) => OptionalInt(parent, key) ?? throw new ExamException("INVALID_EXAM_REQUEST");
    private static string RequiredString(JsonObject parent, string key, string error) => parent[key] is JsonValue v && v.TryGetValue<string>(out var value) ? value : throw new ExamException(error);
    private static int RequiredInt(JsonObject parent, string key, string error) => parent[key] is JsonValue v && v.TryGetValue<int>(out var value) ? value : throw new ExamException(error);
    private static int? OptionalInt(JsonObject parent, string key) => parent[key] is null ? null : parent[key] is JsonValue v && v.TryGetValue<int>(out var value) ? value : throw new ExamException("INVALID_EXAM_REQUEST");
    private static bool OptionalBool(JsonObject parent, string key) => parent[key] is null ? false : parent[key] is JsonValue v && v.TryGetValue<bool>(out var value) ? value : throw new ExamException("INVALID_EXAM_TAKEOVER");
}
