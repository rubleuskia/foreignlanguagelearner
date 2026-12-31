using System.Globalization;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Release;

/// <summary>
/// <c>eval --secret ID [--set all|context|page] [--model M] [--judge M] [--repeat N] [--profile P] [--output FILE]</c>, the command line of
/// <see cref="EvalRun"/>. It spends OpenAI credits. Exit code 1 means that the model or the prompts did not pass.
/// </summary>
internal static class EvalCommand
{
    public static async Task<int> Run(string root, string[] arguments)
    {
        var options = ReleaseArguments.Parse(arguments);
        var run = EvalOptions.Create(options.Optional("--set") ?? "all", options.Optional("--model"), options.Optional("--judge"),
            int.Parse(options.Optional("--repeat") ?? "3", CultureInfo.InvariantCulture));
        var profile = options.Optional("--profile") ?? "default";
        var secret = options.Required("--secret");
        var output = options.Optional("--output");
        options.RequireComplete();

        using var http = CloudHttp.CreateClient();
        http.Timeout = Timeout.InfiniteTimeSpan;
        var report = await new EvalRun(EvalData.Load(root, run.Set), run, await Provider(http, new AwsCommand(root, profile), secret)).Run();
        foreach (var item in report.Cases)
        {
            var right = item.Answers.Count(answer => answer.State == EvalState.Right);
            Console.WriteLine($"{(right == item.Answers.Count ? "PASS" : "FAIL")} {item.Kind}/{item.Id}: {right} of {item.Answers.Count}");
            foreach (var problem in item.Answers.SelectMany(answer => answer.Problems).Distinct()) Console.WriteLine("     " + problem);
        }
        Console.WriteLine($"{report.Model} ({report.Effort}), judge {report.Judge}: {EvalJson.Text(report.Summary)} {EvalJson.Text(report.Usage)}");
        if (output is not null) await File.WriteAllTextAsync(output, EvalJson.Text(report, indented: true));
        return report.Summary.State == "passed" ? 0 : 1;
    }

    /// <summary>The model client with the primary key of the deployed backend. The key stays in the memory of this process.</summary>
    public static async Task<OpenAiResponse> Provider(HttpClient http, AwsCommand aws, string secret)
    {
        var value = await aws.Json<SecretValue>("secretsmanager", "get-secret-value", "--secret-id", secret);
        var credentials = InferenceCredentials.Parse(value.Text ?? throw new InvalidOperationException("The OpenAI secret has no text value"));
        return new OpenAiResponse(http, credentials.ApiKey, TimeSpan.FromSeconds(90));
    }
}
