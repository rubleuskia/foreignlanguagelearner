using System.Collections.Concurrent;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams.Authoring;
using ForeignLanguageLearner.Exams.Packages;

namespace ForeignLanguageLearner.Exams.Admin;

/// <summary>
/// Local packages: the read-only ExamSources archive (optional) plus revisions committed into the
/// local site database. Publication builds a package under the storage root and goes through the
/// existing LocalExamStore dry-run and commit. File links are signed with the local API token.
/// </summary>
public sealed class LocalPackageSource(LocalExamStore store, string storageRoot, ExamSourcesScanner? sources, byte[] signingKey, TimeProvider clock) : IAdminPackageSource
{
    public const int LinkLifetimeSeconds = 900;
    private readonly ConcurrentDictionary<string, JsonObject> summaries = new(StringComparer.Ordinal);
    private readonly string root = PackageFiles.RealPath(storageRoot);

    public Task<IReadOnlyList<AdminVariant>> Variants(IReadOnlyList<AdminVariantRecord> adminVariants, CancellationToken ct)
    {
        var result = new List<AdminVariant>(sources?.Variants() ?? []);
        var known = result.Select(variant => (variant.ExamId, variant.Revision)).ToHashSet();
        foreach (var row in store.RevisionRows())
        {
            ct.ThrowIfCancellationRequested();
            if (known.Contains((row.ExamId, row.Revision))) continue;
            var admin = adminVariants.FirstOrDefault(record => record.ExamId == row.ExamId && record.Revision == row.Revision);
            result.Add(new AdminVariant(row.ExamId, admin?.Variant ?? "store-" + row.Revision[..12], row.Revision, admin is null ? "store" : "admin",
                admin?.PublishedAt ?? row.CreatedAt, admin?.BasedOn, Summary(row.ExamId, row.Revision, row.PackagePath)));
        }
        return Task.FromResult<IReadOnlyList<AdminVariant>>(result);
    }

    public Task<IReadOnlyDictionary<string, string>> PublishedRevisions(CancellationToken ct) => Task.FromResult(store.CatalogRevisions());
    public IReadOnlyDictionary<string, string> ReceiptRevisions() => sources?.ReceiptRevisions() ?? new Dictionary<string, string>();
    public ISet<string> Deferred() => sources?.Deferred() ?? new HashSet<string>(StringComparer.Ordinal);

