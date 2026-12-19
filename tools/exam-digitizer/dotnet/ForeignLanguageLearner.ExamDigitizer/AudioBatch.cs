using System.ComponentModel;
using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Serialization;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

/// <summary>The audio batch's view of <c>batch-index.json</c> (written by <c>evidence-init</c> as <see cref="EvidenceIndex"/>).</summary>
internal sealed record BatchIndex(
    [property: JsonPropertyName("schema_version")] string SchemaVersion,
    [property: JsonPropertyName("sources_root")] string SourcesRoot,
    [property: JsonPropertyName("jobs")] AudioJob[] Jobs);

internal sealed record AudioJob(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("directory")] string Directory,
    [property: JsonPropertyName("sources")] AudioJobSources Sources,
    [property: JsonPropertyName("existing_package")] string? ExistingPackage);

internal sealed record AudioJobSources([property: JsonPropertyName("audio")] AudioSource Audio);

internal sealed class AudioBatch(
    string root, string sources, Settings settings, bool retryInvalid,
    Func<CancellationToken, Task<ITranscriptionEngine>> startEngine, Func<string, CancellationToken, Task<double>> probe)
{
    private const string Generator = "exam-audio-batch/1.0";
    private readonly object sync = new();
    private AudioRunStatus run = new()
    {
        Generator = Generator, Pid = Environment.ProcessId, State = "starting", StartedAt = Stamp(), Settings = settings,
    };
    private ITranscriptionEngine? engine;
    private string? currentFolder;
    private AudioJobStatus? currentStatus;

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
        Update(value => value with { State = "running", Total = jobs.Length, Remaining = jobs.Length });
        using var stopHeartbeat = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        var heartbeat = Heartbeat(stopHeartbeat.Token);
        try
        {
            for (var index = 0; index < jobs.Length; index++)
            {
                cancellation.ThrowIfCancellationRequested();
                if (heartbeat.IsFaulted) await heartbeat;
                var job = jobs[index];
                var position = index;
                Update(value => value with { CurrentJob = job.Id, Remaining = jobs.Length - position });
                var state = await Process(job, cancellation);
                var remaining = jobs.Length - index - 1;
                Update(value => value.Count(state) with { Remaining = remaining });
                Console.WriteLine(JsonSerializer.Serialize(new AudioProgressLine(job.Id, state, remaining)));
            }
            Update(value => value with
            {
                State = value.Failed > 0 ? "completed_with_failures" : "completed", CurrentJob = null, EndedAt = Stamp(),
            });
        }
        catch (OperationCanceledException)
        {
            Update(value => value with { State = "interrupted", EndedAt = Stamp() });
            throw;
        }
        catch (Exception error) when (IsJobFailure(error))
        {
            Update(value => value with { State = "failed", Error = error.Message, EndedAt = Stamp() });
            throw;
        }
        finally
        {
            await stopHeartbeat.CancelAsync();
            try { await heartbeat; }
            finally { if (engine is not null) await engine.DisposeAsync(); }
        }
        return run.Failed > 0 ? 1 : 0;
    }

    private async Task<string> Process(AudioJob job, CancellationToken cancellation)
    {
        var source = job.Sources.Audio;
        var folder = JobFolder(job);
        var status = new AudioJobStatus { JobId = job.Id, State = "running", StartedAt = Stamp(), SourceRefs = source.SourceRefs() };
        PublishStatus(folder, status);
        var attempt = Guid.NewGuid().ToString("N");
        var stage = Path.Combine(folder, ".stage-" + attempt);
        try
        {
            var path = source.Verify(sources);
            if (!string.IsNullOrEmpty(job.ExistingPackage))
            {
                var exam = Read<ExamIdentity>(Path.Combine(job.ExistingPackage, "exam.json"));
                var audio = exam.Sources?.FirstOrDefault(item => item?.Id == "audio");
                if (audio?.Sha256 != source.Sha256)
                    throw new InvalidDataException("Existing reviewed package binds a different recording");
                status = status with { State = "existing_reviewed_package", ExistingPackage = job.ExistingPackage, ExamId = exam.Id, Revision = exam.Revision };
                return "existing_reviewed";
            }

            var target = Path.Combine(folder, "asr");
            if (Directory.Exists(target) || File.Exists(target))
            {
                try
                {
                    status = status with { Quality = Recognition.ValidateCache(target, source, settings), State = "completed_cached", ArtifactDirectory = "asr" };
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
                Update(value => value with { State = "loading_model" });
                try { engine = await startEngine(cancellation); }
                finally { Update(value => value with { State = "running" }); }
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
            if (quality.TimestampReviewIssues.Count == 0)
                File.WriteAllText(Path.Combine(stage, "rough-transcription.srt"), Recognition.Subtitles(segments));
            var provenance = recognition.Provenance(settings, engine, path, source.Url, source.Sha256, Digest(result), Stopwatch.GetElapsedTime(started)) with
            {
                SchemaVersion = "1.0", Generator = Generator, Threads = settings.Threads, SourceRefs = source.SourceRefs(),
                ForcedAlignmentExecuted = false, TaskOccurrencesVerified = false, HumanReviewPerformed = false,
            };
            ExamJson.Write(Path.Combine(stage, Recognition.ProvenanceFile), provenance);
            ExamJson.Write(Path.Combine(stage, Recognition.QualityFile), quality);
            var artifacts = Directory.EnumerateFiles(stage).Order(StringComparer.Ordinal).Select(file => new RecognitionArtifact
            {
                Path = Path.GetFileName(file), Bytes = new FileInfo(file).Length, Sha256 = Digest(file), SourceRefs = source.SourceRefs(),
            }).ToArray();
            ExamJson.Write(Path.Combine(stage, Recognition.ManifestFile), new RecognitionManifest
            {
                SchemaVersion = "1.0", Generator = Generator, Settings = settings, SourceRefs = source.SourceRefs(), Artifacts = artifacts,
            });
            Recognition.ValidateCache(stage, source, settings);
            cancellation.ThrowIfCancellationRequested();
            Directory.Move(stage, target);
            status = status with
            {
                State = "completed_requires_review", Quality = quality, ArtifactDirectory = "asr", ElapsedSeconds = provenance.ElapsedSeconds,
            };
            return "completed";
        }
        catch (OperationCanceledException)
        {
            status = status with { State = "interrupted" };
            throw;
        }
        catch (Exception error) when (IsJobFailure(error))
        {
            status = status with { State = "failed", Error = $"{error.GetType().Name}: {error.Message}" };
            Console.Error.WriteLine($"{job.Id}: {error.Message}");
            return "failed";
        }
        finally
        {
            if (Directory.Exists(stage)) Directory.Delete(stage, recursive: true);
            status = status with { EndedAt = Stamp() };
            PublishStatus(folder, status);
            ExamJson.Write(Path.Combine(folder, "attempts", attempt + ".json"), status);
        }
    }

    private static void FileSystemMove(string source, string destination)
    {
        if (Directory.Exists(source)) Directory.Move(source, destination);
        else File.Move(source, destination);
    }

    internal static bool IsJobFailure(Exception error) => error is IOException or InvalidDataException or JsonException or
        InvalidOperationException or UnauthorizedAccessException or Win32Exception or TimeoutException or FormatException;

    private void Update(Func<AudioRunStatus, AudioRunStatus> change)
    {
        lock (sync)
        {
            run = change(run) with { UpdatedAt = Stamp() };
            ExamJson.Write(Path.Combine(root, "audio-run-status.json"), run);
        }
    }

    private void PublishStatus(string folder, AudioJobStatus status)
    {
        lock (sync)
        {
            var snapshot = status with { UpdatedAt = Stamp(), Pid = Environment.ProcessId };
            ExamJson.Write(Path.Combine(folder, "status.json"), snapshot);
            currentFolder = folder;
            currentStatus = snapshot.State == "running" ? snapshot : null;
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
                    Update(value => value);
                    if (currentStatus is not null) PublishStatus(currentFolder!, currentStatus);
                }
            }
        }
        catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { }
    }
}
