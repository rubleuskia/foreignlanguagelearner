using System.Diagnostics;
using System.Globalization;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.ExamDigitizer;

internal interface ITranscriptionEngine : IAsyncDisposable
{
    JsonObject Metadata { get; }
    Task<JsonObject> Transcribe(string path, string language, CancellationToken cancellation);
}

internal sealed class StableTs(Process process, JsonObject metadata) : ITranscriptionEngine
{
    public JsonObject Metadata { get; } = metadata;

    public static async Task<ITranscriptionEngine> Start(string python, string model, int threads, bool cachedOnly, CancellationToken cancellation)
    {
        var cache = Environment.GetEnvironmentVariable("XDG_CACHE_HOME");
        if (string.IsNullOrEmpty(cache))
            cache = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), ".cache");
        var modelFolder = Path.Combine(cache, "whisper");
        if (cachedOnly && !File.Exists(Path.Combine(modelFolder, model + ".pt")))
            throw new InvalidDataException($"Cached local Whisper model is missing: {model}");

        var start = new ProcessStartInfo(python)
        {
            UseShellExecute = false,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        foreach (var argument in new[] { "-u", Path.Combine(AppContext.BaseDirectory, "stable_ts_inference.py"),
                     "--model", model, "--threads", threads.ToString(CultureInfo.InvariantCulture), "--download-root", modelFolder })
            start.ArgumentList.Add(argument);
        var process = Process.Start(start) ?? throw new IOException("Could not start the Stable-ts process");
        process.ErrorDataReceived += (_, args) =>
        {
            if (!string.IsNullOrWhiteSpace(args.Data)) Console.Error.WriteLine(args.Data);
        };
        process.BeginErrorReadLine();
        try
        {
            return new StableTs(process, await ReadReply(process, cancellation));
        }
        catch
        {
            await Stop(process);
            throw;
        }
    }

    public async Task<JsonObject> Transcribe(string path, string language, CancellationToken cancellation)
    {
        await process.StandardInput.WriteLineAsync(new JsonObject { ["path"] = path, ["language"] = language }
            .ToJsonString().AsMemory(), cancellation);
        var reply = await ReadReply(process, cancellation);
        return reply["result"] as JsonObject
            ?? throw new InvalidDataException(reply["error"]?.ToString() ?? "Stable-ts returned no recognition result");
    }

    private static async Task<JsonObject> ReadReply(Process process, CancellationToken cancellation)
    {
        var line = await process.StandardOutput.ReadLineAsync(cancellation);
        return line is not null && JsonNode.Parse(line) is JsonObject reply
            ? reply : throw new IOException("Stable-ts exited before producing a response");
    }

    private static async ValueTask Stop(Process process)
    {
        using (process)
        {
            if (!process.HasExited) process.Kill(entireProcessTree: true);
            await process.WaitForExitAsync();
        }
    }

    public ValueTask DisposeAsync() => Stop(process);
}