    public async Task<AdminPackage?> Package(string examId, string revision, IReadOnlyList<AdminVariantRecord> adminVariants, CancellationToken ct)
    {
        var variant = (await Variants(adminVariants, ct)).FirstOrDefault(row => row.ExamId == examId && row.Revision == revision);
        if (variant is null || Directory(examId, revision) is not { } directory) return null;
        var exam = ReadObject(Path.Combine(directory, "exam.json"))!;
        if (exam["id"]?.ToString() != examId || exam["revision"]?.ToString() != revision) throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        return new AdminPackage(variant, exam, ReadObject(Path.Combine(directory, "audio.json")),
            ReadObject(Path.Combine(directory, "artifact-manifest.json")) ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503),
            ReadObject(Path.Combine(directory, "quality-report.json")));
    }

    public Task<JsonObject> Asset(string examId, string revision, string path, CancellationToken ct)
    {
        var (file, row) = Resolve(examId, revision, path);
        var expires = clock.GetUtcNow().ToUnixTimeSeconds() + LinkLifetimeSeconds;
        var url = $"/v1/admin-files/{Uri.EscapeDataString(examId)}/{revision}/{string.Join('/', path.Split('/').Select(Uri.EscapeDataString))}" +
            $"?expires={expires.ToString(CultureInfo.InvariantCulture)}&signature={Sign(examId, revision, path, expires)}";
        return Task.FromResult(new JsonObject
        {
            ["url"] = url, ["media_type"] = AdminPackageBuilder.MediaType(path), ["bytes"] = row?["bytes"]?.DeepClone() ?? new FileInfo(file).Length,
            ["expires_in"] = LinkLifetimeSeconds,
        });
    }

    /// <summary>Checks a signed file link and returns the file to stream.</summary>
    public (string File, string MediaType) OpenSigned(string examId, string revision, string path, string? expires, string? signature)
    {
        if (!long.TryParse(expires, NumberStyles.None, CultureInfo.InvariantCulture, out var until) || until < clock.GetUtcNow().ToUnixTimeSeconds() ||
            signature is null || !CryptographicOperations.FixedTimeEquals(Encoding.ASCII.GetBytes(signature), Encoding.ASCII.GetBytes(Sign(examId, revision, path, until))))
            throw new ExamException("INVALID_FILE_SIGNATURE", 403);
        var (file, _) = Resolve(examId, revision, path);
        return (file, AdminPackageBuilder.MediaType(path));
    }

    public async Task<JsonObject> DryRun(AdminPublication publication, CancellationToken ct)
    {
        var build = Build(publication);
        try
        {
            var report = store.Prepare(LocalHost.Owner, build);
            report["base_revision"] = publication.BaseRevision;
            return await Task.FromResult(report);
        }
        finally { System.IO.Directory.Delete(build, recursive: true); }
    }

    public Task<JsonObject> Commit(AdminPublication publication, string importId, string manifestDigest, string transactionId, CancellationToken ct)
    {
        var result = store.Commit(LocalHost.Owner, importId, transactionId, manifestDigest);
        if (result["revision"]?.ToString() != publication.Exam["revision"]?.ToString() || result["exam_id"]?.ToString() != publication.ExamId)
            throw new ExamException("EXAM_IMPORT_DIGEST_CONFLICT", 409);
        return Task.FromResult(result);
    }

    private string Build(AdminPublication publication)
    {
        var baseDirectory = Directory(publication.ExamId, publication.BaseRevision) ?? throw new ExamException("EXAM_REVISION_NOT_FOUND", 404);
        var baseManifest = ReadObject(Path.Combine(baseDirectory, "artifact-manifest.json")) ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        var files = AdminPackageBuilder.Build(baseManifest, publication.Exam, publication.Audio);
        var target = Path.Combine(root, "admin-builds", Guid.NewGuid().ToString("N"));
        System.IO.Directory.CreateDirectory(target);
        try
        {
            foreach (var row in PackageSummary.Objects(files.Manifest, "artifacts"))
            {
                var name = row["path"]!.ToString();
                var output = ImportPackage.RelativeFile(target, name);
                System.IO.Directory.CreateDirectory(Path.GetDirectoryName(output)!);
                if (name == "exam.json") File.WriteAllBytes(output, files.Exam);
                else if (name == "audio.json") File.WriteAllBytes(output, files.Audio!);
                else File.Copy(ImportPackage.RelativeFile(baseDirectory, name), output);
            }
            File.WriteAllBytes(Path.Combine(target, "artifact-manifest.json"), files.ManifestBytes);
            return target;
        }
        catch
        {
            System.IO.Directory.Delete(target, recursive: true);
            throw;
        }
    }

    private (string File, JsonObject? Row) Resolve(string examId, string revision, string path)
    {
        var directory = Directory(examId, revision) ?? throw new ExamException("EXAM_REVISION_NOT_FOUND", 404);
        var manifest = ReadObject(Path.Combine(directory, "artifact-manifest.json")) ?? throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        var row = PackageSummary.Objects(manifest, "artifacts").FirstOrDefault(artifact => artifact["path"]?.ToString() == path)
            ?? throw new ExamException("EXAM_ARTIFACT_NOT_FOUND", 404);
        var file = ImportPackage.RelativeFile(directory, path);
        if (!File.Exists(file)) throw new ExamException("EXAM_ARTIFACT_NOT_FOUND", 404);
        return (file, row);
    }

    private string? Directory(string examId, string revision)
    {
        if (sources?.PackageDirectory(examId, revision) is { } directory) return directory;
        return store.RevisionRows().Where(row => row.ExamId == examId && row.Revision == revision).Select(row => row.PackagePath).FirstOrDefault();
    }

    private JsonObject Summary(string examId, string revision, string directory) => summaries.GetOrAdd(examId + "/" + revision, _ =>
        PackageSummary.Build(ReadObject(Path.Combine(directory, "exam.json"))!, ReadObject(Path.Combine(directory, "audio.json")),
            ReadObject(Path.Combine(directory, "quality-report.json"))));

    private string Sign(string examId, string revision, string path, long expires) =>
        Convert.ToBase64String(HMACSHA256.HashData(signingKey, Encoding.UTF8.GetBytes($"{examId}\n{revision}\n{path}\n{expires.ToString(CultureInfo.InvariantCulture)}")))
            .TrimEnd('=').Replace('+', '-').Replace('/', '_');

    private static JsonObject? ReadObject(string path) => File.Exists(path) ? JsonNode.Parse(File.ReadAllText(path)) as JsonObject : null;
}
