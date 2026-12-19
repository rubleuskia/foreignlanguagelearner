using System.Globalization;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using ForeignLanguageLearner.Exams.Packages;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

namespace ForeignLanguageLearner.Exams.Admin;

/// <summary>
/// The pilot host's SQLite store. JSON columns hold typed documents (<c>summary_json</c>: <see cref="ImportSummary"/>,
/// <c>result_json</c>: <see cref="ImportResult"/>, <c>data_json</c>: <see cref="ExamAttempt"/>); <c>exam_json</c> and
/// <c>audio_json</c> are the package documents as published.
/// </summary>
public sealed class LocalExamStore : IExamStore
{
    private readonly string root;
    private readonly string connectionString;
    private const string Schema = """
CREATE TABLE IF NOT EXISTS imports(
 import_id TEXT PRIMARY KEY, owner TEXT NOT NULL, manifest_digest TEXT NOT NULL,
 exam_id TEXT NOT NULL, revision TEXT NOT NULL, package_path TEXT NOT NULL,
 summary_json TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'prepared',
 result_json TEXT, created_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS revisions(
 exam_id TEXT NOT NULL, revision TEXT NOT NULL, content_digest TEXT NOT NULL,
 manifest_digest TEXT NOT NULL, package_path TEXT NOT NULL,
 exam_json TEXT NOT NULL, audio_json TEXT, created_at REAL NOT NULL,
 PRIMARY KEY(exam_id,revision)
);
CREATE TABLE IF NOT EXISTS catalog(
 exam_id TEXT PRIMARY KEY, revision TEXT NOT NULL,
 FOREIGN KEY(exam_id,revision) REFERENCES revisions(exam_id,revision)
);
CREATE TABLE IF NOT EXISTS import_transactions(
 owner TEXT NOT NULL, transaction_id TEXT NOT NULL, import_id TEXT NOT NULL,
 manifest_digest TEXT NOT NULL, result_json TEXT NOT NULL,
 PRIMARY KEY(owner,transaction_id)
);
CREATE TABLE IF NOT EXISTS attempts(
 owner TEXT NOT NULL, attempt_id TEXT NOT NULL,
 exam_id TEXT NOT NULL, revision TEXT NOT NULL, version INTEGER NOT NULL,
 data_json TEXT NOT NULL, created_at REAL NOT NULL, updated_at REAL NOT NULL,
 PRIMARY KEY(owner,attempt_id),
 FOREIGN KEY(exam_id,revision) REFERENCES revisions(exam_id,revision)
);
CREATE TABLE IF NOT EXISTS attempt_changes(
 owner TEXT NOT NULL, attempt_id TEXT NOT NULL, change_id TEXT NOT NULL,
 request_digest TEXT NOT NULL, PRIMARY KEY(owner,attempt_id,change_id),
 FOREIGN KEY(owner,attempt_id) REFERENCES attempts(owner,attempt_id)
);
CREATE INDEX IF NOT EXISTS attempts_owner_updated ON attempts(owner,updated_at DESC);
""";

    public LocalExamStore(string storageRoot)
    {
        root = RealPath(storageRoot);
        Directory.CreateDirectory(root);
        connectionString = new SqliteConnectionStringBuilder
        {
            DataSource = Path.Combine(root, "exams.sqlite3"), DefaultTimeout = 30, ForeignKeys = true,
        }.ToString();
        using var db = Open();
        Execute(db, null, "PRAGMA journal_mode=WAL");
        Execute(db, null, Schema);
    }

    private SqliteConnection Open()
    {
        var db = new SqliteConnection(connectionString);
        db.Open();
        Execute(db, null, "PRAGMA synchronous=FULL");
        return db;
    }

    public ImportPreview Prepare(string owner, string packageRoot)
    {
        ValidateOwner(owner);
        var package = ImportPackage.Load(packageRoot);
        var id = Guid.NewGuid().ToString();
        var staged = Path.Combine(root, "imports", id);
        try
        {
            Directory.CreateDirectory(staged);
            foreach (var artifact in package.Artifacts.Select(artifact => artifact.Path).Append("artifact-manifest.json"))
            {
                var target = ImportPackage.RelativeFile(staged, artifact);
                Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                using var input = File.OpenRead(ImportPackage.RelativeFile(package.Root, artifact));
                using var output = new FileStream(target, FileMode.CreateNew);
                input.CopyTo(output);
                output.Flush(flushToDisk: true);
            }
            if (ImportPackage.Load(staged).ManifestDigest != package.ManifestDigest)
                throw new ExamException("EXAM_PACKAGE_CHANGED_DURING_IMPORT", 409);
            using var db = Open();
            using var tx = db.BeginTransaction();
            Execute(db, tx, "INSERT INTO imports(import_id,owner,manifest_digest,exam_id,revision,package_path,summary_json,created_at) VALUES($id,$owner,$digest,$exam,$revision,$path,$summary,$now)",
                ("id", id), ("owner", owner), ("digest", package.ManifestDigest), ("exam", package.ExamId), ("revision", package.Revision),
                ("path", staged), ("summary", ExamJson.Serialize(package.Summary)), ("now", Now()));
            var existing = Scalar(db, tx, "SELECT 1 FROM revisions WHERE exam_id=$exam AND revision=$revision",
                ("exam", package.ExamId), ("revision", package.Revision)) is not null;
            tx.Commit();
            return package.Preview(existing ? "unchanged" : "publish_revision", id);
        }
        catch
        {
            DeleteStage(staged);
            throw;
        }
    }

