using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Exams.Aws;

public static class ExamHttpApi
{
    public static Task<JsonObject> Route(ExamApplicationService exam, CloudRequest request, string owner, CancellationToken cancellation)
    {
        var id = request.Path("id") ?? "";
        var revision = request.Path("revision") ?? "";
        var task = request.Path("task_id") ?? "";
        return request.Route switch
        {
            "GET /v1/exams" => exam.Catalog(cancellation),
            "GET /v1/exams/{id}" => exam.StudentPackage(id, null, cancellation),
            "GET /v1/exams/{id}/revisions/{revision}" => exam.StudentPackage(id, revision, cancellation),
            "GET /v1/exams/{id}/revisions/{revision}/sources/{source_id}/download" => exam.PublicDownload(id, revision, request.Path("source_id") ?? "", cancellation),
            "GET /v1/exam-attempts" => exam.ListAttempts(owner, cancellation),
            "POST /v1/exam-attempts" => exam.CreateAttempt(owner, Body(), cancellation),
            "GET /v1/exam-attempts/{id}" => exam.GetAttempt(owner, id, cancellation),
            "PUT /v1/exam-attempts/{id}" => exam.Mutate(owner, id, Body(), false, cancellation),
            "POST /v1/exam-attempts/{id}/submit" => exam.Mutate(owner, id, Body(), true, cancellation),
            "GET /v1/exam-attempts/{id}/assessment/{task_id}" => exam.AssessmentInput(owner, id, task, request.Query("feedback_language") ?? "pl", cancellation),
            "POST /v1/exam-attempts/{id}/assessment/{task_id}" => Grade(),
            _ => throw new CloudException("NOT_FOUND", 404),
        };

        JsonObject Body() => JsonNode.Parse(request.Body(262_144).GetRawText()) is JsonObject value ? value : throw new ExamException("INVALID_EXAM_REQUEST");
        Task<JsonObject> Grade()
        {
            var body = Body();
            if (body.Count != 2 || body["result"] is not JsonObject result || body["provenance"] is not JsonObject provenance)
                throw new ExamException("INVALID_EXAM_REQUEST");
            TranslationText.InferenceSettings(JsonSerializer.SerializeToElement(provenance));
            return exam.RecordAssessment(owner, id, task, result, provenance, serverVerified: false, cancellation);
        }
    }
}
