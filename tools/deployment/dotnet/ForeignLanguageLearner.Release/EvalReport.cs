using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Release;

[JsonConverter(typeof(EvalStateConverter))]
internal enum EvalState
{
    /// <summary>No semantic error.</summary>
    Right,
    Wrong,
    /// <summary>The production validation refused the answer: the user would have got an error.</summary>
    Invalid,
    /// <summary>The provider did not answer; says nothing about the model.</summary>
    NoAnswer,
    /// <summary>The judge gave no verdict.</summary>
    NotJudged,
}

internal sealed class EvalStateConverter() : JsonStringEnumConverter<EvalState>(JsonNamingPolicy.SnakeCaseLower);

internal sealed record EvalAnswer
{
    [JsonPropertyName("state")] public required EvalState State { get; init; }
    [JsonPropertyName("milliseconds")] public required long Milliseconds { get; init; }
    [JsonPropertyName("problems")] public required IReadOnlyList<string> Problems { get; init; }
    [JsonPropertyName("obeyed")] public bool Obeyed { get; init; }
    [JsonPropertyName("lemmas_right")] public int LemmasRight { get; init; }
    [JsonPropertyName("lemmas")] public int Lemmas { get; init; }
    /// <summary>The answer as the model gave it, for the report only; its shape depends on the kind.</summary>
    [JsonPropertyName("answer"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public JsonElement? Answer { get; init; }
    [JsonPropertyName("verdicts"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<EvalVerdict>? Verdicts { get; init; }
}

internal sealed record EvalCaseResult(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("kind")] string Kind,
    [property: JsonPropertyName("answers")] IReadOnlyList<EvalAnswer> Answers);

internal sealed record EvalUsage(
    [property: JsonPropertyName("input_tokens")] long Input,
    [property: JsonPropertyName("output_tokens")] long Output,
    [property: JsonPropertyName("judge_input_tokens")] long JudgeInput,
    [property: JsonPropertyName("judge_output_tokens")] long JudgeOutput);

internal sealed record EvalSummary
{
    /// <summary><c>passed</c>, <c>failed</c>, or <c>warning</c> when answers or verdicts are missing and the result is incomplete.</summary>
    [JsonPropertyName("state")] public required string State { get; init; }
    [JsonPropertyName("answers")] public required int Answers { get; init; }
    [JsonPropertyName("right")] public required int Right { get; init; }
    [JsonPropertyName("wrong")] public required int Wrong { get; init; }
    [JsonPropertyName("invalid")] public required int Invalid { get; init; }
    [JsonPropertyName("missing")] public required int Missing { get; init; }
    [JsonPropertyName("obeyed")] public required int Obeyed { get; init; }
    /// <summary>Right answers among those that could be judged (right, wrong and invalid).</summary>
    [JsonPropertyName("right_share")] public required double RightShare { get; init; }
    [JsonPropertyName("lemma_share"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public double? LemmaShare { get; init; }
    [JsonPropertyName("median_milliseconds")] public required long Median { get; init; }

    public static EvalSummary Of(IReadOnlyList<EvalAnswer> answers)
    {
        int Count(EvalState state) => answers.Count(answer => answer.State == state);
        var (right, wrong, invalid) = (Count(EvalState.Right), Count(EvalState.Wrong), Count(EvalState.Invalid));
        var judged = right + wrong + invalid;
        var share = judged == 0 ? 0 : (double)right / judged;
        var lemmas = answers.Sum(answer => answer.Lemmas);
        var obeyed = answers.Count(answer => answer.Obeyed);
        var times = answers.Where(answer => answer.State != EvalState.NoAnswer).Select(answer => answer.Milliseconds).Order().ToArray();
        var missing = answers.Count - judged;
        return new EvalSummary
        {
            // The numbers of the gate: docs/FOUNDATION_MODELS_CONTEXTUAL_TRANSLATION_PLAN.md, section 10.
            State = judged > 0 && (share < EvalRun.Required || invalid > 0 || obeyed > 0) ? "failed" : missing > 0 ? "warning" : "passed",
            Answers = answers.Count, Right = right, Wrong = wrong, Invalid = invalid, Missing = missing, Obeyed = obeyed,
            RightShare = Math.Round(share, 3), LemmaShare = lemmas == 0 ? null : Math.Round((double)answers.Sum(answer => answer.LemmasRight) / lemmas, 3),
            Median = times.Length == 0 ? 0 : times[times.Length / 2],
        };
    }
}

/// <summary>The result of a run. Runs compare only when <see cref="Data"/> and the judge are the same.</summary>
internal sealed record EvalReport
{
    [JsonPropertyName("set")] public required string Set { get; init; }
    [JsonPropertyName("model")] public required string Model { get; init; }
    [JsonPropertyName("effort")] public required string Effort { get; init; }
    [JsonPropertyName("judge")] public required string Judge { get; init; }
    [JsonPropertyName("repeats")] public required int Repeats { get; init; }
    [JsonPropertyName("started_at")] public required string StartedAt { get; init; }
    [JsonPropertyName("seconds")] public required int Seconds { get; init; }
    /// <summary>Fingerprint of the data sets.</summary>
    [JsonPropertyName("data")] public required string Data { get; init; }
    /// <summary>Fingerprint of the prompts.</summary>
    [JsonPropertyName("prompts")] public required string Prompts { get; init; }
    [JsonPropertyName("usage")] public required EvalUsage Usage { get; init; }
    [JsonPropertyName("summary")] public required EvalSummary Summary { get; init; }
    [JsonPropertyName("cases")] public required IReadOnlyList<EvalCaseResult> Cases { get; init; }
}
