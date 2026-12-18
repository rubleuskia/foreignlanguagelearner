using System.Text.Json;
using System.Text.Json.Nodes;
using static ForeignLanguageLearner.Exams.Packages.ExamPackageValidation;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

namespace ForeignLanguageLearner.Exams.Packages;

public sealed record ImportPackage(string Root, JsonObject Exam, JsonObject? Audio, JsonObject Manifest, JsonObject Summary)
{
    public string ExamId => Text(Exam, "id");
    public string Revision => Text(Exam, "revision");
    public string ManifestDigest => ExamApplicationService.Fingerprint(Manifest);
    public IEnumerable<JsonObject> Artifacts => Objects(Manifest, "artifacts");

    public JsonObject Preview(string action) => new()
    {
        ["exam_id"] = ExamId, ["revision"] = Revision, ["manifest_digest"] = ManifestDigest,
        ["content_digest"] = Revision, ["summary"] = Summary.DeepClone(), ["action"] = action,
        ["errors"] = new JsonArray(), ["warnings"] = new JsonArray("Machine audio ranges retain their review state. Publication requires explicit commit."),
    };

    public static ImportPackage Load(string directory)
    {
        try
        {
            var root = RealPath(directory);
            var files = new HashSet<string>(StringComparer.Ordinal);
            var pending = new Stack<string>();
            pending.Push(root);
            while (pending.TryPop(out var folder))
            {
                foreach (var path in Directory.EnumerateFileSystemEntries(folder))
                {
                    if (File.GetAttributes(path).HasFlag(FileAttributes.ReparsePoint))
                        throw new ExamException("EXAM_SYMLINK_NOT_ALLOWED");
                    if (Directory.Exists(path)) pending.Push(path);
                    else files.Add(Path.GetRelativePath(root, path).Replace(Path.DirectorySeparatorChar, '/'));
                }
            }
            var manifest = Read<JsonObject>(Inside(root, "artifact-manifest.json"));
            var exam = Read<JsonObject>(Inside(root, "exam.json"));
            var audio = files.Contains("audio.json") ? Read<JsonObject>(Inside(root, "audio.json")) : null;
            var rows = Objects(manifest, "artifacts").ToArray();
            if (rows.Length is < 1 or > 10000) throw new ExamException("INVALID_EXAM_ARTIFACT_MANIFEST");
            var checkedFiles = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
            foreach (var row in rows)
            {
                var name = Text(row, "path");
                var path = RelativeFile(root, name);
                if (name == "artifact-manifest.json" || !checkedFiles.TryAdd(name, row) || !files.Contains(name) ||
                    row["bytes"]?.GetValue<long>() is not > 0 || new FileInfo(path).Length != row["bytes"]!.GetValue<long>() ||
                    Digest(path) != Text(row, "sha256"))
                    throw new ExamException("EXAM_ARTIFACT_MISMATCH", 400, new JsonObject { ["path"] = name });
                if (!Objects(row, "source_refs").Any()) throw new ExamException("MISSING_ARTIFACT_PROVENANCE");
            }
            files.Remove("artifact-manifest.json");
            if (!files.SetEquals(checkedFiles.Keys)) throw new ExamException("UNLISTED_EXAM_ARTIFACT");
            if (Text(manifest, "exam_id") != Text(exam, "id") || Text(manifest, "revision") != Text(exam, "revision"))
                throw new ExamException("EXAM_MANIFEST_REVISION_MISMATCH");
            var summary = Validate(exam);
            if (Strings(exam, "interactive_section_ids").Contains("listening"))
                ValidateAudio(audio ?? throw new ExamException("EXAM_AUDIO_SOURCE_MISMATCH"), exam);
            if (ExamPackageValidation.Revision(exam, audio) != Text(exam, "revision"))
                throw new ExamException("EXAM_REVISION_MISMATCH");
            var sources = Objects(exam, "sources").ToDictionary(source => Text(source, "id"), StringComparer.Ordinal);
            foreach (var source in sources.Values)
            {
                if (!checkedFiles.TryGetValue(Text(source, "path"), out var artifact) ||
                    Text(artifact, "sha256") != Text(source, "sha256") || artifact["bytes"]!.GetValue<long>() != source["bytes"]!.GetValue<long>())
                    throw new ExamException("EXAM_ORIGINAL_MISMATCH");
            }
            foreach (var reference in rows.SelectMany(row => Objects(row, "source_refs")))
                if (!sources.TryGetValue(Text(reference, "source_id"), out var source) ||
                    reference.ContainsKey("sha256") && Text(reference, "sha256") != Text(source, "sha256") ||
                    reference.ContainsKey("url") && Text(reference, "url") != Text(source, "url"))
                    throw new ExamException("ARTIFACT_ORIGINAL_BINDING_MISMATCH");
            summary.Remove("grading_modes");
            summary.Remove("source_missing_sections");
            return new ImportPackage(root, exam, audio, manifest, summary);
        }
        catch (Exception error) when (error is IOException or ArgumentException or JsonException or InvalidOperationException or UnauthorizedAccessException)
        {
            throw new ExamException("INVALID_EXAM_PACKAGE", 400, new JsonObject { ["issue"] = error.Message[..Math.Min(error.Message.Length, 500)] });
        }
    }

    public static string RelativeFile(string root, string name)
    {
        if (name.Contains('\\') || name.Split('/').Any(piece => piece is "" or "." or ".."))
            throw new ExamException("INVALID_EXAM_ARTIFACT_PATH");
        return Inside(root, name);
    }

    public static JsonObject CatalogEntry(JsonObject exam)
    {
        var result = Pick(exam, ["id", "revision", "title", "language", "level", "audience", "session", "interactive_section_ids"]);
        result["sections"] = new JsonArray(Objects(exam, "sections").Select(section =>
            Pick(section, ["id", "title", "status", "max_score_units", "time_limit_seconds"])).ToArray());
        result["download_bytes"] = Objects(exam, "sources").Where(source => Text(source, "id") is "paper" or "audio").Sum(source => source["bytes"]!.GetValue<long>());
        return result;
    }

    private static JsonObject Pick(JsonObject row, string[] fields) =>
        new(fields.Where(row.ContainsKey).Select(field => KeyValuePair.Create(field, row[field]?.DeepClone())));
}
