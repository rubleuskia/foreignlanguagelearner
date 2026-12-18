using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Exams;

/// <summary>Objective grading against an already validated private revision.</summary>
public static class ExamGrading
{
    private static readonly Lazy<Dictionary<int, string>> CaseFold = new(() =>
    {
        using var stream = typeof(ExamGrading).Assembly.GetManifestResourceStream("ForeignLanguageLearner.Exams.UnicodeCaseFold.json")
            ?? throw new InvalidOperationException("Unicode case-folding data missing");
        return JsonSerializer.Deserialize<Dictionary<int, string>>(stream)
            ?? throw new InvalidOperationException("Unicode case-folding data invalid");
    });

    public static JsonObject Grade(JsonObject exam, JsonObject responses, IEnumerable<string> sectionIds, JsonObject? assessments = null)
    {
        var selected = sectionIds.ToHashSet(StringComparer.Ordinal);
        var sections = new JsonArray();
        foreach (var section in Objects(exam, "sections"))
        {
            var sectionId = Str(section, "id");
            if (!selected.Contains(sectionId)) continue;
            var rows = new JsonArray();
            var taskAssessments = new JsonArray();
            var objective = 0;
            var assessmentTotal = 0;
            var pending = false;
            foreach (var task in Objects(section, "tasks"))
            {
                var taskId = Str(task, "id");
                var assessment = assessments?[taskId] as JsonObject;
                if (assessment is not null)
                {
                    taskAssessments.Add(assessment.DeepClone());
                    assessmentTotal += Number(assessment, "score_units");
                }
                foreach (var item in Objects(task, "items"))
                {
                    var itemId = Str(item, "id");
                    var mode = Str(Obj(item, "grading"), "mode");
                    var maximum = item["max_score_units"]?.GetValue<int>();
                    var answer = responses[itemId] ?? (Str(item, "response_type") == "multi_choice" ? new JsonArray() : JsonValue.Create("")!);
                    ValidateResponse(item, answer);
                    var row = new JsonObject { ["item_id"] = itemId, ["task_id"] = taskId, ["max_score_units"] = maximum };
                    if (mode is "ai_stub" or "manual")
                    {
                        var assessed = mode == "ai_stub" && assessment is not null;
                        row["status"] = assessed ? "assessed_at_task_level" : mode == "ai_stub" ? "pending_ai" : "pending_manual";
                        row["awarded_score_units"] = null;
                        pending |= !assessed;
                    }
                    else
                    {
                        var max = maximum ?? throw new InvalidDataException("Missing maximum for objective item");
                        var grading = Obj(item, "grading");
                        int score;
                        if (mode == "token_membership")
                        {
                            var accepted = Strings(grading, "accepted_answers").Select(value => NormalizeToken(value, grading)).ToHashSet(StringComparer.Ordinal);
                            var matched = Tokens(answer.GetValue<string>(), grading).Count(accepted.Contains);
                            score = matched * max / accepted.Count;
                            row["matched_token_count"] = matched;
                        }
                        else if (mode == "set")
                        {
                            var actual = ((JsonArray)answer).Select(value => value!.GetValue<string>()).ToHashSet(StringComparer.Ordinal);
                            score = Arr(grading, "accepted_answers").OfType<JsonArray>().Any(candidate => actual.SetEquals(candidate.Select(value => value!.GetValue<string>()))) ? max : 0;
                        }
                        else
                        {
                            var ignoreCase = Bool(grading, "ignore_case");
                            var actual = Normalize(answer.GetValue<string>(), ignoreCase);
                            score = Strings(grading, "accepted_answers").Any(candidate => Normalize(candidate, ignoreCase) == actual) ? max : 0;
                        }
                        objective += score;
                        row["status"] = score == max ? "correct" : score > 0 ? "partial" : "incorrect";
                        row["awarded_score_units"] = score;
                    }
                    rows.Add(row);
                }
            }
            sections.Add(new JsonObject
            {
                ["section_id"] = sectionId, ["status"] = pending ? "pending" : "graded",
                ["score_units"] = pending ? null : objective + assessmentTotal,
                ["objective_score_units"] = objective, ["max_score_units"] = Number(section, "max_score_units"),
                ["items"] = rows, ["task_assessments"] = taskAssessments
            });
        }
        return new JsonObject { ["exam_id"] = Str(exam, "id"), ["revision"] = Str(exam, "revision"), ["ai_integration"] = "pending_or_completed", ["sections"] = sections };
    }

