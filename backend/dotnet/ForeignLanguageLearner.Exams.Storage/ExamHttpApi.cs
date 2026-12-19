using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Exams.Aws;

public static class ExamHttpApi
{
    /// <summary>
    /// Routes an exam request of the Lambda API and returns the typed response document; hosts serialize it by its runtime type.
    /// Request bodies are parsed as a <see cref="JsonObject"/> because the change digest covers the client's exact payload; each is
    /// read into its typed request at once.
    /// </summary>
    public static async Task<object> Route(ExamApplicationService exam, CloudRequest request, string owner, CancellationToken cancellation)
    {
        var id = request.Path("id") ?? "";
        var revision = request.Path("revision") ?? "";
        var task = request.Path("task_id") ?? "";
        return request.Route switch
        {
            "GET /v1/exams" => await exam.Catalog(cancellation),
            "GET /v1/exams/{id}" => await exam.StudentPackage(id, null, cancellation),
            "GET /v1/exams/{id}/revisions/{revision}" => await exam.StudentPackage(id, revision, cancellation),
            "GET /v1/exams/{id}/revisions/{revision}/sources/{source_id}/download" =>
                await exam.PublicDownload(id, revision, request.Path("source_id") ?? "", cancellation),
            "GET /v1/exam-attempts" => await exam.ListAttempts(owner, cancellation),
            "POST /v1/exam-attempts" => await exam.CreateAttempt(owner, CreateAttemptRequest.Read(Body()), cancellation),
            "GET /v1/exam-attempts/{id}" => await exam.GetAttempt(owner, id, cancellation),
            "PUT /v1/exam-attempts/{id}" => await exam.Mutate(owner, id, AttemptChangeRequest.Read(Body()), false, cancellation),
            "POST /v1/exam-attempts/{id}/submit" => await exam.Mutate(owner, id, AttemptChangeRequest.Read(Body()), true, cancellation),
            "GET /v1/exam-attempts/{id}/assessment/{task_id}" =>
                await exam.AssessmentInput(owner, id, task, request.Query("feedback_language") ?? "pl", cancellation),
            "POST /v1/exam-attempts/{id}/assessment/{task_id}" => await Grade(),
            _ => throw new CloudException("NOT_FOUND", 404),
        };

        JsonObject Body() => JsonNode.Parse(request.Body(262_144).GetRawText()) is JsonObject value ? value : throw new ExamException("INVALID_EXAM_REQUEST");
        Task<ExamAttempt> Grade()
        {
            var body = AssessmentSubmission.Read(Body());
            if (!body.IsComplete) throw new ExamException("INVALID_EXAM_REQUEST");
            TranslationText.InferenceSettings(body.Provenance.Raw);
            return exam.RecordAssessment(owner, id, task, body.Result.Value, body.Provenance.Value, serverVerified: false, cancellation);
        }
    }
}
