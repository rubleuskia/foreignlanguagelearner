using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams;

// Test adapter: compare the .NET result against the Python reference with JSON on stdin.
var input = JsonNode.Parse(Console.In.ReadToEnd()) as JsonObject
    ?? throw new InvalidDataException("Expected a JSON object");
var operation = input["operation"]?.GetValue<string>();
var exam = (JsonObject)input["exam"]!;
var now = DateTimeOffset.FromUnixTimeSeconds(input["now"]?.GetValue<long>() ?? 0);
JsonObject output;
try
{
output = operation switch
{
    "grade" => ExamGrading.Grade(exam, (JsonObject)input["responses"]!, ((JsonArray)input["section_ids"]!).Select(x => x!.GetValue<string>()), input["assessments"] as JsonObject),
    "new_attempt" => AttemptTransitions.New(input["owner"]!.GetValue<string>(), input["attempt_id"]!.GetValue<string>(), input["device_id"]!.GetValue<string>(), exam, ((JsonArray)input["section_ids"]!).Select(x => x!.GetValue<string>()).ToArray(), input["mode"]!.GetValue<string>(), input["fingerprint"]!.GetValue<string>(), now),
    "change_attempt" => AttemptTransitions.Change((JsonObject)input["attempt"]!, exam, input["audio"] as JsonObject, (JsonObject)input["payload"]!, input["submit"]!.GetValue<bool>(), input["device_id"]!.GetValue<string>(), now),
    "expire_attempt" => Expire(),
    _ => new JsonObject
    {
        ["exam"] = StudentProjection.Exam(exam),
        ["audio"] = StudentProjection.Audio(input["audio"] as JsonObject)
    }
};
}
catch (ExamException error)
{
    output = new JsonObject { ["error"] = error.Code, ["status"] = error.Status, ["details"] = error.Details?.DeepClone() };
}
Console.WriteLine(output.ToJsonString());

JsonObject Expire()
{
    var attempt = (JsonObject)input["attempt"]!;
    var changed = AttemptTransitions.Expire(attempt, exam, now);
    return new JsonObject { ["changed"] = changed, ["attempt"] = attempt.DeepClone() };
}
