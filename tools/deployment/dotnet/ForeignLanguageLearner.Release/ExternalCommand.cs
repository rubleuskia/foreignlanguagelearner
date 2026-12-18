using System.Diagnostics;

namespace ForeignLanguageLearner.Release;

internal sealed class ExternalCommandException(string command, int code, string diagnostic) : IOException($"{command} failed with exit code {code}")
{
    public int ExitCode { get; } = code;
    public string Diagnostic { get; } = diagnostic;
}

internal static class ExternalCommand
{
    public static async Task<string> Run(string root, string executable, IEnumerable<string> arguments,
        IReadOnlyDictionary<string, string?>? environment = null, TimeSpan? timeout = null, CancellationToken cancellation = default)
    {
        var start = new ProcessStartInfo(executable)
        {
            WorkingDirectory = root, RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false,
        };
        foreach (var argument in arguments) start.ArgumentList.Add(argument);
        foreach (var (key, value) in environment ?? new Dictionary<string, string?>())
        {
            if (value is null) start.Environment.Remove(key);
            else start.Environment[key] = value;
        }
        using var process = Process.Start(start) ?? throw new IOException($"Could not start {executable}");
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        deadline.CancelAfter(timeout ?? TimeSpan.FromSeconds(90));
        var output = process.StandardOutput.ReadToEndAsync();
        var error = process.StandardError.ReadToEndAsync();
        try { await process.WaitForExitAsync(deadline.Token); }
        catch (OperationCanceledException)
        {
            try { process.Kill(entireProcessTree: true); }
            catch (InvalidOperationException) { }
            await process.WaitForExitAsync();
            if (cancellation.IsCancellationRequested) throw;
            throw new IOException($"{executable} exceeded the allowed duration");
        }
        var stdout = await output;
        var stderr = await error;
        return process.ExitCode == 0 ? stdout : throw new ExternalCommandException(executable, process.ExitCode, stderr);
    }
}