    public ImportResult Commit(string owner, string importId, string transactionId, string digest)
    {
        ValidateOwner(owner);
        importId = Uuid(importId);
        transactionId = Uuid(transactionId);
        using var db = Open();
        using var tx = db.BeginTransaction();
        var prior = Row(db, tx, "SELECT import_id,manifest_digest,result_json FROM import_transactions WHERE owner=$owner AND transaction_id=$id",
            ("owner", owner), ("id", transactionId));
        if (prior is not null)
        {
            if (prior[0] != importId || prior[1] != digest) throw new ExamException("IMPORT_TRANSACTION_CONFLICT", 409);
            return ExamJson.Read<ImportResult>(prior[2]!);
        }
        var pending = Row(db, tx, "SELECT manifest_digest,exam_id,revision,package_path,state,result_json FROM imports WHERE owner=$owner AND import_id=$id",
            ("owner", owner), ("id", importId)) ?? throw new ExamException("EXAM_IMPORT_NOT_FOUND", 404);
        if (pending[0] != digest) throw new ExamException("EXAM_IMPORT_DIGEST_CONFLICT", 409);
        var (examId, revision, staged) = (pending[1]!, pending[2]!, pending[3]!);
        ImportResult result;
        if (pending[4] == "committed") result = ExamJson.Read<ImportResult>(pending[5]!);
        else
        {
            var final = Path.Combine(root, "packages", examId, revision);
            // Recover a moved package if a previous process stopped before committing the database.
            var package = ImportPackage.Load(Directory.Exists(staged) ? staged : final);
            if (package.ManifestDigest != digest || package.ExamId != examId || package.Revision != revision)
                throw new ExamException("EXAM_PACKAGE_CHANGED_AFTER_DRY_RUN", 409);
            var existing = Row(db, tx, "SELECT exam_json,audio_json FROM revisions WHERE exam_id=$exam AND revision=$revision",
                ("exam", examId), ("revision", revision));
            if (existing is not null)
            {
                if (!JsonNode.DeepEquals(Parse(existing[0]!), package.Exam) ||
                    !JsonNode.DeepEquals(existing[1] is { } audio ? Parse(audio) : null, package.Audio))
                    throw new ExamException("IMMUTABLE_EXAM_REVISION_CONFLICT", 409);
            }
            else
            {
                Directory.CreateDirectory(Path.GetDirectoryName(final)!);
                if (Directory.Exists(final))
                {
                    var recovered = ImportPackage.Load(final);
                    if (recovered.Revision != package.Revision)
                        throw new ExamException("EXAM_CONTENT_STORAGE_CONFLICT", 409);
                }
                else Directory.Move(staged, final);
                Execute(db, tx, "INSERT INTO revisions VALUES($exam,$revision,$revision,$digest,$path,$json,$audio,$now)",
                    ("exam", examId), ("revision", revision), ("digest", digest), ("path", final),
                    ("json", package.Exam.ToJsonString()), ("audio", package.Audio?.ToJsonString()), ("now", Now()));
                Execute(db, tx, "INSERT INTO catalog VALUES($exam,$revision) ON CONFLICT(exam_id) DO UPDATE SET revision=excluded.revision",
                    ("exam", examId), ("revision", revision));
            }
            result = new ImportResult { ImportId = importId, ExamId = examId, Revision = revision, ManifestDigest = digest, ContentUnchanged = existing is not null };
            Execute(db, tx, "UPDATE imports SET state='committed',result_json=$result WHERE import_id=$id",
                ("result", ExamJson.Serialize(result)), ("id", importId));
        }
        Execute(db, tx, "INSERT INTO import_transactions VALUES($owner,$id,$import,$digest,$result)",
            ("owner", owner), ("id", transactionId), ("import", importId), ("digest", digest), ("result", ExamJson.Serialize(result)));
        tx.Commit();
        DeleteStage(staged);
        return result;
    }

    private void DeleteStage(string stage)
    {
        var imports = Path.Combine(root, "imports");
        if (Path.GetDirectoryName(stage) == imports && Directory.Exists(stage))
            Directory.Delete(stage, recursive: true);
    }

