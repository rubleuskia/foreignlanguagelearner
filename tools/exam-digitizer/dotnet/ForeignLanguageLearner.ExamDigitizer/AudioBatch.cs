using System.ComponentModel;
using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Nodes;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

internal sealed record BatchIndex(string SchemaVersion, string SourcesRoot, AudioJob[] Jobs);
internal sealed record AudioJob(string Id, string Directory, AudioJobSources Sources, string? ExistingPackage);
internal sealed record AudioJobSources(AudioSource Audio);

internal sealed class AudioBatch(
    string root, string sources, Settings settings, bool retryInvalid,
    Func<CancellationToken, Task<ITranscriptionEngine>> startEngine, Func<string, CancellationToken, Task<double>> probe)
{
    private const string Generator = "exam-audio-batch/1.0";
    private readonly object sync = new();
    private readonly JsonObject run = new()
    {
        ["schema_version"] = "1.0", ["generator"] = Generator, ["pid"] = Environment.ProcessId,
        ["state"] = "starting", ["started_at"] = Stamp(), ["settings"] = Node(settings),
        ["completed"] = 0, ["cached"] = 0, ["existing_reviewed"] = 0, ["failed"] = 0,
        ["remaining"] = 0, ["current_job"] = null,
    };
    private ITranscriptionEngine? engine;
    private string? currentFolder;
    private JsonObject? currentStatus;

    private static string Stamp() => DateTimeOffset.UtcNow.ToString("O");

    internal AudioJob[] LoadJobs()
    {
        var index = Read<BatchIndex>(Path.Combine(root, "batch-index.json"));
        if (index.SchemaVersion != "1.0" || string.IsNullOrEmpty(index.SourcesRoot) || RealPath(index.SourcesRoot) != sources)
            throw new InvalidDataException("Unsupported batch index or source-root mismatch");
        if (index.Jobs is not { Length: > 0 }) throw new InvalidDataException("Batch index has no jobs");
        var ids = new HashSet<string>();
        var folders = new HashSet<string>();
        foreach (var job in index.Jobs)
        {
            if (string.IsNullOrEmpty(job.Id) || !ids.Add(job.Id) || string.IsNullOrEmpty(job.Directory) ||
                !folders.Add(Inside(root, job.Directory)))
                throw new InvalidDataException("Missing or duplicate batch job identity or directory");
            _ = JobFolder(job);
            var source = job.Sources?.Audio;
            if (source is null || string.IsNullOrEmpty(source.Path) || source.Sha256?.Length != 64 ||
                source.Bytes <= 0 || source.Url?.StartsWith("https://", StringComparison.Ordinal) != true)
                throw new InvalidDataException("Invalid audio source identity");
            _ = Inside(sources, source.Path);
        }
        return index.Jobs;
    }

    private string JobFolder(AudioJob job) => Inside(root, Path.Combine(job.Directory, "audio"));

    internal static FileStream Lock(string root)
    {
        Directory.CreateDirectory(root);
        var path = Path.Combine(root, "audio-run.lock");
        FileStream stream;
        try
        {
            stream = new FileStream(path, FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
        }
        catch (IOException error)
        {
            throw new IOException($"Could not acquire the audio batch lock. Another audio batch may already hold this directory: {path}", error);
        }
        try
        {
            stream.SetLength(0);
            stream.Write(System.Text.Encoding.UTF8.GetBytes($"{Environment.ProcessId}\n"));
            stream.Flush();
            return stream;
        }
        catch
        {
            stream.Dispose();
            throw;
        }
    }

    public async Task<int> Execute(CancellationToken cancellation)
    {
        using var runLock = Lock(root);
        var jobs = LoadJobs();
        Update(value =>
        {
            value["state"] = "running";
            value["total"] = jobs.Length;
            value["remaining"] = jobs.Length;
        });
        using var stopHeartbeat = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        var heartbeat = Heartbeat(stopHeartbeat.Token);
        try
        {
            for (var index = 0; index < jobs.Length; index++)
            {
                cancellation.ThrowIfCancellationRequested();
                if (heartbeat.IsFaulted) await heartbeat;
                var job = jobs[index];
                Update(value => { value["current_job"] = job.Id; value["remaining"] = jobs.Length - index; });
                var state = await Process(job, cancellation);
                var remaining = jobs.Length - index - 1;
                Update(value => { value[state] = value[state]!.GetValue<int>() + 1; value["remaining"] = remaining; });
                Console.WriteLine(JsonSerializer.Serialize(new { job_id = job.Id, state, remaining }));
            }
            Update(value =>
            {
                value["state"] = value["failed"]!.GetValue<int>() > 0 ? "completed_with_failures" : "completed";
                value["current_job"] = null;
                value["ended_at"] = Stamp();
            });
        }
        catch (OperationCanceledException)
        {
            Update(value => { value["state"] = "interrupted"; value["ended_at"] = Stamp(); });
            throw;
        }
        catch (Exception error) when (IsJobFailure(error))
        {
            Update(value =>
            {
                value["state"] = "failed";
                value["error"] = error.Message;
                value["ended_at"] = Stamp();
            });
            throw;
        }
        finally
        {
            await stopHeartbeat.CancelAsync();
            try { await heartbeat; }
            finally { if (engine is not null) await engine.DisposeAsync(); }
        }
        return run["failed"]!.GetValue<int>() > 0 ? 1 : 0;
    }

    private async Task<string> Process(AudioJob job, CancellationToken cancellation)
    {
        var source = job.Sources.Audio;
        var folder = JobFolder(job);
        var status = new JsonObject
        {
            ["schema_version"] = "1.0", ["job_id"] = job.Id, ["state"] = "running", ["started_at"] = Stamp(),
            ["source_refs"] = source.SourceRefs(), ["review_status"] = Recognition.Review,
            ["forced_alignment_executed"] = false, ["task_occurrences_verified"] = false,
        };
        PublishStatus(folder, status);
        var attempt = Guid.NewGuid().ToString("N");
        var stage = Path.Combine(folder, ".stage-" + attempt);
        try
        {
            var path = source.Verify(sources);
            if (!string.IsNullOrEmpty(job.ExistingPackage))
            {
                var exam = Read<JsonObject>(Path.Combine(job.ExistingPackage, "exam.json"));
                var audio = (exam["sources"] as JsonArray)?.FirstOrDefault(item => item?["id"]?.ToString() == "audio");
                if (audio?["sha256"]?.ToString() != source.Sha256)
                    throw new InvalidDataException("Existing reviewed package binds a different recording");
                status["state"] = "existing_reviewed_package";
                status["existing_package"] = job.ExistingPackage;
                status["exam_id"] = exam["id"]?.DeepClone();
                status["revision"] = exam["revision"]?.DeepClone();
                return "existing_reviewed";
            }

            var target = Path.Combine(folder, "asr");
            if (Directory.Exists(target) || File.Exists(target))
            {
                try
                {
                    status["quality"] = Recognition.ValidateCache(target, source, settings);
                    status["state"] = "completed_cached";
                    status["artifact_directory"] = "asr";
                    return "cached";
                }
                catch (Exception error) when (IsJobFailure(error))
                {
                    if (!retryInvalid)
                        throw new InvalidDataException("ASR cache invalid; retained unchanged. Use --retry-invalid to quarantine and regenerate.", error);
                    FileSystemMove(target, Path.Combine(folder, "rejected-asr-" + attempt));
                }
            }

            if (engine is null)
            {
                Update(value => value["state"] = "loading_model");
                try { engine = await startEngine(cancellation); }
                finally { Update(value => value["state"] = "running"); }
            }
            var duration = await probe(path, cancellation);
            var started = Stopwatch.GetTimestamp();
            var recognition = new Recognition(await engine.Transcribe(path, settings.Language, cancellation));
            source.Verify(sources);
            var quality = recognition.Quality(duration, out var segments);
            Directory.CreateDirectory(stage);
            var result = Path.Combine(stage, Recognition.ResultFile);
            WriteJson(result, recognition.Result);
            File.WriteAllText(Path.Combine(stage, Recognition.TextFile), string.Join('\n', segments.Select(segment => segment.Text.Trim())) + "\n");
            if (((JsonArray)quality["timestamp_review_issues"]!).Count == 0)
                File.WriteAllText(Path.Combine(stage, "rough-transcription.srt"), Recognition.Subtitles(segments));
            var provenance = recognition.Provenance(settings, engine, path, source.Url, source.Sha256, Digest(result), Stopwatch.GetElapsedTime(started));
            provenance["schema_version"] = "1.0";
            provenance["generator"] = Generator;
            provenance["threads"] = settings.Threads;
            provenance["source_refs"] = source.SourceRefs();
            provenance["forced_alignment_executed"] = false;
            provenance["task_occurrences_verified"] = false;
            provenance["human_review_performed"] = false;
            WriteJson(Path.Combine(stage, Recognition.ProvenanceFile), provenance);
            WriteJson(Path.Combine(stage, Recognition.QualityFile), quality);
            var artifacts = Directory.EnumerateFiles(stage).Order(StringComparer.Ordinal).Select(file => new
            {
                path = Path.GetFileName(file), bytes = new FileInfo(file).Length, sha256 = Digest(file), source_refs = source.SourceRefs(),
            }).ToArray();
            WriteJson(Path.Combine(stage, Recognition.ManifestFile), Node(new
            {
                schema_version = "1.0", generator = Generator, settings, source_refs = source.SourceRefs(), artifacts,
            }));
            Recognition.ValidateCache(stage, source, settings);
            cancellation.ThrowIfCancellationRequested();
            Directory.Move(stage, target);
            status["state"] = "completed_requires_review";
            status["quality"] = quality;
            status["artifact_directory"] = "asr";
            status["elapsed_seconds"] = provenance["elapsed_seconds"]?.DeepClone();
            return "completed";
        }
        catch (OperationCanceledException)
        {
            status["state"] = "interrupted";
            throw;
        }
        catch (Exception error) when (IsJobFailure(error))
        {
            status["state"] = "failed";
            status["error"] = $"{error.GetType().Name}: {error.Message}";
            Console.Error.WriteLine($"{job.Id}: {error.Message}");
            return "failed";
        }
        finally
        {
            if (Directory.Exists(stage)) Directory.Delete(stage, recursive: true);
            status["ended_at"] = Stamp();
            PublishStatus(folder, status);
            WriteJson(Path.Combine(folder, "attempts", attempt + ".json"), status);
        }
    }

    private static void FileSystemMove(string source, string destination)
    {
        if (Directory.Exists(source)) Directory.Move(source, destination);
        else File.Move(source, destination);
    }

    internal static bool IsJobFailure(Exception error) => error is IOException or InvalidDataException or JsonException or
        InvalidOperationException or UnauthorizedAccessException or Win32Exception or TimeoutException or FormatException;

    private void Update(Action<JsonObject> change)
    {
        lock (sync)
        {
            change(run);
            run["updated_at"] = Stamp();
            WriteJson(Path.Combine(root, "audio-run-status.json"), run);
        }
    }

    private void PublishStatus(string folder, JsonObject status)
    {
        lock (sync)
        {
            var snapshot = (JsonObject)status.DeepClone();
            snapshot["updated_at"] = Stamp();
            snapshot["pid"] = Environment.ProcessId;
            WriteJson(Path.Combine(folder, "status.json"), snapshot);
            currentFolder = folder;
            currentStatus = snapshot["state"]!.ToString() == "running" ? snapshot : null;
        }
    }

    private async Task Heartbeat(CancellationToken cancellation)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(5));
        try
        {
            while (await timer.WaitForNextTickAsync(cancellation))
            {
                lock (sync)
                {
                    Update(_ => { });
                    if (currentStatus is not null) PublishStatus(currentFolder!, currentStatus);
                }
            }
        }
        catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { }
    }
}
