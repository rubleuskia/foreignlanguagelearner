using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

internal sealed partial class EvidenceBatch(string batchDirectory, string sourcesDirectory)
{
    private readonly string root = RealPath(batchDirectory);
    private readonly string source = sourcesDirectory.Length == 0 ? "" : RealPath(sourcesDirectory);
    private static readonly string[] Months =
        ["stycznia", "lutego", "marca", "kwietnia", "maja", "czerwca", "lipca", "sierpnia", "września", "października", "listopada", "grudnia"];
    private const string IndexFile = "batch-index.json";
    private const string RunFile = "evidence-run-status.json";

    public EvidenceIndex Initialize()
    {
        var archive = Path.Combine(source, "manifest.json");
        var manifest = Read<SourceArchive>(archive);
        var digest = Digest(archive);
        using var locked = Lock(root, ".index.lock");
        var target = Path.Combine(root, IndexFile);
        if (File.Exists(target))
        {
            var old = Read<EvidenceIndex>(target);
            if (old.SourcesRoot != source || old.SourceManifestSha256 != digest)
                throw new InvalidDataException("Batch source identity differs; choose a new batch directory");
            return old;
        }
        var groups = new Dictionary<(string Year, string Session, string Level), Dictionary<string, ArchiveEntry>>();
        foreach (var entry in manifest.Entries)
        {
            if (PdfEvidence.Role(entry.Kind ?? "") is not { } role) continue;
            var key = (Year: ArchiveEntry.Required(entry.Year, "year"), Session: ArchiveEntry.Required(entry.Session, "session"),
                Level: ArchiveEntry.Required(entry.Level, "level"));
            if (!groups.TryGetValue(key, out var group)) groups[key] = group = new Dictionary<string, ArchiveEntry>(StringComparer.Ordinal);
            if (group.ContainsKey(role)) throw new InvalidDataException($"Duplicate source role: {key}");
            _ = Inside(source, ArchiveEntry.Required(entry.Path, "path"));
            group[role] = entry;
        }

        var generated = Path.Combine(source, "generated");
        var existing = new Dictionary<string, string>(StringComparer.Ordinal);
        if (Directory.Exists(generated))
            foreach (var file in Directory.EnumerateDirectories(generated).Select(folder => Path.Combine(folder, "exam.json")).Where(File.Exists))
            {
                var exam = Read<ExamIdentity>(file);
                if (exam.Revision is not { Length: > 0 }) continue;
                var identity = Identity((exam.Sources ?? throw new InvalidDataException("Missing evidence field sources")).Select(value =>
                    (ArchiveEntry.Required(value.Id, "id"), ArchiveEntry.Required(value.Sha256, "sha256"))));
                existing[identity] = RealPath(Path.GetDirectoryName(file)!);
            }

        var jobs = new List<EvidenceJob>();
        var directories = new HashSet<string>(StringComparer.Ordinal);
        foreach (var (key, files) in groups.OrderBy(group => Priority(group.Key)))
        {
            if (files.Count != 3) throw new InvalidDataException($"Incomplete source group: {key}");
            var original = ArchiveEntry.Required(files["paper"].Path, "path");
            var pieces = original.Split('/');
            if (pieces.Length != 5 || pieces[0] != "originals") throw new InvalidDataException($"Unexpected original archive path: {original}");
            var directory = string.Join('/', pieces[1..^1]);
            if (!directories.Add(Inside(root, directory))) throw new InvalidDataException("Duplicate batch output directory");
            var identity = Identity(files.Select(file => (file.Key, ArchiveEntry.Required(file.Value.Sha256, "sha256"))));
            jobs.Add(new EvidenceJob
            {
                Id = directory, Directory = directory, Sources = files, ExistingPackage = existing.GetValueOrDefault(identity),
                Selection = new SourceSelection(key.Year, key.Session, key.Level),
            });
        }
        var index = new EvidenceIndex { CreatedAt = Stamp(), SourcesRoot = source, SourceManifestSha256 = digest, Jobs = jobs };
        ExamJson.Write(target, index);
        return index;
    }