    /// <summary>Every committed revision: exam, revision, package directory and creation time.</summary>
    public IReadOnlyList<StoredRevision> RevisionRows()
    {
        using var db = Open();
        using var command = Command(db, null, "SELECT exam_id,revision,package_path,created_at FROM revisions ORDER BY exam_id,created_at");
        using var reader = command.ExecuteReader();
        var rows = new List<StoredRevision>();
        while (reader.Read())
            rows.Add(new StoredRevision(reader.GetString(0), reader.GetString(1), reader.GetString(2), DateTimeOffset.FromUnixTimeMilliseconds((long)(reader.GetDouble(3) * 1000))));
        return rows;
    }

    /// <summary>Active catalog revision per exam.</summary>
    public IReadOnlyDictionary<string, string> CatalogRevisions()
    {
        using var db = Open();
        using var command = Command(db, null, "SELECT exam_id,revision FROM catalog");
        using var reader = command.ExecuteReader();
        var rows = new Dictionary<string, string>(StringComparer.Ordinal);
        while (reader.Read()) rows[reader.GetString(0)] = reader.GetString(1);
        return rows;
    }


    public Task<ActiveExam?> GetActiveCatalogEntry(string examId, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        using var db = Open();
        var revision = Scalar(db, null, "SELECT revision FROM catalog WHERE exam_id=$id", ("id", examId)) as string;
        return Task.FromResult(revision is null ? null : new ActiveExam(examId, revision));
    }

    public Task<IReadOnlyList<ExamCatalogSummary>> GetActiveCatalog(CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        using var db = Open();
        return Task.FromResult<IReadOnlyList<ExamCatalogSummary>>(Column(db, "SELECT exam_json FROM catalog JOIN revisions USING(exam_id,revision) ORDER BY exam_id")
            .Select(Parse).Select(ImportPackage.CatalogEntry).ToArray());
    }

    public Task<ExamRevision?> GetRevision(string examId, string revision, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        using var db = Open();
        var row = Row(db, null, "SELECT exam_json,audio_json FROM revisions WHERE exam_id=$id AND revision=$revision", ("id", examId), ("revision", revision));
        return Task.FromResult(row is null ? null : new ExamRevision(Parse(row[0]!), row[1] is { } audio ? Parse(audio) : null));
    }

    public (string Path, ExamDownload Metadata) ResolveAsset(string examId, string revision, string sourceId)
    {
        if (sourceId is not ("paper" or "audio")) throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
        using var db = Open();
        var row = Row(db, null, "SELECT package_path,exam_json FROM revisions WHERE exam_id=$id AND revision=$revision",
            ("id", examId), ("revision", revision)) ?? throw new ExamException("EXAM_NOT_FOUND", 404);
        var source = ExamPaper.Read(Parse(row[1]!)).Sources.SingleOrDefault(item => item.Id == sourceId)
            ?? throw new ExamException("EXAM_SOURCE_NOT_FOUND", 404);
        var path = ImportPackage.RelativeFile(row[0]!, source.Path);
        if (!File.Exists(path) || new FileInfo(path).Length != source.Bytes || Digest(path) != source.Sha256)
            throw new ExamException("EXAM_ASSET_DAMAGED", 503);
        return (path, new ExamDownload
        {
            Bytes = source.Bytes, Sha256 = source.Sha256, MediaType = source.MediaType,
            DownloadPath = $"/v1/exams/{Uri.EscapeDataString(examId)}/revisions/{Uri.EscapeDataString(revision)}/sources/{sourceId}/content",
        });
    }

    public Task<ExamDownload?> GetPublicDownload(string examId, string revision, string sourceId, string mediaType, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        return Task.FromResult<ExamDownload?>(ResolveAsset(examId, revision, sourceId).Metadata);
    }

    public Task<ExamAttempt?> GetAttempt(string owner, string attemptId, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        using var db = Open();
        var json = Scalar(db, null, "SELECT data_json FROM attempts WHERE owner=$owner AND attempt_id=$id", ("owner", owner), ("id", attemptId)) as string;
        return Task.FromResult(json is null ? null : ExamJson.Read<ExamAttempt>(json));
    }

    public Task<IReadOnlyList<string>> ListAttemptIds(string owner, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        using var db = Open();
        return Task.FromResult<IReadOnlyList<string>>(Column(db, "SELECT attempt_id FROM attempts WHERE owner=$owner ORDER BY updated_at DESC,attempt_id", ("owner", owner)));
    }

    public Task<string?> GetChangeDigest(string owner, string attemptId, string changeId, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        using var db = Open();
        return Task.FromResult(Scalar(db, null, "SELECT request_digest FROM attempt_changes WHERE owner=$owner AND attempt_id=$id AND change_id=$change",
            ("owner", owner), ("id", attemptId), ("change", changeId)) as string);
    }