    public static void ValidateResponse(JsonObject item, JsonNode answer)
    {
        if (Str(item, "response_type") == "multi_choice")
        {
            if (answer is not JsonArray array) throw new ExamException("INVALID_EXAM_RESPONSE");
            var values = new List<string>();
            foreach (var node in array)
            {
                if (node is not JsonValue value || !value.TryGetValue<string>(out var text)) throw new ExamException("INVALID_EXAM_RESPONSE");
                values.Add(text);
            }
            var allowed = OptionalStrings(item, "option_ids").ToHashSet(StringComparer.Ordinal);
            var max = (item["selection"] as JsonObject)?["max"]?.GetValue<int>() ?? 128;
            if (values.Count != values.Distinct(StringComparer.Ordinal).Count() || values.Count > 128 || values.Count > max || values.Any(value => !allowed.Contains(value)))
                throw new ExamException("INVALID_EXAM_RESPONSE");
            return;
        }
        if (answer is not JsonValue valueAnswer || !valueAnswer.TryGetValue<string>(out var answerText) || answerText.EnumerateRunes().Count() > 8000)
            throw new ExamException("INVALID_EXAM_RESPONSE");
        var options = OptionalStrings(item, "option_ids").ToArray();
        if (options.Length > 0 && answerText.Length > 0 && !options.Contains(answerText, StringComparer.Ordinal))
            throw new ExamException("INVALID_EXAM_RESPONSE_OPTION");
        var grading = Obj(item, "grading");
        if (Str(grading, "mode") == "token_membership" && Tokens(answerText, grading).Count > (grading["max_tokens"]?.GetValue<int>() ?? Arr(grading, "accepted_answers").Count))
            throw new ExamException("TOO_MANY_EXAM_TOKENS");
    }

    public static void ValidateMembership(JsonObject item)
    {
        var grading = Obj(item, "grading");
        var pattern = TokenPattern(grading);
        var accepted = Arr(grading, "accepted_answers");
        var matcher = new Regex($"\\A(?:{pattern})\\z", TokenOptions(grading), TimeSpan.FromSeconds(1));
        if (Str(item, "response_type") != "text" || accepted.Count == 0 ||
            accepted.Any(node => node is not JsonValue value || !value.TryGetValue<string>(out var text) || !matcher.IsMatch(text)))
            throw new InvalidDataException("Membership rules need explicit tokens matching the source alphabet and text input");
        if (accepted.Select(node => NormalizeToken(node!.GetValue<string>(), grading)).Distinct(StringComparer.Ordinal).Count() != accepted.Count ||
            Number(item, "max_score_units") % accepted.Count != 0)
            throw new InvalidDataException("Membership points must divide exactly across distinct accepted tokens");
        if ((grading["max_tokens"]?.GetValue<int>() ?? accepted.Count) != accepted.Count)
            throw new InvalidDataException("Token capacity must match the original answer slots");
    }

    private static HashSet<string> Tokens(string value, JsonObject grading)
    {
        return Regex.Matches(value, TokenPattern(grading), TokenOptions(grading), TimeSpan.FromSeconds(1))
            .Select(match => NormalizeToken(match.Value, grading)).ToHashSet(StringComparer.Ordinal);
    }

    private static string TokenPattern(JsonObject grading)
    {
        var pattern = grading["token_pattern"]?.GetValue<string>() ?? "[0-9]+";
        if (pattern != "[0-9]+" && (!Regex.IsMatch(pattern, @"^\[[A-Z]-[A-Z]\]\z", RegexOptions.CultureInvariant) || pattern[1] > pattern[3]))
            throw new InvalidDataException("Token pattern must be ASCII digits or an uppercase letter range");
        return pattern;
    }

    private static RegexOptions TokenOptions(JsonObject grading) =>
        RegexOptions.CultureInvariant | (Bool(grading, "ignore_case") ? RegexOptions.IgnoreCase | RegexOptions.ECMAScript : RegexOptions.None);

    private static string NormalizeToken(string value, JsonObject grading) => Bool(grading, "ignore_case") ? value.ToUpperInvariant() : value;

    private static string Normalize(string value, bool ignoreCase)
    {
        var normalized = value.Normalize(NormalizationForm.FormC).Trim(' ', '\t', '\n', '\r', '\v', '\f', '\u001c', '\u001d', '\u001e', '\u001f', '\u0085', '\u00a0', '\u1680', '\u2000', '\u2001', '\u2002', '\u2003', '\u2004', '\u2005', '\u2006', '\u2007', '\u2008', '\u2009', '\u200a', '\u2028', '\u2029', '\u202f', '\u205f', '\u3000');
        if (!ignoreCase) return normalized;
        var result = new StringBuilder();
        foreach (var rune in normalized.EnumerateRunes())
            result.Append(CaseFold.Value.TryGetValue(rune.Value, out var mapped) ? mapped : rune.ToString());
        return result.ToString();
    }

    private static JsonObject Obj(JsonObject parent, string key) => parent[key] as JsonObject ?? throw new InvalidDataException($"Missing object: {key}");
    private static JsonArray Arr(JsonObject parent, string key) => parent[key] as JsonArray ?? throw new InvalidDataException($"Missing array: {key}");
    private static IEnumerable<JsonObject> Objects(JsonObject parent, string key) => Arr(parent, key).Select(node => node as JsonObject ?? throw new InvalidDataException($"Invalid object in {key}"));
    private static IEnumerable<string> Strings(JsonObject parent, string key) => Arr(parent, key).Select(node => node?.GetValue<string>() ?? throw new InvalidDataException($"Invalid string in {key}"));
    private static IEnumerable<string> OptionalStrings(JsonObject parent, string key) => parent[key] is null ? [] : Strings(parent, key);
    private static string Str(JsonObject parent, string key) => parent[key]?.GetValue<string>() ?? throw new InvalidDataException($"Missing string: {key}");
    private static int Number(JsonObject parent, string key) => parent[key]?.GetValue<int>() ?? throw new InvalidDataException($"Missing integer: {key}");
    private static bool Bool(JsonObject parent, string key) => parent[key]?.GetValue<bool>() ?? false;
}
