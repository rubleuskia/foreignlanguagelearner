using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams.Packages;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>
/// Builds the files of an admin publication over a base package: new exam.json and audio.json,
/// every other artifact (original PDF/MP3, page images, reports) byte-for-byte from the base,
/// and artifact-manifest.json with recalculated sizes and SHA-256 (decision 8).
/// The manifest is edited as the base package's document, so every field it has is kept; its digest is a fingerprint of that JSON.
/// </summary>
public static class AdminPackageBuilder
{
    public sealed record Files(byte[] Exam, byte[]? Audio, JsonObject Manifest, byte[] ManifestBytes)
    {
        public string ManifestDigest => ExamApplicationService.Fingerprint(Manifest);
        public IEnumerable<string> Changed => Audio is null ? ["exam.json"] : ["exam.json", "audio.json"];
        /// <summary>The artifacts of the new manifest.</summary>
        public IReadOnlyList<ManifestEntry> Artifacts => ManifestEntries.Read(Manifest);
    }

    public static Files Build(JsonObject baseManifest, JsonObject exam, JsonObject? audio)
    {
        var revision = exam["revision"]?.ToString() ?? throw new ExamException("INVALID_EXAM_PACKAGE");
        if (ExamPackageValidation.Revision(exam, audio) != revision) throw new ExamException("EXAM_REVISION_MISMATCH");
        var examBytes = Serialize(exam);
        var audioBytes = audio is null ? null : Serialize(audio);
        var manifest = baseManifest.DeepClone().AsObject();
        manifest["revision"] = revision;
        var rows = manifest["artifacts"] as JsonArray ?? throw new ExamException("INVALID_EXAM_ARTIFACT_MANIFEST");
        var examRow = rows.OfType<JsonObject>().FirstOrDefault(row => row["path"]?.ToString() == "exam.json") ?? throw new ExamException("INVALID_EXAM_ARTIFACT_MANIFEST");
        Describe(examRow, examBytes);
        var audioRow = rows.OfType<JsonObject>().FirstOrDefault(row => row["path"]?.ToString() == "audio.json");
        if (audioBytes is null)
        {
            if (audioRow is not null) rows.Remove(audioRow);
        }
        else if (audioRow is not null) Describe(audioRow, audioBytes);
        else
        {
            audioRow = new JsonObject { ["path"] = "audio.json", ["source_refs"] = examRow["source_refs"]?.DeepClone() };
            Describe(audioRow, audioBytes);
            rows.Add(audioRow);
        }
        return new Files(examBytes, audioBytes, manifest, Serialize(manifest));
    }

    public static byte[] Serialize(JsonNode value) =>
        Encoding.UTF8.GetBytes(value.ToJsonString(PackageFiles.JsonOptions) + "\n");

    private static void Describe(JsonObject row, byte[] bytes)
    {
        row["bytes"] = bytes.LongLength;
        row["sha256"] = Convert.ToHexStringLower(SHA256.HashData(bytes));
    }

    /// <summary>Media type of a package file by extension (no host-specific provider needed).</summary>
    public static string MediaType(string path) => Path.GetExtension(path).ToLowerInvariant() switch
    {
        ".pdf" => "application/pdf",
        ".mp3" => "audio/mpeg",
        ".png" => "image/png",
        ".jpg" or ".jpeg" => "image/jpeg",
        ".webp" => "image/webp",
        ".json" => "application/json",
        ".md" or ".txt" => "text/plain; charset=utf-8",
        _ => "application/octet-stream",
    };
}
