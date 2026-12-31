using System.Text.Json.Serialization;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Release;

namespace ForeignLanguageLearner.CloudControl;

/// <summary>
/// The quality checks started from the panel (docs/EVALS.md): how a model translates the examples of <c>tools/evals</c>, which spends
/// OpenAI credits, and whether the word timings of the books aligned on this computer follow the audio, which is free. The operation
/// record keeps what the panel shows; the full report goes to <c>evals/&lt;operation&gt;.json</c>.
/// </summary>
internal sealed class ControlEvals(string root, string directory)
{
    private const string Timings = "timings";
    /// <summary>What the operator types to agree to a paid run.</summary>
    private const string Consent = "eval";

    /// <summary>Refuses a request before anything is recorded or spent.</summary>
    public static void Validate(OperationRequest body)
    {
        if (body.Mode.Value == Timings) return;
        Options(body);
        if (body.Confirm.Value != Consent) throw new ControlError($"Подтвердите платный запуск вводом слова {Consent}.");
    }

    private static EvalOptions Options(OperationRequest body)
    {
        var set = body.Mode.Value ?? "all";
        if (set != "all" && !EvalData.Sets.Contains(set, StringComparer.Ordinal)) throw new ControlError("Неизвестный набор эвалов.");
        try { return EvalOptions.Create(set, body.Model.Value); }
        catch (ArgumentException) { throw new ControlError("Неизвестная модель."); }
    }

    public Task Run(OperationRun run, ControlConfig config, OperationRequest body) =>
        body.Mode.Value == Timings ? CheckBooks(run) : Translate(run, config, Options(body));

    private async Task Translate(OperationRun run, ControlConfig config, EvalOptions options)
    {
        run.Phase("evals");
        run.Update(new EvalSelected(options.Set, options.Model));
        var data = EvalData.Load(root, options.Set);
        var secret = config.Context.GetValueOrDefault("openaiSecretArn") ?? throw new ControlError("Укажите ARN секрета OpenAI в настройках.");
        var aws = new ControlAws(root, config);
        await aws.Identity();
        using var http = CloudHttp.CreateClient();
        http.Timeout = Timeout.InfiniteTimeSpan;
        var openAi = await EvalCommand.Provider(http, aws.Cli, secret);
        EvalReport report;
        try { report = await new EvalRun(data, options, openAi, Progress(run, step: 1)).Run(); }
        catch (InferenceFailure error) { throw new ControlError($"OpenAI отклонил запросы: {error.Reason.Name()}."); }
        await Save(run, report);
        var broken = report.Cases.Where(item => item.Answers.Any(answer => answer.State != EvalState.Right || answer.Problems.Count > 0));
        run.Update(new EvalFinished(report with { Cases = broken.Select(Shorten).ToArray() }, report.Summary.State == "passed" ? "passed" : "warning",
            report.Summary.State switch
            {
                "passed" => null, "failed" => "Качество ниже порога: разберите примеры с ошибками.", _ => "Часть ответов или оценок не получена, результат неполный.",
            }));
    }

    /// <summary>The panel shows the problems of an answer and the translation, not the full verdicts.</summary>
    private static EvalCaseResult Shorten(EvalCaseResult item) => item with { Answers = item.Answers.Select(answer => answer with { Verdicts = null }).ToArray() };

    private async Task CheckBooks(OperationRun run)
    {
        run.Phase("timings");
        run.Update(new EvalSelected(Timings, null));
        var results = Path.Combine(directory, "local-alignment", "results");
        if (!Directory.Exists(results)) throw new ControlError("На этом компьютере нет результатов локального alignment (local-alignment/results).");
        var report = await BookTimingCheck.CheckAll(results, Progress(run, step: 100));
        await Save(run, report);
        run.Update(new TimingsFinished(report, report.Books.Count == 0 ? "passed" : "warning",
            report.Books.Count == 0 ? null : $"Книг с текстом без озвучки: {report.Books.Count} из {report.Checked}."));
    }

    private async Task Save<T>(OperationRun run, T report)
    {
        var file = Path.Combine(ControlJobs.PrivateDirectory(Path.Combine(directory, "evals")), $"{run.Id}.json");
        await File.WriteAllTextAsync(file, EvalJson.Text(report, indented: true));
        run.Log($"Полный отчёт: {file}");
    }

    /// <summary>Writes the progress into the record at every <paramref name="step"/>; reports from parallel work may arrive out of order.</summary>
    private static Action<int, int> Progress(OperationRun run, int step)
    {
        var gate = new Lock();
        var last = -1;
        return (done, total) =>
        {
            lock (gate)
            {
                if (done <= last || done % step != 0 && done != total) return;
                last = done;
                run.Update(new EvalProgress(done, total));
            }
        };
    }
}

/// <summary>What was started; <c>eval_model</c> is absent for the timing check.</summary>
internal sealed record EvalSelected(
    [property: JsonPropertyName("eval_set")] string Set,
    [property: JsonPropertyName("eval_model"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Model);

internal sealed record EvalProgress([property: JsonPropertyName("done")] int Done, [property: JsonPropertyName("total")] int Total);

/// <summary>The outcome of a translation run; <c>cases</c> of the report hold only the examples with a problem.</summary>
internal sealed record EvalFinished(
    [property: JsonPropertyName("eval")] EvalReport Report,
    [property: JsonPropertyName("state")] string State,
    [property: JsonPropertyName("warning")] string? Warning);

internal sealed record TimingsFinished(
    [property: JsonPropertyName("timings")] TimingReport Report,
    [property: JsonPropertyName("state")] string State,
    [property: JsonPropertyName("warning")] string? Warning);
