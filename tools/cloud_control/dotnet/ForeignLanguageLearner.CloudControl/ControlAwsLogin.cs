using System.Diagnostics;
using System.Text;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Release;

namespace ForeignLanguageLearner.CloudControl;

/// <summary>Signs the panel's AWS profile in from the panel: runs <c>aws login</c> (or <c>aws sso login</c> for an IAM Identity Center
/// profile) on this computer, where the CLI opens the sign-in page in the default browser and stores the credentials in its own cache.
/// The panel never sees the credentials; it shows the state, the sign-in link the CLI printed and, on failure, the CLI's last line.
/// One sign-in runs at a time; stdin is closed, so a CLI prompt fails instead of waiting on the panel's terminal.</summary>
internal sealed class ControlAwsLogin(string root)
{
    private static readonly TimeSpan Limit = TimeSpan.FromMinutes(5);
    private readonly Lock gate = new();
    private AwsLoginState current = new("idle", null, null, null, null, null);

    public AwsLoginState Current { get { lock (gate) return current; } }

    public AwsLoginState Start(ControlConfig config, Action signedIn)
    {
        lock (gate)
        {
            if (current.State == "running") return current;
            current = new AwsLoginState("running", config.Profile, null, ControlJson.Stamp(), null, null);
        }
        _ = Task.Run(() => Run(config.Profile, signedIn));
        return Current;
    }

    /// <summary>The CLI arguments: Identity Center profiles sign in with <c>aws sso login</c>, every other profile with <c>aws login</c>
    /// in the stacks' region (so the CLI does not ask for one).</summary>
    internal static string[] Command(string profile, bool identityCenter) => identityCenter
        ? ["sso", "login", "--profile", profile]
        : ["login", "--profile", profile, "--region", ControlConfig.Region];

    /// <summary>The first sign-in address the CLI printed, for a browser it could not open itself.</summary>
    internal static string? SignInUrl(string output) => Regex.Match(output, @"https://[A-Za-z0-9.-]+\.(?:aws|amazon\.com|amazonaws\.com|awsapps\.com)(?:/[^\s""'<>]*)?") is { Success: true } match ? match.Value : null;

    /// <summary>The CLI's last non-empty line, shortened: what the panel shows when the sign-in fails.</summary>
    internal static string LastLine(string output)
    {
        var line = output.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).LastOrDefault() ?? "";
        return line.Length > 300 ? line[..300] + "…" : line;
    }

    private async Task Run(string profile, Action signedIn)
    {
        string state, message;
        var output = new StringBuilder();
        try
        {
            var identityCenter = await Configured(profile, "sso_session") || await Configured(profile, "sso_start_url");
            var start = new ProcessStartInfo("aws")
            {
                WorkingDirectory = root, RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false,
            };
            foreach (var argument in Command(profile, identityCenter)) start.ArgumentList.Add(argument);
            using var process = new Process { StartInfo = start };
            void Collect(object _, DataReceivedEventArgs line)
            {
                if (line.Data is null) return;
                lock (output) output.AppendLine(line.Data);
                if (SignInUrl(line.Data) is { } url) lock (gate) if (current.Url is null) current = current with { Url = url };
            }
            process.OutputDataReceived += Collect;
            process.ErrorDataReceived += Collect;
            if (!process.Start()) throw new ControlError("Не удалось запустить AWS CLI.");
            process.StandardInput.Close();
            process.BeginOutputReadLine();
            process.BeginErrorReadLine();
            using var deadline = new CancellationTokenSource(Limit);
            try { await process.WaitForExitAsync(deadline.Token); }
            catch (OperationCanceledException)
            {
                try { process.Kill(entireProcessTree: true); }
                catch (InvalidOperationException) { }
                await process.WaitForExitAsync();
                throw new ControlError("Вход не завершён за 5 минут. Повторите и подтвердите вход в открывшемся браузере.");
            }
            process.WaitForExit();
            string text;
            lock (output) text = output.ToString();
            if (process.ExitCode == 0)
            {
                (state, message) = ("passed", $"Профиль {profile} вошёл в AWS.");
                AwsCommand.Forget(profile);
                signedIn();
            }
            else (state, message) = ("failed", $"aws завершился с кодом {process.ExitCode}: {LastLine(text)}");
        }
        catch (Exception error)
        {
            (state, message) = ("failed", error is ControlError ? error.Message : "Не удалось запустить AWS CLI: " + ControlAws.Safe(error));
        }
        lock (gate) current = current with { State = state, FinishedAt = ControlJson.Stamp(), Message = message };
    }

    private async Task<bool> Configured(string profile, string key)
    {
        try { return (await ExternalCommand.Run(root, "aws", ["configure", "get", key, "--profile", profile], timeout: TimeSpan.FromSeconds(15))).Trim().Length > 0; }
        catch (ExternalCommandException) { return false; }
    }
}

/// <summary><c>/api/aws-login</c>: <c>idle</c>, <c>running</c>, <c>passed</c> or <c>failed</c>.</summary>
internal sealed record AwsLoginState(
    [property: JsonPropertyName("state")] string State,
    [property: JsonPropertyName("profile")] string? Profile,
    [property: JsonPropertyName("url")] string? Url,
    [property: JsonPropertyName("started_at")] string? StartedAt,
    [property: JsonPropertyName("finished_at")] string? FinishedAt,
    [property: JsonPropertyName("message")] string? Message);
