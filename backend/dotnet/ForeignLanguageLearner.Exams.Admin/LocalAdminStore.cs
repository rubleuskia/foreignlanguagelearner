using System.Globalization;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams.Authoring;
using Microsoft.Data.Sqlite;

namespace ForeignLanguageLearner.Exams.Admin;

/// <summary>Admin records (decision 9) in the local site database next to the exam tables.</summary>
public sealed class LocalAdminStore : IExamAdminStore
{
    private readonly string connectionString;
    private const string Schema = """
CREATE TABLE IF NOT EXISTS admin_pins(exam_id TEXT PRIMARY KEY, revision TEXT NOT NULL, pinned_by TEXT NOT NULL, pinned_at TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS admin_notes(note_id TEXT PRIMARY KEY, exam_id TEXT NOT NULL, updated_at TEXT NOT NULL, data_json TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS admin_notes_exam ON admin_notes(exam_id);
CREATE TABLE IF NOT EXISTS admin_drafts(draft_id TEXT PRIMARY KEY, exam_id TEXT NOT NULL, version INTEGER NOT NULL, meta_json TEXT NOT NULL, content_json TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS admin_drafts_exam ON admin_drafts(exam_id);
CREATE TABLE IF NOT EXISTS admin_retired_ids(exam_id TEXT NOT NULL, id TEXT NOT NULL, PRIMARY KEY(exam_id,id));
CREATE TABLE IF NOT EXISTS admin_variants(exam_id TEXT NOT NULL, variant TEXT NOT NULL, revision TEXT NOT NULL, based_on TEXT NOT NULL, published_at TEXT NOT NULL,
 PRIMARY KEY(exam_id,variant), UNIQUE(exam_id,revision));
CREATE TABLE IF NOT EXISTS admin_audit(entry_id TEXT PRIMARY KEY, exam_id TEXT NOT NULL, at TEXT NOT NULL, data_json TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS admin_audit_exam ON admin_audit(exam_id,at);
""";

    public LocalAdminStore(string storageRoot)
    {
        var root = Packages.PackageFiles.RealPath(storageRoot);
        Directory.CreateDirectory(root);
        connectionString = new SqliteConnectionStringBuilder { DataSource = Path.Combine(root, "exams.sqlite3"), DefaultTimeout = 30 }.ToString();
        using var db = Open();
        Execute(db, null, "PRAGMA journal_mode=WAL");
        Execute(db, null, Schema);
    }

    public Task<IReadOnlyDictionary<string, CanonicalPin>> Pins(CancellationToken ct)
    {
        using var db = Open();
        var result = new Dictionary<string, CanonicalPin>(StringComparer.Ordinal);
        foreach (var row in Rows(db, "SELECT exam_id,revision,pinned_by,pinned_at FROM admin_pins"))
            result[row[0]] = new CanonicalPin(row[0], row[1], row[2], DateTimeOffset.Parse(row[3], CultureInfo.InvariantCulture));
        return Task.FromResult<IReadOnlyDictionary<string, CanonicalPin>>(result);
    }

    public Task SetPin(CanonicalPin pin, CancellationToken ct)
    {
        using var db = Open();
        Execute(db, null, "INSERT INTO admin_pins VALUES($exam,$revision,$by,$at) ON CONFLICT(exam_id) DO UPDATE SET revision=excluded.revision,pinned_by=excluded.pinned_by,pinned_at=excluded.pinned_at",
            ("exam", pin.ExamId), ("revision", pin.Revision), ("by", pin.PinnedBy), ("at", pin.PinnedAt.ToString("O", CultureInfo.InvariantCulture)));
        return Task.CompletedTask;
    }

    public Task<bool> RemovePin(string examId, CancellationToken ct)
    {
        using var db = Open();
        return Task.FromResult(Execute(db, null, "DELETE FROM admin_pins WHERE exam_id=$exam", ("exam", examId)) == 1);
    }

