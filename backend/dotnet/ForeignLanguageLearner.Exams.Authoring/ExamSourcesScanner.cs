using System.Collections.Concurrent;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams.Packages;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>
/// Read-only view of the ExamSources archive (decision 9: nothing is ever written there).
/// Packages are generated/&lt;exam-id&gt;-&lt;variant&gt;/ with exam.json and artifact-manifest.json;
/// deferred/index.json lists withheld exams; publications/**/*-aws-receipt.json records AWS imports.
/// Summaries are cached by exam.json size and modification time.
/// </summary>
public sealed class ExamSourcesScanner(string root)
{
    private sealed record Cached(long Length, DateTime Modified, AdminVariant Variant, string Directory);
    private readonly ConcurrentDictionary<string, Cached> cache = new(StringComparer.Ordinal);
    public string Root { get; } = PackageFiles.RealPath(root);

    public IReadOnlyList<AdminVariant> Variants()
    {
        var generated = Path.Combine(Root, "generated");
        if (!Directory.Exists(generated)) throw new DirectoryNotFoundException("ExamSources has no generated/ directory");
        var seen = new HashSet<string>(StringComparer.Ordinal);
        var result = new List<AdminVariant>();
        foreach (var directory in Directory.EnumerateDirectories(generated).Order(StringComparer.Ordinal))
        {
            var examPath = Path.Combine(directory, "exam.json");
            if (!File.Exists(examPath) || !File.Exists(Path.Combine(directory, "artifact-manifest.json"))) continue;
            if (new FileInfo(directory).LinkTarget is not null) continue;
            seen.Add(directory);
            var info = new FileInfo(examPath);
            if (!cache.TryGetValue(directory, out var cached) || cached.Length != info.Length || cached.Modified != info.LastWriteTimeUtc)
            {
                cached = Load(directory, info);
                cache[directory] = cached;
            }
            result.Add(cached.Variant);
        }
        foreach (var stale in cache.Keys.Where(key => !seen.Contains(key))) cache.TryRemove(stale, out _);
        return result;
    }

    /// <summary>Package directory of a revision, or null.</summary>
    public string? PackageDirectory(string examId, string revision)
    {
        Variants();
        return cache.Values.FirstOrDefault(row => row.Variant.ExamId == examId && row.Variant.Revision == revision)?.Directory;
    }

    public ISet<string> Deferred()
    {
        var path = Path.Combine(Root, "deferred", "index.json");
        if (!File.Exists(path)) return new HashSet<string>(StringComparer.Ordinal);
        var index = JsonNode.Parse(File.ReadAllText(path))!.AsObject();
        return PackageSummary.StringsOf(index["withheld_exam_ids"]).ToHashSet(StringComparer.Ordinal);
    }

    /// <summary>Newest AWS import receipt per exam (by file modification time).</summary>
    public IReadOnlyDictionary<string, string> ReceiptRevisions()
    {
        var publications = Path.Combine(Root, "publications");
        var result = new Dictionary<string, (DateTime At, string Revision)>(StringComparer.Ordinal);
        if (!Directory.Exists(publications)) return new Dictionary<string, string>();
        foreach (var path in Directory.EnumerateFiles(publications, "*-aws-receipt.json", SearchOption.AllDirectories))
        {
            JsonObject? receipt;
            try { receipt = JsonNode.Parse(File.ReadAllText(path)) as JsonObject; }
            catch (System.Text.Json.JsonException) { continue; }
            var body = receipt?["result"] as JsonObject ?? receipt;
            if (PackageSummary.Str(body, "exam_id") is not { } exam || PackageSummary.Str(body, "revision") is not { } revision) continue;
            var at = File.GetLastWriteTimeUtc(path);
            if (!result.TryGetValue(exam, out var prior) || prior.At < at) result[exam] = (at, revision);
        }
        return result.ToDictionary(pair => pair.Key, pair => pair.Value.Revision, StringComparer.Ordinal);
    }

    private static Cached Load(string directory, FileInfo examFile)
    {
        var exam = JsonNode.Parse(File.ReadAllText(examFile.FullName))!.AsObject();
        var audioPath = Path.Combine(directory, "audio.json");
        var audio = File.Exists(audioPath) ? JsonNode.Parse(File.ReadAllText(audioPath)) as JsonObject : null;
        var qualityPath = Path.Combine(directory, "quality-report.json");
        var quality = File.Exists(qualityPath) ? JsonNode.Parse(File.ReadAllText(qualityPath)) as JsonObject : null;
        var examId = PackageSummary.Str(exam, "id") ?? throw new InvalidDataException($"Package without id: {directory}");
        var revision = PackageSummary.Str(exam, "revision") ?? throw new InvalidDataException($"Package without revision: {directory}");
        var variant = new AdminVariant(examId, VariantOrder.VariantName(examId, Path.GetFileName(directory)), revision, "sources",
            new DateTimeOffset(examFile.LastWriteTimeUtc, TimeSpan.Zero), null, PackageSummary.Build(exam, audio, quality));
        return new Cached(examFile.Length, examFile.LastWriteTimeUtc, variant, directory);
    }
}
