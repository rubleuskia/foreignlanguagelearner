using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using static ForeignLanguageLearner.Exams.Packages.PackageField;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

namespace ForeignLanguageLearner.Exams.Packages;

/// <summary>
/// A verified exam package. <see cref="Exam"/>, <see cref="Audio"/> and <see cref="Manifest"/> are the package's documents exactly as
/// stored: the revision and manifest digest are fingerprints of their canonical JSON.
/// </summary>
public sealed record ImportPackage(string Root, JsonObject Exam, JsonObject? Audio, JsonObject Manifest, ImportSummary Summary)
{
    public string ExamId => Text(PackageExam.Read(Exam).Id, "id");
    public string Revision => Text(PackageExam.Read(Exam).Revision, "revision");
    public string ManifestDigest => ExamApplicationService.Fingerprint(Manifest);
    /// <summary>The artifacts the manifest lists (verified against the files by <see cref="Load"/>).</summary>
    public IEnumerable<PackageArtifact> Artifacts => Objects(PackageManifestDocument.Read(Manifest).Artifacts)
        .Select(row => new PackageArtifact(Text(row.Path, "path"), Text(row.Sha256, "sha256"), Value(row.Bytes) ?? throw new NullReferenceException()));

    public ImportPreview Preview(string action, string? importId = null) => new()
    {
        ExamId = ExamId, Revision = Revision, ManifestDigest = ManifestDigest, ContentDigest = Revision, Summary = Summary, Action = action,
        ImportId = importId,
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
            var listing = PackageManifestDocument.Read(manifest);
            var document = PackageExam.Read(exam);
            var rows = Objects(listing.Artifacts).ToArray();
            if (rows.Length is < 1 or > 10000) throw new ExamException("INVALID_EXAM_ARTIFACT_MANIFEST");
            var checkedFiles = new Dictionary<string, ManifestArtifact>(StringComparer.Ordinal);
            foreach (var row in rows)
            {
                var name = Text(row.Path, "path");
                var path = RelativeFile(root, name);
                if (name == "artifact-manifest.json" || !checkedFiles.TryAdd(name, row) || !files.Contains(name) ||
                    Value(row.Bytes) is not > 0 || new FileInfo(path).Length != Value(row.Bytes) || Digest(path) != Text(row.Sha256, "sha256"))
                    throw new ExamException("EXAM_ARTIFACT_MISMATCH", 400, new ArtifactErrorDetails(name));
                if (!Objects(row.SourceRefs).Any()) throw new ExamException("MISSING_ARTIFACT_PROVENANCE");
            }
            files.Remove("artifact-manifest.json");
            if (!files.SetEquals(checkedFiles.Keys)) throw new ExamException("UNLISTED_EXAM_ARTIFACT");
            if (Text(listing.ExamId, "exam_id") != Text(document.Id, "id") || Text(listing.Revision, "revision") != Text(document.Revision, "revision"))
                throw new ExamException("EXAM_MANIFEST_REVISION_MISMATCH");
            var report = ExamPackageValidation.Check(exam);
            if (Strings(document.InteractiveSectionIds).Contains("listening"))
                ExamPackageValidation.CheckAudio(audio ?? throw new ExamException("EXAM_AUDIO_SOURCE_MISMATCH"), exam);
            if (ExamPackageValidation.Revision(exam, audio) != Text(document.Revision, "revision"))
                throw new ExamException("EXAM_REVISION_MISMATCH");
            var sources = Objects(document.Sources).ToDictionary(source => Text(source.Id, "id"), StringComparer.Ordinal);
            foreach (var source in sources.Values)
            {
                if (!checkedFiles.TryGetValue(Text(source.Path, "path"), out var artifact) ||
                    Text(artifact.Sha256, "sha256") != Text(source.Sha256, "sha256") ||
                    (Value(artifact.Bytes) ?? throw new NullReferenceException()) != (Value(source.Bytes) ?? throw new NullReferenceException()))
                    throw new ExamException("EXAM_ORIGINAL_MISMATCH");
            }
            foreach (var reference in rows.SelectMany(row => Objects(row.SourceRefs)))
                if (!sources.TryGetValue(Text(reference.SourceId, "source_id"), out var source) ||
                    reference.Sha256.IsPresent && Text(reference.Sha256, "sha256") != Text(source.Sha256, "sha256") ||
                    reference.Url.IsPresent && Text(reference.Url, "url") != Text(source.Url, "url"))
                    throw new ExamException("ARTIFACT_ORIGINAL_BINDING_MISMATCH");
            return new ImportPackage(root, exam, audio, manifest, new ImportSummary(report.SectionCount, report.TaskCount, report.ItemCount));
        }
        catch (Exception error) when (error is IOException or ArgumentException or JsonException or InvalidOperationException or UnauthorizedAccessException)
        {
            throw new ExamException("INVALID_EXAM_PACKAGE", 400, new PackageErrorDetails(error.Message[..Math.Min(error.Message.Length, 500)]));
        }
    }

    public static string RelativeFile(string root, string name)
    {
        if (name.Contains('\\') || name.Split('/').Any(piece => piece is "" or "." or ".."))
            throw new ExamException("INVALID_EXAM_ARTIFACT_PATH");
        return Inside(root, name);
    }

    public static ExamCatalogSummary CatalogEntry(JsonObject exam) => ExamCatalogSummary.From(exam);

}

/// <summary>A package file listed in <c>artifact-manifest.json</c>.</summary>
public sealed record PackageArtifact(string Path, string Sha256, long Bytes);

/// <summary>Structure counts shown before an import is committed.</summary>
public sealed record ImportSummary(
    [property: JsonPropertyName("section_count")] int SectionCount,
    [property: JsonPropertyName("task_count")] int TaskCount,
    [property: JsonPropertyName("item_count")] int ItemCount);

/// <summary>Dry-run result of an import; <c>import_id</c> is present once the package is staged.</summary>
public sealed record ImportPreview
{
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("manifest_digest")] public required string ManifestDigest { get; init; }
    [JsonPropertyName("content_digest")] public required string ContentDigest { get; init; }
    [JsonPropertyName("summary")] public required ImportSummary Summary { get; init; }
    /// <summary><c>publish_revision</c> or <c>unchanged</c> (local); <c>validated</c> (cloud dry run).</summary>
    [JsonPropertyName("action")] public required string Action { get; init; }
    [JsonPropertyName("errors")] public string[] Errors { get; init; } = [];
    [JsonPropertyName("warnings")] public string[] Warnings { get; init; } = ["Machine audio ranges retain their review state. Publication requires explicit commit."];
    [JsonPropertyName("import_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ImportId { get; init; }
}