    public async Task<int> Run(int workers, bool render, CancellationToken cancellation)
    {
        var index = Initialize();
        var all = index.Jobs;
        var jobs = all.Where(job => job.ExistingPackage is null).ToArray();
        using var locked = Lock(root, ".evidence-run.lock");
        var started = Stamp();
        var gate = new object();
        var completed = 0;
        var failed = 0;
        Publish("running");
        try
        {
            await Parallel.ForEachAsync(jobs, new ParallelOptions { MaxDegreeOfParallelism = workers, CancellationToken = cancellation }, async (job, token) =>
            {
                var result = await ExtractJob(job, render, token);
                lock (gate)
                {
                    completed++;
                    if (result.State == "failed") failed++;
                    Publish("running");
                    Console.WriteLine(JsonSerializer.Serialize(new EvidenceProgressLine(result.Id, result.State, result.PageCount.Value, result.Cached, result.Error)));
                }
            });
        }
        catch (OperationCanceledException) { Publish("interrupted"); throw; }
        Publish(failed == 0 ? "completed" : "completed_with_errors");
        return failed == 0 ? 0 : 1;

        void Publish(string status) => ExamJson.Write(Path.Combine(root, RunFile), new EvidenceRunStatus(
            status, Environment.ProcessId, started, Stamp(), jobs.Length, completed, failed, all.Count - jobs.Length, index.SourceManifestSha256));
    }

    public EvidenceBatchStatus Status()
    {
        var index = Read<EvidenceIndex>(Path.Combine(root, IndexFile));
        var curationPath = Inside(root, "curation-index.json");
        var curation = Optional(curationPath);
        if (curation is not null && (Read<CurationIdentity>(curationPath).SourceManifestSha256 ?? throw new InvalidDataException(
                "Missing evidence field source_manifest_sha256")) != index.SourceManifestSha256)
            throw new InvalidDataException("Curation snapshot refers to another source archive");
        var runs = new Dictionary<string, JsonElement>(StringComparer.Ordinal);
        foreach (var file in new[] { RunFile, "audio-run-status.json" })
            if (Optional(Path.Combine(root, file)) is { } run) runs[file] = run;
        var rows = new List<EvidenceBatchRow>();
        foreach (var job in index.Jobs)
        {
            var folder = Inside(root, job.Directory);
            rows.Add(new EvidenceBatchRow
            {
                Id = job.Id, Selection = job.Selection, ExistingPackage = job.ExistingPackage,
                Evidence = Optional(Inside(folder, "evidence-status.json")), Audio = Optional(Inside(folder, "audio/status.json")),
            });
        }
        return new EvidenceBatchStatus { JobCount = rows.Count, Runs = runs, Curation = curation, Jobs = rows };
    }

    private async Task<EvidenceJobStatus> ExtractJob(EvidenceJob job, bool render, CancellationToken cancellation)
    {
        var folder = Inside(root, job.Directory);
        var output = Path.Combine(folder, "evidence");
        var status = Path.Combine(folder, "evidence-status.json");
        var selection = job.Selection;
        var sourceRefs = job.Binding();
        var result = new EvidenceJobStatus { Id = job.Id, Selection = selection, SourceRefs = sourceRefs };
        try
        {
            using var locked = Lock(folder, ".evidence.lock");
            var sources = PdfEvidence.Select(source, selection);
            var cached = Directory.Exists(output);
            EvidenceManifest manifest;
            if (cached)
            {
                manifest = Verify(folder, sourceRefs);
                if (render && manifest.Rendered != true) throw new InvalidDataException("Existing evidence omits rendering; choose a separate batch directory");
            }
            else
            {
                result = result with { State = "running", StartedAt = Stamp(), Pid = Environment.ProcessId };
                ExamJson.Write(status, result);
                var stage = Path.Combine(folder, $".evidence-stage-{Guid.NewGuid():N}");
                try
                {
                    var docs = await PdfEvidence.Write(sources, stage, render, cancellation);
                    var candidates = new List<HeadingCandidate>();
                    foreach (var doc in docs)
                        foreach (var page in doc.Pages)
                        {
                            var headings = page.Text.Split('\n').Where(line => Heading().IsMatch(line)).Select(line => line.Trim()).ToArray();
                            if (headings.Length == 0) continue;
                            candidates.Add(new HeadingCandidate(doc.SourceId, page.Page, headings, page.SourceRefs));
                        }
                    ExamJson.Write(Path.Combine(stage, "structure-draft.json"), new StructureDraft { Selection = selection, SourceRefs = sourceRefs, Pages = candidates });
                    var pageRefs = Read<PageIndex>(Path.Combine(stage, "page-index.json")).Pages.ToDictionary(image => image.Path, image => image.SourceRefs);
                    var artifacts = new List<ArtifactRecord>();
                    foreach (var file in Directory.EnumerateFiles(stage, "*", SearchOption.AllDirectories).Order(StringComparer.Ordinal))
                    {
                        var relative = $"evidence/{Path.GetRelativePath(stage, file).Replace(Path.DirectorySeparatorChar, '/')}";
                        artifacts.Add(new ArtifactRecord
                        {
                            Path = relative, Bytes = new FileInfo(file).Length, Sha256 = Digest(file), SourceRefs = pageRefs.GetValueOrDefault(relative) ?? sourceRefs,
                        });
                    }
                    manifest = new EvidenceManifest
                    {
                        Selection = selection, SourceRefs = sourceRefs, ReviewedImport = false, Rendered = render,
                        PageCount = docs.Sum(doc => doc.Pages.Count), Artifacts = artifacts,
                    };
                    ExamJson.Write(Path.Combine(stage, "artifact-manifest.json"), manifest);
                    cancellation.ThrowIfCancellationRequested();
                    Directory.Move(stage, output);
                }
                finally { if (Directory.Exists(stage)) Directory.Delete(stage, recursive: true); }
            }
            result = result with { State = "evidence_ready", Cached = cached, PageCount = manifest.PageCount, Rendered = manifest.Rendered };
        }
        catch (Exception error) when (AudioBatch.IsJobFailure(error))
        {
            result = result with { State = "failed", Error = error.Message };
        }
        result = result with { FinishedAt = Stamp() };
        ExamJson.Write(status, result);
        return result;
    }

