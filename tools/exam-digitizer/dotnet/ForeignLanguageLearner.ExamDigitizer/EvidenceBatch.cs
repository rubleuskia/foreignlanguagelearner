using System.Globalization;
using System.Text.Json.Nodes;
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

    public JsonObject Initialize()
    {
        var archive = Path.Combine(source, "manifest.json");
        var manifest = Read<JsonObject>(archive);
        var digest = Digest(archive);
        using var locked = Lock(root, ".index.lock");
        var target = Path.Combine(root, IndexFile);
        if (File.Exists(target))
        {
            var old = Read<JsonObject>(target);
            if (Text(old, "sources_root") != source || Text(old, "source_manifest_sha256") != digest)
                throw new InvalidDataException("Batch source identity differs; choose a new batch directory");
            return old;
        }
        var groups = new Dictionary<(string Year, string Session, string Level), JsonObject>();
        foreach (var value in manifest["entries"]!.AsArray())
        {
            var entry = value!.AsObject();
            if (PdfEvidence.Role(entry["kind"]?.ToString() ?? "") is not { } role) continue;
            var key = (Year: Text(entry, "year"), Session: Text(entry, "session"), Level: Text(entry, "level"));
            if (!groups.TryGetValue(key, out var group)) groups[key] = group = new JsonObject();
            if (group.ContainsKey(role)) throw new InvalidDataException($"Duplicate source role: {key}");
            _ = Inside(source, Text(entry, "path"));
            group[role] = entry.DeepClone();
        }

        var generated = Path.Combine(source, "generated");
        var existing = new Dictionary<string, string>(StringComparer.Ordinal);
        if (Directory.Exists(generated))
            foreach (var file in Directory.EnumerateDirectories(generated).Select(folder => Path.Combine(folder, "exam.json")).Where(File.Exists))
            {
                var exam = Read<JsonObject>(file);
                if (exam["revision"]?.ToString() is not { Length: > 0 }) continue;
                var identity = Identity(exam["sources"]!.AsArray().Select(value =>
                    (Text(value!.AsObject(), "id"), Text(value.AsObject(), "sha256"))));
                existing[identity] = RealPath(Path.GetDirectoryName(file)!);
            }

        var jobs = new JsonArray();
        var directories = new HashSet<string>(StringComparer.Ordinal);
        foreach (var (key, files) in groups.OrderBy(group => Priority(group.Key)))
        {
            if (files.Count != 3) throw new InvalidDataException($"Incomplete source group: {key}");
            var original = Text(files["paper"]!.AsObject(), "path");
            var pieces = original.Split('/');
            if (pieces.Length != 5 || pieces[0] != "originals") throw new InvalidDataException($"Unexpected original archive path: {original}");
            var directory = string.Join('/', pieces[1..^1]);
            if (!directories.Add(Inside(root, directory))) throw new InvalidDataException("Duplicate batch output directory");
            var identity = Identity(files.Select(file => (file.Key, Text(file.Value!.AsObject(), "sha256"))));
            jobs.Add(new JsonObject
            {
                ["id"] = directory, ["directory"] = directory, ["sources"] = files, ["existing_package"] = existing.GetValueOrDefault(identity),
                ["selection"] = new JsonObject { ["year"] = key.Year, ["session"] = key.Session, ["level"] = key.Level },
            });
        }
        var index = new JsonObject
        {
            ["schema_version"] = "1.0", ["created_at"] = Stamp(), ["sources_root"] = source, ["source_manifest_sha256"] = digest, ["jobs"] = jobs,
        };
        WriteJson(target, index);
        return index;
    }

    public async Task<int> Run(int workers, bool render, CancellationToken cancellation)
    {
        var index = Initialize();
        var all = index["jobs"]!.AsArray().Select(value => value!.AsObject()).ToArray();
        var jobs = all.Where(job => job["existing_package"] is null).ToArray();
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
                    if (Text(result, "state") == "failed") failed++;
                    Publish("running");
                    var fields = new[] { "id", "state", "page_count", "cached", "error" };
                    Console.WriteLine(new JsonObject(fields.Select(key => KeyValuePair.Create(key, result[key]?.DeepClone()))).ToJsonString());
                }
            });
        }
        catch (OperationCanceledException) { Publish("interrupted"); throw; }
        Publish(failed == 0 ? "completed" : "completed_with_errors");
        return failed == 0 ? 0 : 1;

        void Publish(string status) => WriteJson(Path.Combine(root, RunFile), new JsonObject
        {
            ["state"] = status, ["pid"] = Environment.ProcessId, ["started_at"] = started, ["updated_at"] = Stamp(), ["job_count"] = jobs.Length,
            ["completed"] = completed, ["failed"] = failed, ["existing_packages"] = all.Length - jobs.Length,
            ["source_manifest_sha256"] = index["source_manifest_sha256"]?.DeepClone(), ["reviewed_imports_produced"] = 0,
        });
    }

    public JsonObject Status()
    {
        var index = Read<JsonObject>(Path.Combine(root, IndexFile));
        var curation = Optional(Inside(root, "curation-index.json"));
        if (curation is not null && Text(curation, "source_manifest_sha256") != Text(index, "source_manifest_sha256"))
            throw new InvalidDataException("Curation snapshot refers to another source archive");
        var runs = new JsonObject();
        foreach (var file in new[] { RunFile, "audio-run-status.json" })
            if (Optional(Path.Combine(root, file)) is { } run) runs[file] = run;
        var rows = new JsonArray();
        foreach (var value in index["jobs"]!.AsArray())
        {
            var job = value!.AsObject();
            var folder = Inside(root, Text(job, "directory"));
            var row = new JsonObject { ["id"] = Text(job, "id"), ["selection"] = job["selection"]!.DeepClone(), ["existing_package"] = job["existing_package"]?.DeepClone() };
            foreach (var (label, file) in new[] { ("evidence", "evidence-status.json"), ("audio", "audio/status.json") })
                if (Optional(Inside(folder, file)) is { } status) row[label] = status;
            rows.Add(row);
        }
        return new JsonObject { ["schema_version"] = "1.0", ["job_count"] = rows.Count, ["runs"] = runs, ["curation"] = curation, ["jobs"] = rows };
    }

    private async Task<JsonObject> ExtractJob(JsonObject job, bool render, CancellationToken cancellation)
    {
        var folder = Inside(root, Text(job, "directory"));
        var output = Path.Combine(folder, "evidence");
        var status = Path.Combine(folder, "evidence-status.json");
        var selection = job["selection"]!.AsObject();
        var sourceRefs = Binding(job);
        var result = new JsonObject
        {
            ["id"] = Text(job, "id"), ["selection"] = selection.DeepClone(), ["source_refs"] = sourceRefs.DeepClone(), ["reviewed_import"] = false,
        };
        try
        {
            using var locked = Lock(folder, ".evidence.lock");
            var sources = PdfEvidence.Select(source, selection);
            var cached = Directory.Exists(output);
            JsonObject manifest;
            if (cached)
            {
                manifest = Verify(folder, sourceRefs);
                if (render && manifest["rendered"]?.GetValue<bool>() != true) throw new InvalidDataException("Existing evidence omits rendering; choose a separate batch directory");
            }
            else
            {
                result["state"] = "running";
                result["started_at"] = Stamp();
                result["pid"] = Environment.ProcessId;
                WriteJson(status, result);
                var stage = Path.Combine(folder, $".evidence-stage-{Guid.NewGuid():N}");
                try
                {
                    var docs = await PdfEvidence.Write(sources, stage, render, cancellation);
                    var candidates = new JsonArray();
                    foreach (var doc in docs)
                        foreach (var page in doc!["pages"]!.AsArray())
                        {
                            var headings = Text(page!.AsObject(), "text").Split('\n').Where(line => Heading().IsMatch(line)).Select(line => line.Trim()).ToArray();
                            if (headings.Length == 0) continue;
                            candidates.Add(new JsonObject
                            {
                                ["source_id"] = doc["source_id"]?.DeepClone(), ["page"] = page["page"]?.DeepClone(),
                                ["headings"] = Node(headings), ["source_refs"] = page["source_refs"]?.DeepClone(),
                            });
                        }
                    WriteJson(Path.Combine(stage, "structure-draft.json"), new JsonObject
                    {
                        ["status"] = "requires_structure_review", ["reviewed_import"] = false,
                        ["note"] = "Heading candidates and complete page text; no inferred questions or keys.",
                        ["selection"] = selection.DeepClone(), ["source_refs"] = sourceRefs.DeepClone(), ["pages"] = candidates,
                    });
                    var pageRefs = Read<JsonObject>(Path.Combine(stage, "page-index.json"))["pages"]!.AsArray()
                        .ToDictionary(value => Text(value!.AsObject(), "path"), value => value!["source_refs"]);
                    var artifacts = new JsonArray();
                    foreach (var file in Directory.EnumerateFiles(stage, "*", SearchOption.AllDirectories).Order(StringComparer.Ordinal))
                    {
                        var relative = $"evidence/{Path.GetRelativePath(stage, file).Replace(Path.DirectorySeparatorChar, '/')}";
                        artifacts.Add(new JsonObject
                        {
                            ["path"] = relative, ["bytes"] = new FileInfo(file).Length, ["sha256"] = Digest(file),
                            ["source_refs"] = (pageRefs.GetValueOrDefault(relative) ?? sourceRefs).DeepClone(),
                        });
                    }
                    manifest = new JsonObject
                    {
                        ["schema_version"] = "1.0", ["selection"] = selection.DeepClone(), ["source_refs"] = sourceRefs.DeepClone(),
                        ["reviewed_import"] = false, ["rendered"] = render, ["page_count"] = docs.Sum(doc => doc!["pages"]!.AsArray().Count), ["artifacts"] = artifacts,
                    };
                    WriteJson(Path.Combine(stage, "artifact-manifest.json"), manifest);
                    cancellation.ThrowIfCancellationRequested();
                    Directory.Move(stage, output);
                }
                finally { if (Directory.Exists(stage)) Directory.Delete(stage, recursive: true); }
            }
            result["state"] = "evidence_ready";
            result["cached"] = cached;
            result["page_count"] = manifest["page_count"]?.DeepClone();
            result["rendered"] = manifest["rendered"]?.DeepClone();
        }
        catch (Exception error) when (AudioBatch.IsJobFailure(error))
        {
            result["state"] = "failed";
            result["error"] = error.Message;
        }
        result["finished_at"] = Stamp();
        WriteJson(status, result);
        return result;
    }

    private static JsonObject Verify(string folder, JsonArray binding)
    {
        var manifest = Read<JsonObject>(Inside(folder, "evidence/artifact-manifest.json"));
        if (!JsonNode.DeepEquals(manifest["source_refs"], binding)) throw new InvalidDataException("Completed evidence has different source identities");
        var declared = new HashSet<string>(StringComparer.Ordinal);
        foreach (var artifact in manifest["artifacts"]!.AsArray())
        {
            var row = artifact!.AsObject();
            var relative = Text(row, "path");
            var file = Inside(folder, relative);
            if (!File.Exists(file) || new FileInfo(file).Length != row["bytes"]!.GetValue<long>() ||
                Digest(file) != Text(row, "sha256") || !declared.Add(relative))
                throw new InvalidDataException($"Evidence artifact failed integrity: {relative}");
        }
        var actual = Directory.EnumerateFiles(Path.Combine(folder, "evidence"), "*", SearchOption.AllDirectories)
            .Select(file => Path.GetRelativePath(folder, file).Replace(Path.DirectorySeparatorChar, '/'))
            .Where(file => file != "evidence/artifact-manifest.json");
        if (!declared.SetEquals(actual)) throw new InvalidDataException("Evidence contains undeclared artifacts");
        return manifest;
    }

    private static JsonArray Binding(JsonObject job) => new(job["sources"]!.AsObject().OrderBy(item => item.Key, StringComparer.Ordinal).Select(item => (JsonNode)new JsonObject
    {
        ["source_id"] = item.Key, ["url"] = item.Value!["url"]!.DeepClone(), ["sha256"] = item.Value["sha256"]!.DeepClone(),
    }).ToArray());

    private static string Identity(IEnumerable<(string Name, string Sha)> files) => string.Join('\n', files.OrderBy(file => file.Name, StringComparer.Ordinal).Select(file => $"{file.Name}:{file.Sha}"));
    private static string Stamp() => DateTimeOffset.UtcNow.ToString("O", CultureInfo.InvariantCulture);
    private static JsonObject? Optional(string path) => File.Exists(path) ? Read<JsonObject>(path) : null;
    private static string Text(JsonObject node, string key) => node[key]?.ToString() ?? throw new InvalidDataException($"Missing evidence field {key}");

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
