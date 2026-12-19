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

    public static ExamResult Grade(ExamPaper exam, IReadOnlyDictionary<string, ExamAnswer> responses, IEnumerable<string> sectionIds,
        IReadOnlyDictionary<string, TaskAssessment>? assessments = null)
    {
        var selected = sectionIds.ToHashSet(StringComparer.Ordinal);
        var sections = new List<SectionResult>();
        foreach (var section in exam.Sections)
        {
            if (!selected.Contains(section.Id)) continue;
            var rows = new List<ItemResult>();
            var taskAssessments = new List<TaskAssessment>();
            var objective = 0;
            var assessmentTotal = 0;
            var pending = false;
            foreach (var task in section.Tasks)
            {
                var assessment = assessments?.GetValueOrDefault(task.Id);
                if (assessment is not null)
                {
                    taskAssessments.Add(assessment);
                    assessmentTotal += assessment.ScoreUnits;
                }
                foreach (var item in task.Items)
                {
                    var mode = item.Grading.Mode;
                    var maximum = item.MaxScoreUnits;
                    var answer = responses.GetValueOrDefault(item.Id) ?? (item.IsMultiChoice ? ExamAnswer.FromChoices([]) : ExamAnswer.FromText(""));
                    ValidateResponse(item, answer);
                    if (mode is "ai_stub" or "manual")
                    {
                        var assessed = mode == "ai_stub" && assessment is not null;
                        pending |= !assessed;
                        rows.Add(new ItemResult
                        {
                            ItemId = item.Id, TaskId = task.Id, MaxScoreUnits = maximum, AwardedScoreUnits = null,
                            Status = assessed ? ItemGradeStatus.AssessedAtTaskLevel : mode == "ai_stub" ? ItemGradeStatus.PendingAi : ItemGradeStatus.PendingManual,
                        });
                        continue;
                    }
                    var max = maximum ?? throw new InvalidDataException("Missing maximum for objective item");
                    var grading = item.Grading;
                    int score;
                    int? matchedTokens = null;
                    if (mode == "token_membership")
                    {
                        var accepted = grading.AcceptedAnswers.Select(value => NormalizeToken(value.RequireText(), grading)).ToHashSet(StringComparer.Ordinal);
                        var matched = Tokens(answer.RequireText(), grading).Count(accepted.Contains);
                        score = matched * max / accepted.Count;
                        matchedTokens = matched;
                    }
                    else if (mode == "set")
                    {
                        var actual = answer.RequireChoices().ToHashSet(StringComparer.Ordinal);
                        score = grading.AcceptedAnswers.Where(candidate => candidate.Choices is not null).Any(candidate => actual.SetEquals(candidate.Choices!)) ? max : 0;
                    }
                    else
                    {
                        var ignoreCase = grading.IgnoreCase ?? false;
                        var actual = Normalize(answer.RequireText(), ignoreCase);
                        score = grading.AcceptedAnswers.Select(candidate => candidate.RequireText()).Any(candidate => Normalize(candidate, ignoreCase) == actual) ? max : 0;
                    }
                    objective += score;
                    rows.Add(new ItemResult
                    {
                        ItemId = item.Id, TaskId = task.Id, MaxScoreUnits = maximum, MatchedTokenCount = matchedTokens,
                        Status = score == max ? ItemGradeStatus.Correct : score > 0 ? ItemGradeStatus.Partial : ItemGradeStatus.Incorrect,
                        AwardedScoreUnits = score,
                    });
                }
            }
            sections.Add(new SectionResult
            {
                SectionId = section.Id, Status = pending ? SectionGradeStatus.Pending : SectionGradeStatus.Graded,
                ScoreUnits = pending ? null : objective + assessmentTotal,
                ObjectiveScoreUnits = objective, MaxScoreUnits = section.MaxScoreUnits,
                Items = rows, TaskAssessments = taskAssessments,
            });
        }
        return new ExamResult { ExamId = exam.Id, Revision = exam.Revision, Sections = sections };
    }

    public static void ValidateResponse(ExamItem item, ExamAnswer answer)
    {
        if (item.IsMultiChoice)
        {
            if (answer.Choices is not { } values) throw new ExamException("INVALID_EXAM_RESPONSE");
            var allowed = (item.OptionIds ?? []).ToHashSet(StringComparer.Ordinal);
            var max = item.Selection?.Max ?? 128;
            if (values.Count != values.Distinct(StringComparer.Ordinal).Count() || values.Count > 128 || values.Count > max || values.Any(value => !allowed.Contains(value)))
                throw new ExamException("INVALID_EXAM_RESPONSE");
            return;
        }
        if (answer.Text is not { } answerText || answerText.EnumerateRunes().Count() > 8000)
            throw new ExamException("INVALID_EXAM_RESPONSE");
        var options = (item.OptionIds ?? []).ToArray();
        if (options.Length > 0 && answerText.Length > 0 && !options.Contains(answerText, StringComparer.Ordinal))
            throw new ExamException("INVALID_EXAM_RESPONSE_OPTION");
        var grading = item.Grading;
        if (grading.Mode == "token_membership" && Tokens(answerText, grading).Count > (grading.MaxTokens ?? grading.AcceptedAnswers.Count))
            throw new ExamException("TOO_MANY_EXAM_TOKENS");
    }

    /// <summary>Package validation of a <c>token_membership</c> item.</summary>
    public static void ValidateMembership(ExamItem item)
    {
        var grading = item.Grading;
        var pattern = TokenPattern(grading);
        var accepted = grading.AcceptedAnswers;
        var matcher = new Regex($"\\A(?:{pattern})\\z", TokenOptions(grading), TimeSpan.FromSeconds(1));
        if (item.ResponseType != "text" || accepted.Count == 0 || accepted.Any(answer => answer.Text is not { } text || !matcher.IsMatch(text)))
            throw new InvalidDataException("Membership rules need explicit tokens matching the source alphabet and text input");
        if (accepted.Select(answer => NormalizeToken(answer.Text!, grading)).Distinct(StringComparer.Ordinal).Count() != accepted.Count ||
            (item.MaxScoreUnits ?? throw new InvalidDataException("Missing integer: max_score_units")) % accepted.Count != 0)
            throw new InvalidDataException("Membership points must divide exactly across distinct accepted tokens");
        if ((grading.MaxTokens ?? accepted.Count) != accepted.Count)
            throw new InvalidDataException("Token capacity must match the original answer slots");
    }

    private static HashSet<string> Tokens(string value, ItemGrading grading)
    {
        return Regex.Matches(value, TokenPattern(grading), TokenOptions(grading), TimeSpan.FromSeconds(1))
            .Select(match => NormalizeToken(match.Value, grading)).ToHashSet(StringComparer.Ordinal);
    }

    private static string TokenPattern(ItemGrading grading)
    {
        var pattern = grading.TokenPattern ?? "[0-9]+";
        if (pattern != "[0-9]+" && (!Regex.IsMatch(pattern, @"^\[[A-Z]-[A-Z]\]\z", RegexOptions.CultureInvariant) || pattern[1] > pattern[3]))
            throw new InvalidDataException("Token pattern must be ASCII digits or an uppercase letter range");
        return pattern;
    }

    private static RegexOptions TokenOptions(ItemGrading grading) =>
        RegexOptions.CultureInvariant | (grading.IgnoreCase == true ? RegexOptions.IgnoreCase | RegexOptions.ECMAScript : RegexOptions.None);

    private static string NormalizeToken(string value, ItemGrading grading) => grading.IgnoreCase == true ? value.ToUpperInvariant() : value;

    private static string Normalize(string value, bool ignoreCase)
    {
        var normalized = value.Normalize(NormalizationForm.FormC).Trim(' ', '\t', '\n', '\r', '\v', '\f', '\u001c', '\u001d', '\u001e', '\u001f', '\u0085', '\u00a0', '\u1680', '\u2000', '\u2001', '\u2002', '\u2003', '\u2004', '\u2005', '\u2006', '\u2007', '\u2008', '\u2009', '\u200a', '\u2028', '\u2029', '\u202f', '\u205f', '\u3000');
        if (!ignoreCase) return normalized;
        var result = new StringBuilder();
        foreach (var rune in normalized.EnumerateRunes())
            result.Append(CaseFold.Value.TryGetValue(rune.Value, out var mapped) ? mapped : rune.ToString());
        return result.ToString();
    }
}