    private static EvidenceManifest Verify(string folder, IReadOnlyList<SourceRef> binding)
    {
        var manifest = Read<EvidenceManifest>(Inside(folder, "evidence/artifact-manifest.json"));
        if (!manifest.SourceRefs.SequenceEqual(binding)) throw new InvalidDataException("Completed evidence has different source identities");
        var declared = new HashSet<string>(StringComparer.Ordinal);
        foreach (var row in manifest.Artifacts)
        {
            var relative = row.Path;
            var file = Inside(folder, relative);
            if (!File.Exists(file) || new FileInfo(file).Length != row.Bytes || Digest(file) != row.Sha256 || !declared.Add(relative))
                throw new InvalidDataException($"Evidence artifact failed integrity: {relative}");
        }
        var actual = Directory.EnumerateFiles(Path.Combine(folder, "evidence"), "*", SearchOption.AllDirectories)
            .Select(file => Path.GetRelativePath(folder, file).Replace(Path.DirectorySeparatorChar, '/'))
            .Where(file => file != "evidence/artifact-manifest.json");
        if (!declared.SetEquals(actual)) throw new InvalidDataException("Evidence contains undeclared artifacts");
        return manifest;
    }

    private static string Identity(IEnumerable<(string Name, string Sha)> files) => string.Join('\n', files.OrderBy(file => file.Name, StringComparer.Ordinal).Select(file => $"{file.Name}:{file.Sha}"));
    private static string Stamp() => DateTimeOffset.UtcNow.ToString("O", CultureInfo.InvariantCulture);
    /// <summary>A status file embedded verbatim in <see cref="EvidenceBatchStatus"/>.</summary>
    private static JsonElement? Optional(string path) => File.Exists(path) ? Read<JsonElement>(path) : null;

    private static FileStream Lock(string directory, string name)
    {
        Directory.CreateDirectory(directory);
        return new FileStream(Inside(directory, name), FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
    }

    private static (int, int, int, int, string) Priority((string Year, string Session, string Level) key)
    {
        var priority = key.Level switch { "B1" => 0, "B2" => 1, "C1" or "C2" => 2, _ => 3 };
        var month = 1 + Array.FindIndex(Months, month => key.Session.Contains(month, StringComparison.Ordinal));
        var day = Day().Match(key.Session).Value;
        return (priority, -int.Parse(key.Year, CultureInfo.InvariantCulture), -month, day.Length == 0 ? 0 : -int.Parse(day, CultureInfo.InvariantCulture), key.Level);
    }

    [GeneratedRegex(@"^\s*(?:[IVXL]+\.\s|ROZUMIENIE|POPRAWNOŚĆ|PISANIE|MÓWIENIE)", RegexOptions.CultureInvariant)]
    private static partial Regex Heading();

    [GeneratedRegex("[0-9]+", RegexOptions.CultureInvariant)]
    private static partial Regex Day();
}
