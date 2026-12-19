using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Exams.Packages;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>
/// Runs exam.schema.json and the import rules on draft content and reports problems by path. The draft documents are of open shape
/// (an edit may put anything anywhere), so paths are found by walking their JSON trees.
/// </summary>
public static partial class DraftValidation
{
    public static DraftValidationReport Diagnose(JsonObject exam, JsonObject? audio)
    {
        var errors = new List<ValidationIssue>();
        try
        {
            ExamPackageValidation.Check(exam);
            if (PackageSummary.StringsOf(exam["interactive_section_ids"]).Contains("listening"))
                ExamPackageValidation.CheckAudio(audio ?? throw new InvalidDataException("Listening is interactive but audio.json is missing"), exam);
            if (ExamPackageValidation.Revision(exam, audio) != exam["revision"]?.ToString())
                throw new InvalidDataException("Content revision differs from canonical exam/audio material");
        }
        catch (Exception error) when (error is InvalidDataException or InvalidOperationException or KeyNotFoundException or FormatException or ExamException or System.Text.Json.JsonException)
        {
            var message = error is ExamException examError ? examError.Code : error.Message;
            const string schemaPrefix = "Exam schema validation failed. ";
            if (message.StartsWith(schemaPrefix, StringComparison.Ordinal))
            {
                foreach (var part in message[schemaPrefix.Length..].Split(" | ", StringSplitOptions.RemoveEmptyEntries))
                {
                    var colon = part.IndexOf(": ", StringComparison.Ordinal);
                    errors.Add(new ValidationIssue(colon > 0 ? "/exam" + part[..colon].TrimStart('#') : null, colon > 0 ? part[(colon + 2)..] : part));
                }
            }
            else errors.Add(new ValidationIssue(Locate(exam, message), message));
        }
        return new DraftValidationReport(errors.Count == 0, errors);
    }

    /// <summary>Best-effort path for semantic errors that name an id ("… : reading-I").</summary>
    private static string? Locate(JsonObject exam, string message)
    {
        var ids = DraftPatch.Ids(exam);
        var named = IdToken().Matches(message).Select(match => match.Value.TrimEnd('.', ',', ')')).LastOrDefault(ids.Contains);
        return named is null ? null : PathOf(exam, named);
    }

    public static string? PathOf(JsonObject exam, string id)
    {
        string? Walk(JsonNode? node, string path)
        {
            if (node is JsonObject row)
            {
                if (row["id"]?.ToString() == id) return path;
                foreach (var (key, child) in row)
                    if (Walk(child, $"{path}/{key}") is { } found) return found;
            }
            else if (node is JsonArray array)
                for (var position = 0; position < array.Count; position++)
                {
                    var child = array[position];
                    if (Walk(child, child is JsonObject obj && obj["id"] is not null ? $"{path}/@{obj["id"]}" : $"{path}/{position}") is { } found) return found;
                }
            return null;
        }
        return Walk(exam["sections"], "/exam/sections");
    }

    [GeneratedRegex(@"[A-Za-z0-9][A-Za-z0-9._:-]*", RegexOptions.CultureInvariant)]
    private static partial Regex IdToken();
}
