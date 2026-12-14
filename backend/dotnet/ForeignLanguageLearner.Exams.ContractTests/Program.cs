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
    "service_scenario" => await Scenario(),
    "fingerprint" => new JsonObject { ["digest"] = ExamApplicationService.Fingerprint(input["value"]!) },
    "full_parity" => FullParity(),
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

async Task<JsonObject> Scenario()
{
    var time = new TestClock(now);
    var store = new MemoryExamStore(exam, input["audio"] as JsonObject);
    var service = new ExamApplicationService(store, time);
    var package = await service.StudentPackage(exam["id"]!.GetValue<string>(), null);
    var keyAccess = "";
    try { await service.PublicDownload(exam["id"]!.GetValue<string>(), exam["revision"]!.GetValue<string>(), "keys"); }
    catch (ExamException error) { keyAccess = error.Code; }
    var id = "b71ceeb6-b2ab-4efa-b460-19dc7fc45457";
    var changeId = "48b30ae2-fe0a-4398-90d9-ffdc6b4b1a2b";
    var create = new JsonObject { ["attempt_id"] = id, ["exam_id"] = exam["id"]!.DeepClone(), ["revision"] = exam["revision"]!.DeepClone(), ["mode"] = "exam", ["device_id"] = "device-a", ["section_ids"] = new JsonArray("reading") };
    var initial = await service.CreateAttempt("alice", create);
    var replayCreate = await service.CreateAttempt("alice", create);
    var item = ((JsonArray)((JsonObject)((JsonArray)((JsonObject)((JsonArray)exam["sections"]!).First(x => x!["id"]!.GetValue<string>() == "reading")!)["tasks"]!)[0]!)["items"]!)[0]!["id"]!.GetValue<string>();
    var change = new JsonObject { ["base_version"] = 1, ["change_id"] = changeId, ["device_id"] = "device-a", ["responses"] = new JsonObject { [item] = "" } };
    var updated = await service.Mutate("alice", id, change, false);
    var replay = await service.Mutate("alice", id, change, false);
    var otherOwner = "";
    try { await service.GetAttempt("bob", id); } catch (ExamException error) { otherOwner = error.Code; }
    var conflict = "";
    change["base_version"] = 2;
    try { await service.Mutate("alice", id, change, false); } catch (ExamException error) { conflict = error.Code; }
    time.Now = now.AddDays(10);
    var deadline = await service.GetAttempt("alice", id);
    return new JsonObject { ["package"] = package, ["keys_access"] = keyAccess, ["initial"] = initial, ["replay_create"] = replayCreate, ["updated"] = updated, ["replay"] = replay,
        ["other_owner"] = otherOwner, ["conflict"] = conflict, ["deadline"] = deadline };
}

JsonObject Expire()
{
    var attempt = (JsonObject)input["attempt"]!;
    var changed = AttemptTransitions.Expire(attempt, exam, now);
    return new JsonObject { ["changed"] = changed, ["attempt"] = attempt.DeepClone() };
}

JsonObject FullParity()
{
    var audio = input["audio"] as JsonObject;
    var canonical = (JsonObject)exam.DeepClone();
    canonical.Remove("revision");
    return new JsonObject {
        ["projection"] = StudentProjection.Exam(exam), ["audio"] = StudentProjection.Audio(audio),
        ["fingerprint"] = ExamApplicationService.Fingerprint(new JsonObject { ["exam"] = canonical, ["audio"] = audio?.DeepClone() }),
        ["grade"] = ExamGrading.Grade(exam, input["responses"] as JsonObject ?? new JsonObject(), ((JsonArray)exam["interactive_section_ids"]!).Select(x => x!.GetValue<string>()))
    };
}
