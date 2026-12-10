namespace ForeignLanguageLearner.Exams;

public sealed class ExamException(string code, int status = 400, System.Text.Json.Nodes.JsonObject? details = null) : Exception(code)
{
    public string Code { get; } = code;
    public int Status { get; } = status;
    public System.Text.Json.Nodes.JsonObject? Details { get; } = details;
}
