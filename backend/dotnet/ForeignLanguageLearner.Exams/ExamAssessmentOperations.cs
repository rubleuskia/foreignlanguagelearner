using System.Text;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams;

public sealed partial class ExamApplicationService
{
    public async Task<JsonObject> AssessmentInput(string owner, string attemptId, string taskId, string feedbackLanguage,
        CancellationToken cancellation = default)
    {
        var attempt = await GetAttempt(owner, attemptId, cancellation);
        var exam = (await Revision(String(attempt, "exam_id"), String(attempt, "revision"), cancellation)).Exam;
        var task = AssessmentTask(attempt, exam, taskId);
        try
        {
            return new JsonObject
            {
                ["request"] = AssessmentContract.BuildRequest(exam, taskId, (JsonObject)attempt["responses"]!, feedbackLanguage),
                ["contract"] = AssessmentContract.Compile(task, String(exam, "id")),
            };
        }
        catch (InvalidAssessmentException) { throw new ExamException("INVALID_ASSESSMENT"); }
    }

    public async Task<JsonObject> RecordAssessment(string owner, string attemptId, string taskId, JsonObject result, JsonObject provenance,
        bool serverVerified, CancellationToken cancellation = default)
    {
        Owner(owner);
        attemptId = NormalizeUuid(attemptId);
        Fields(provenance, ["provider", "mode", "model", "reasoning_effort", "revision", "contract_sha256", "request_id", "request_sha256", "prompt_version"],
            ["provider", "mode", "model", "reasoning_effort", "revision", "contract_sha256"]);
        var mode = provenance["mode"]?.ToString();
        if (provenance["provider"]?.ToString() != "openai" || mode is not ("personalKey" or "subscription" or "operator") ||
            provenance.Any(field => field.Value is not JsonValue text || !text.TryGetValue<string>(out var value) || value.EnumerateRunes().Count() > 500))
            throw new ExamException("INVALID_EXAM_ASSESSMENT_PROVENANCE");
        if (!serverVerified && mode != "personalKey") throw new ExamException("UNVERIFIED_SERVER_ASSESSMENT", 403);

        for (var retry = 0; retry < MaxRetries; retry++)
        {
            var attempt = await ReadAttempt(owner, attemptId, cancellation);
            var revision = String(attempt, "revision");
            var exam = (await Revision(String(attempt, "exam_id"), revision, cancellation)).Exam;
            var task = AssessmentTask(attempt, exam, taskId);
            JsonObject contract;
            try { contract = AssessmentContract.Compile(task, String(exam, "id")); }
            catch (InvalidAssessmentException) { throw new ExamException("INVALID_ASSESSMENT"); }
            if (provenance["revision"]?.ToString() != revision || !JsonNode.DeepEquals(provenance["contract_sha256"], contract["contract_sha256"]))
                throw new ExamException("EXAM_ASSESSMENT_REVISION_CONFLICT", 409);
            JsonObject record;
            try { record = AssessmentContract.Grade(contract, result); }
            catch (InvalidAssessmentException) { throw new ExamException("INVALID_EXAM_ASSESSMENT_RESULT"); }
            record["task_id"] = taskId;
            record["origin"] = serverVerified ? "server_provider" : "client_personal_key";
            record["provenance"] = provenance.DeepClone();
            record["source_refs"] = contract["source_refs"]?.DeepClone();
            var assessments = (JsonObject)attempt["assessments"]!;
            if (assessments[taskId] is { } previous)
            {
                if (!JsonNode.DeepEquals(previous, record)) throw new ExamException("EXAM_ASSESSMENT_ALREADY_RECORDED", 409);
                return AttemptTransitions.Snapshot(attempt, clock.GetUtcNow());
            }
            var version = attempt["version"]!.GetValue<int>();
            var now = clock.GetUtcNow();
            assessments[taskId] = record;
            attempt["version"] = version + 1;
            attempt["updated_at"] = AttemptTransitions.Iso(now);
            AttemptTransitions.Refresh(attempt, exam);
            if (await store.TryReplaceAttempt(owner, attempt, version, cancellation)) return AttemptTransitions.Snapshot(attempt, now);
        }
        throw new ExamException("EXAM_ATTEMPT_CONFLICT", 409);
    }

    private static JsonObject AssessmentTask(JsonObject attempt, JsonObject exam, string taskId)
    {
        var matches = ((JsonArray)exam["sections"]!).OfType<JsonObject>().SelectMany(section =>
            ((JsonArray)section["tasks"]!).OfType<JsonObject>().Where(task => task["id"]?.ToString() == taskId)
                .Select(task => (Section: String(section, "id"), Task: task))).Take(2).ToArray();
        if (matches.Length != 1) throw new ExamException("EXAM_TASK_NOT_FOUND", 404);
        var match = matches[0];
        if (!StringArray((JsonArray)attempt["section_ids"]!).Contains(match.Section) ||
            !StringArray((JsonArray)attempt["submitted_section_ids"]!).Contains(match.Section))
            throw new ExamException("EXAM_ASSESSMENT_NOT_READY", 409);
        if (!AssessmentContract.IsAssessmentTask(match.Task)) throw new ExamException("EXAM_TASK_NOT_ASSESSABLE");
        return match.Task;
    }
}