    public Task<IReadOnlyList<JsonObject>> Notes(string? examId, CancellationToken ct)
    {
        using var db = Open();
        var rows = examId is null ? Rows(db, "SELECT data_json FROM admin_notes") : Rows(db, "SELECT data_json FROM admin_notes WHERE exam_id=$exam", ("exam", examId));
        return Task.FromResult<IReadOnlyList<JsonObject>>(rows.Select(row => Parse(row[0])).ToArray());
    }

    public Task<bool> TryCreateNote(JsonObject note, CancellationToken ct)
    {
        using var db = Open();
        return Task.FromResult(Execute(db, null, "INSERT INTO admin_notes VALUES($id,$exam,$updated,$data) ON CONFLICT(note_id) DO NOTHING",
            ("id", Text(note, "id")), ("exam", Text(note, "exam_id")), ("updated", Text(note, "updated_at")), ("data", note.ToJsonString())) == 1);
    }

    public Task<bool> TryReplaceNote(JsonObject note, string expectedUpdatedAt, CancellationToken ct)
    {
        using var db = Open();
        return Task.FromResult(Execute(db, null, "UPDATE admin_notes SET updated_at=$updated,data_json=$data WHERE note_id=$id AND exam_id=$exam AND updated_at=$expected",
            ("id", Text(note, "id")), ("exam", Text(note, "exam_id")), ("updated", Text(note, "updated_at")), ("data", note.ToJsonString()), ("expected", expectedUpdatedAt)) == 1);
    }

    public Task<IReadOnlyList<JsonObject>> Drafts(string? examId, CancellationToken ct)
    {
        using var db = Open();
        var rows = examId is null ? Rows(db, "SELECT meta_json FROM admin_drafts") : Rows(db, "SELECT meta_json FROM admin_drafts WHERE exam_id=$exam", ("exam", examId));
        return Task.FromResult<IReadOnlyList<JsonObject>>(rows.Select(row => Parse(row[0])).ToArray());
    }

    public Task<JsonObject?> Draft(string examId, string draftId, CancellationToken ct)
    {
        using var db = Open();
        var row = Rows(db, "SELECT meta_json,content_json FROM admin_drafts WHERE exam_id=$exam AND draft_id=$id", ("exam", examId), ("id", draftId)).FirstOrDefault();
        if (row is null) return Task.FromResult<JsonObject?>(null);
        var draft = Parse(row[0]);
        draft["content"] = JsonNode.Parse(row[1]);
        return Task.FromResult<JsonObject?>(draft);
    }

    public Task<bool> TryCreateDraft(JsonObject draft, CancellationToken ct)
    {
        var (meta, content) = Split(draft);
        using var db = Open();
        return Task.FromResult(Execute(db, null, "INSERT INTO admin_drafts VALUES($id,$exam,$version,$meta,$content) ON CONFLICT(draft_id) DO NOTHING",
            ("id", Text(draft, "id")), ("exam", Text(draft, "exam_id")), ("version", draft["version"]!.GetValue<int>()), ("meta", meta), ("content", content)) == 1);
    }

    public Task<bool> TryReplaceDraft(JsonObject draft, int expectedVersion, CancellationToken ct)
    {
        var (meta, content) = Split(draft);
        using var db = Open();
        var sql = content is null
            ? "UPDATE admin_drafts SET version=$version,meta_json=$meta WHERE draft_id=$id AND exam_id=$exam AND version=$expected"
            : "UPDATE admin_drafts SET version=$version,meta_json=$meta,content_json=$content WHERE draft_id=$id AND exam_id=$exam AND version=$expected";
        return Task.FromResult(Execute(db, null, sql, ("id", Text(draft, "id")), ("exam", Text(draft, "exam_id")),
            ("version", draft["version"]!.GetValue<int>()), ("meta", meta), ("content", content), ("expected", expectedVersion)) == 1);
    }

    public Task<ISet<string>> RetiredIds(string examId, CancellationToken ct)
    {
        using var db = Open();
        return Task.FromResult<ISet<string>>(Rows(db, "SELECT id FROM admin_retired_ids WHERE exam_id=$exam", ("exam", examId)).Select(row => row[0]).ToHashSet(StringComparer.Ordinal));
    }