    public Task<bool> TryCreateAttempt(string owner, ExamAttempt attempt, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        using var db = Open();
        var count = Execute(db, null, """
            INSERT INTO attempts(owner,attempt_id,exam_id,revision,version,data_json,created_at,updated_at)
            VALUES($owner,$id,$exam,$revision,$version,$data,$created,$updated) ON CONFLICT(owner,attempt_id) DO NOTHING
            """, ("owner", owner), ("id", attempt.Id), ("exam", attempt.ExamId), ("revision", attempt.Revision),
            ("version", attempt.Version), ("data", ExamJson.Serialize(attempt)),
            ("created", Epoch(attempt.CreatedAt)), ("updated", Epoch(attempt.UpdatedAt)));
        return Task.FromResult(count == 1);
    }

    public Task<bool> TryReplaceAttempt(string owner, ExamAttempt attempt, int expectedVersion, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        using var db = Open();
        return Task.FromResult(Replace(db, null, owner, attempt, expectedVersion));
    }

    public Task<bool> TryCommitChange(string owner, ExamAttempt attempt, int expectedVersion, string changeId, string digest, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        using var db = Open();
        using var tx = db.BeginTransaction();
        if (!Replace(db, tx, owner, attempt, expectedVersion)) return Task.FromResult(false);
        var count = Execute(db, tx, "INSERT INTO attempt_changes VALUES($owner,$id,$change,$digest) ON CONFLICT(owner,attempt_id,change_id) DO NOTHING",
            ("owner", owner), ("id", attempt.Id), ("change", changeId), ("digest", digest));
        if (count != 1) return Task.FromResult(false);
        tx.Commit();
        return Task.FromResult(true);
    }

    private static bool Replace(SqliteConnection db, SqliteTransaction? tx, string owner, ExamAttempt attempt, int version) =>
        Execute(db, tx, """
            UPDATE attempts SET version=$next,data_json=$data,updated_at=$updated
            WHERE owner=$owner AND attempt_id=$id AND version=$version
            """, ("next", attempt.Version), ("data", ExamJson.Serialize(attempt)), ("updated", Epoch(attempt.UpdatedAt)),
            ("owner", owner), ("id", attempt.Id), ("version", version)) == 1;

    private static SqliteCommand Command(SqliteConnection db, SqliteTransaction? tx, string sql, params (string Name, object? Value)[] parameters)
    {
        var command = db.CreateCommand();
        command.Transaction = tx;
        command.CommandText = sql;
        foreach (var (name, value) in parameters) command.Parameters.AddWithValue("$" + name, value ?? DBNull.Value);
        return command;
    }

    private static int Execute(SqliteConnection db, SqliteTransaction? tx, string sql, params (string, object?)[] parameters)
    {
        using var command = Command(db, tx, sql, parameters);
        return command.ExecuteNonQuery();
    }

    private static object? Scalar(SqliteConnection db, SqliteTransaction? tx, string sql, params (string, object?)[] parameters)
    {
        using var command = Command(db, tx, sql, parameters);
        return command.ExecuteScalar();
    }

    private static string?[]? Row(SqliteConnection db, SqliteTransaction? tx, string sql, params (string, object?)[] parameters)
    {
        using var command = Command(db, tx, sql, parameters);
        using var reader = command.ExecuteReader();
        return reader.Read() ? Enumerable.Range(0, reader.FieldCount).Select(index => reader.IsDBNull(index) ? null : reader.GetString(index)).ToArray() : null;
    }

    private static List<string> Column(SqliteConnection db, string sql, params (string, object?)[] parameters)
    {
        using var command = Command(db, null, sql, parameters);
        using var reader = command.ExecuteReader();
        var result = new List<string>();
        while (reader.Read()) result.Add(reader.GetString(0));
        return result;
    }

    internal static string Uuid(string value) => Guid.TryParse(value, out var guid) ? guid.ToString() : throw new ExamException("INVALID_EXAM_UUID");
    internal static void ValidateOwner(string owner)
    {
        if (string.IsNullOrWhiteSpace(owner) || owner.Length > 256) throw new ExamException("UNAUTHORIZED", 401);
    }
    private static JsonObject Parse(string value) => JsonNode.Parse(value)!.AsObject();
    private static double Epoch(string value) => DateTimeOffset.Parse(value, CultureInfo.InvariantCulture).ToUnixTimeMilliseconds() / 1000d;
    private static double Now() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() / 1000d;
}

/// <summary>A committed revision of the local store: exam, revision, package directory and creation time.</summary>
public sealed record StoredRevision(string ExamId, string Revision, string PackagePath, DateTimeOffset CreatedAt);
