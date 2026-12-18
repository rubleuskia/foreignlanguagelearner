using System.Diagnostics;
using System.Globalization;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static class AudioFiles
{
    public static async Task<double> Probe(string path, CancellationToken cancellation)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        timeout.CancelAfter(TimeSpan.FromSeconds(60));
        var start = new ProcessStartInfo("ffprobe") { RedirectStandardOutput = true, RedirectStandardError = true };
        foreach (var argument in new[] { "-v", "error", "-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1", path })
            start.ArgumentList.Add(argument);
        using var process = Process.Start(start) ?? throw new IOException("Could not start ffprobe");
        var output = process.StandardOutput.ReadToEndAsync(timeout.Token);
        var errors = process.StandardError.ReadToEndAsync(timeout.Token);
        try
        {
            await process.WaitForExitAsync(timeout.Token);
            if (process.ExitCode != 0) throw new InvalidDataException($"ffprobe failed: {await errors}");
            var value = await output;
            if (double.TryParse(value, CultureInfo.InvariantCulture, out var duration) && double.IsFinite(duration) && duration > 0)
                return duration;
            throw new InvalidDataException("Original audio has no valid duration");
        }
        catch (OperationCanceledException)
        {
            if (!process.HasExited) process.Kill(entireProcessTree: true);
            await process.WaitForExitAsync();
            cancellation.ThrowIfCancellationRequested();
            throw new TimeoutException("ffprobe did not complete within 60 seconds");
        }
    }
}