    public Task RetireIds(string examId, IReadOnlyCollection<string> ids, CancellationToken ct)
    {
        using var db = Open();
        using var tx = db.BeginTransaction();
        foreach (var id in ids) Execute(db, tx, "INSERT INTO admin_retired_ids VALUES($exam,$id) ON CONFLICT DO NOTHING", ("exam", examId), ("id", id));
        tx.Commit();
        return Task.CompletedTask;
    }

    public Task<IReadOnlyList<AdminVariantRecord>> AdminVariants(CancellationToken ct)
    {
        using var db = Open();
        return Task.FromResult<IReadOnlyList<AdminVariantRecord>>(Rows(db, "SELECT exam_id,variant,revision,based_on,published_at FROM admin_variants")
            .Select(row => new AdminVariantRecord(row[0], row[1], row[2], row[3], DateTimeOffset.Parse(row[4], CultureInfo.InvariantCulture))).ToArray());
    }

    public Task<bool> TryAddAdminVariant(AdminVariantRecord record, CancellationToken ct)
    {
        using var db = Open();
        return Task.FromResult(Execute(db, null, "INSERT INTO admin_variants VALUES($exam,$variant,$revision,$base,$at) ON CONFLICT DO NOTHING",
            ("exam", record.ExamId), ("variant", record.Variant), ("revision", record.Revision), ("base", record.BasedOn),
            ("at", record.PublishedAt.ToString("O", CultureInfo.InvariantCulture))) == 1);
    }

    public Task Audit(JsonObject entry, CancellationToken ct)
    {
        using var db = Open();
        Execute(db, null, "INSERT INTO admin_audit VALUES($id,$exam,$at,$data)",
            ("id", Text(entry, "id")), ("exam", Text(entry, "exam_id")), ("at", Text(entry, "at")), ("data", entry.ToJsonString()));
        return Task.CompletedTask;
    }

    public Task<IReadOnlyList<JsonObject>> AuditLog(string examId, CancellationToken ct)
    {
        using var db = Open();
        return Task.FromResult<IReadOnlyList<JsonObject>>(Rows(db, "SELECT data_json FROM admin_audit WHERE exam_id=$exam ORDER BY at DESC LIMIT 1000", ("exam", examId))
            .Select(row => Parse(row[0])).ToArray());
    }

    private static (string Meta, string? Content) Split(JsonObject draft)
    {
        var meta = draft.DeepClone().AsObject();
        var content = meta["content"]?.ToJsonString();
        meta.Remove("content");
        return (meta.ToJsonString(), content);
    }

    private SqliteConnection Open()
    {
        var db = new SqliteConnection(connectionString);
        db.Open();
        Execute(db, null, "PRAGMA synchronous=FULL");
        return db;
    }

    private static int Execute(SqliteConnection db, SqliteTransaction? tx, string sql, params (string Name, object? Value)[] parameters)
    {
        using var command = Command(db, tx, sql, parameters);
        return command.ExecuteNonQuery();
    }

    private static List<string[]> Rows(SqliteConnection db, string sql, params (string Name, object? Value)[] parameters)
    {
        using var command = Command(db, null, sql, parameters);
        using var reader = command.ExecuteReader();
        var rows = new List<string[]>();
        while (reader.Read()) rows.Add(Enumerable.Range(0, reader.FieldCount).Select(index => reader.GetString(index)).ToArray());
        return rows;
    }

    private static SqliteCommand Command(SqliteConnection db, SqliteTransaction? tx, string sql, (string Name, object? Value)[] parameters)
    {
        var command = db.CreateCommand();
        command.Transaction = tx;
        command.CommandText = sql;
        foreach (var (name, value) in parameters) command.Parameters.AddWithValue("$" + name, value ?? DBNull.Value);
        return command;
    }

    private static JsonObject Parse(string json) => JsonNode.Parse(json)!.AsObject();
    private static string Text(JsonObject row, string field) => row[field]?.ToString() ?? throw new InvalidDataException($"Missing {field}");
}
