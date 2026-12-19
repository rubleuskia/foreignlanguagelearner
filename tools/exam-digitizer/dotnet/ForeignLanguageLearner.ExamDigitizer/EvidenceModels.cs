using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.ExamDigitizer;

/// <summary><c>manifest.json</c> of the downloaded source archive (an external download tool writes it).</summary>
internal sealed record SourceArchive([property: JsonPropertyName("entries"), JsonRequired] IReadOnlyList<ArchiveEntry> Entries);

/// <summary>One downloaded file of the source archive. The batch index embeds entries verbatim, so the original JSON is kept
/// in <see cref="Raw"/> and written back unchanged; the typed fields are what the digitizer reads.</summary>
[JsonConverter(typeof(ArchiveEntryConverter))]
internal sealed record ArchiveEntry
{
    [JsonPropertyName("year"), JsonConverter(typeof(ScalarTextConverter))] public string? Year { get; init; }
    [JsonPropertyName("session"), JsonConverter(typeof(ScalarTextConverter))] public string? Session { get; init; }
    [JsonPropertyName("level"), JsonConverter(typeof(ScalarTextConverter))] public string? Level { get; init; }
    [JsonPropertyName("kind"), JsonConverter(typeof(ScalarTextConverter))] public string? Kind { get; init; }
    [JsonPropertyName("path")] public string? Path { get; init; }
    [JsonPropertyName("url")] public string? Url { get; init; }
    [JsonPropertyName("sha256")] public string? Sha256 { get; init; }
    [JsonPropertyName("bytes")] public long? Bytes { get; init; }

    /// <summary>The entry exactly as the download manifest stores it (an external format the digitizer does not own).</summary>
    [JsonIgnore] public JsonElement Raw { get; init; }

    public static string Required(string? value, string field) => value ?? throw new InvalidDataException($"Missing evidence field {field}");
}

internal sealed class ArchiveEntryConverter : JsonConverter<ArchiveEntry>
{
    private static readonly JsonSerializerOptions Fields = new();

    public override ArchiveEntry Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        var raw = JsonElement.ParseValue(ref reader);
        if (raw.ValueKind != JsonValueKind.Object) throw new JsonException("Expected an archive entry object");
        return raw.Deserialize<ArchiveFields>(Fields)!.ToEntry(raw);
    }

    public override void Write(Utf8JsonWriter writer, ArchiveEntry value, JsonSerializerOptions options) => value.Raw.WriteTo(writer);

    // Same members as ArchiveEntry without its converter, so the typed fields can be read from the raw element.
    private sealed record ArchiveFields
    {
        [JsonPropertyName("year"), JsonConverter(typeof(ScalarTextConverter))] public string? Year { get; init; }
        [JsonPropertyName("session"), JsonConverter(typeof(ScalarTextConverter))] public string? Session { get; init; }
        [JsonPropertyName("level"), JsonConverter(typeof(ScalarTextConverter))] public string? Level { get; init; }
        [JsonPropertyName("kind"), JsonConverter(typeof(ScalarTextConverter))] public string? Kind { get; init; }
        [JsonPropertyName("path")] public string? Path { get; init; }
        [JsonPropertyName("url")] public string? Url { get; init; }
        [JsonPropertyName("sha256")] public string? Sha256 { get; init; }
        [JsonPropertyName("bytes")] public long? Bytes { get; init; }

        public ArchiveEntry ToEntry(JsonElement raw) => new()
        {
            Year = Year, Session = Session, Level = Level, Kind = Kind, Path = Path, Url = Url, Sha256 = Sha256, Bytes = Bytes, Raw = raw.Clone(),
        };
    }
}

/// <summary>Which exam session to digitize: the archive's year, session and level.</summary>
[JsonConverter(typeof(SourceSelectionConverter))]
internal sealed record SourceSelection(string? Year, string? Session, string? Level)
{
    private static readonly JsonSerializerOptions Printed = new() { WriteIndented = true };

    /// <summary>The selection as a profile wrote it, for error messages that quote it.</summary>
    public JsonElement? Raw { get; init; }

    public bool Matches(ArchiveEntry entry) => entry.Year == Field(Year, "year") && entry.Session == Field(Session, "session") &&
        entry.Level == Field(Level, "level");

    private static string Field(string? value, string key) => value ?? throw new InvalidDataException($"Missing manifest field {key}");

    public override string ToString() => Raw is { } raw
        ? JsonNode.Parse(raw.GetRawText())!.ToString()
        : JsonSerializer.Serialize(new SelectionFields(Year, Session, Level), Printed);

    internal sealed record SelectionFields(
        [property: JsonPropertyName("year"), JsonConverter(typeof(ScalarTextConverter))] string? Year,
        [property: JsonPropertyName("session"), JsonConverter(typeof(ScalarTextConverter))] string? Session,
        [property: JsonPropertyName("level"), JsonConverter(typeof(ScalarTextConverter))] string? Level);
}

/// <summary>Reads a selection keeping the profile's own text, and writes its three fields.</summary>
internal sealed class SourceSelectionConverter : JsonConverter<SourceSelection>
{
    public override SourceSelection Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        var raw = JsonElement.ParseValue(ref reader);
        var fields = raw.Deserialize<SourceSelection.SelectionFields>(options)!;
        return new SourceSelection(fields.Year, fields.Session, fields.Level) { Raw = raw };
    }

    public override void Write(Utf8JsonWriter writer, SourceSelection value, JsonSerializerOptions options) =>
        JsonSerializer.Serialize(writer, new SourceSelection.SelectionFields(value.Year, value.Session, value.Level), options);
}

/// <summary>Identifies an original source, or one page of it. Source bindings carry <c>url</c> and <c>sha256</c>; page references
/// carry <c>page</c>.</summary>
[JsonUnmappedMemberHandling(JsonUnmappedMemberHandling.Disallow)]
internal sealed record SourceRef
{
    [JsonPropertyName("source_id"), JsonRequired] public required string SourceId { get; init; }

    [JsonPropertyName("url"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Url { get; init; }
    [JsonPropertyName("sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Sha256 { get; init; }
    [JsonPropertyName("page"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Page { get; init; }

    public static SourceRef Binding(string id, string? url, string? sha256) => new() { SourceId = id, Url = url, Sha256 = sha256 };
    public static SourceRef PageOf(string id, int page) => new() { SourceId = id, Page = page };
}

/// <summary><c>batch-index.json</c> written by <c>evidence-init</c>; the audio batch reads the same file as <see cref="BatchIndex"/>.</summary>
internal sealed record EvidenceIndex
{
    [JsonPropertyName("schema_version")] public string SchemaVersion { get; init; } = "1.0";
    [JsonPropertyName("created_at")] public required string CreatedAt { get; init; }
    [JsonPropertyName("sources_root")] public required string SourcesRoot { get; init; }
    [JsonPropertyName("source_manifest_sha256")] public required string SourceManifestSha256 { get; init; }
    [JsonPropertyName("jobs")] public required IReadOnlyList<EvidenceJob> Jobs { get; init; }
}

internal sealed record EvidenceJob
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("directory")] public required string Directory { get; init; }

    /// <summary>Archive entries by role (<c>paper</c>, <c>keys</c>, <c>audio</c>) in archive order.</summary>
    [JsonPropertyName("sources")] public required IReadOnlyDictionary<string, ArchiveEntry> Sources { get; init; }

    [JsonPropertyName("existing_package")] public string? ExistingPackage { get; init; }
    [JsonPropertyName("selection")] public required SourceSelection Selection { get; init; }

    /// <summary>Source bindings ordered by role.</summary>
    public IReadOnlyList<SourceRef> Binding() => Sources.OrderBy(item => item.Key, StringComparer.Ordinal)
        .Select(item => SourceRef.Binding(item.Key, item.Value.Url ?? throw new InvalidDataException("Missing source url"),
            item.Value.Sha256 ?? throw new InvalidDataException("Missing source sha256"))).ToArray();
}

/// <summary>The identity fields of a generated or reviewed <c>exam.json</c> (the full package schema is owned by
/// <c>ForeignLanguageLearner.Exams.Packages</c>).</summary>
internal sealed record ExamIdentity
{
    [JsonPropertyName("id")] public string? Id { get; init; }
    [JsonPropertyName("revision"), JsonConverter(typeof(ScalarTextConverter))] public string? Revision { get; init; }
    [JsonPropertyName("sources")] public IReadOnlyList<ExamSourceIdentity>? Sources { get; init; }
}

internal sealed record ExamSourceIdentity(
    [property: JsonPropertyName("id"), JsonConverter(typeof(ScalarTextConverter))] string? Id,
    [property: JsonPropertyName("sha256"), JsonConverter(typeof(ScalarTextConverter))] string? Sha256);

/// <summary><c>evidence-run-status.json</c>.</summary>
internal sealed record EvidenceRunStatus(
    [property: JsonPropertyName("state")] string State,
    [property: JsonPropertyName("pid")] int Pid,
    [property: JsonPropertyName("started_at")] string StartedAt,
    [property: JsonPropertyName("updated_at")] string UpdatedAt,
    [property: JsonPropertyName("job_count")] int JobCount,
    [property: JsonPropertyName("completed")] int Completed,
    [property: JsonPropertyName("failed")] int Failed,
    [property: JsonPropertyName("existing_packages")] int ExistingPackages,
    [property: JsonPropertyName("source_manifest_sha256")] string SourceManifestSha256)
{
    [JsonPropertyName("reviewed_imports_produced")] public int ReviewedImportsProduced => 0;
}

/// <summary><c>evidence-status.json</c> of one batch job; fields appear as the job progresses.</summary>
internal sealed record EvidenceJobStatus
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("selection")] public required SourceSelection Selection { get; init; }
    [JsonPropertyName("source_refs")] public required IReadOnlyList<SourceRef> SourceRefs { get; init; }
    [JsonPropertyName("reviewed_import")] public bool ReviewedImport => false;

    [JsonPropertyName("state"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? State { get; init; }
    [JsonPropertyName("started_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? StartedAt { get; init; }
    [JsonPropertyName("pid"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Pid { get; init; }
    [JsonPropertyName("cached"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? Cached { get; init; }
    /// <summary>Copied from the evidence manifest once evidence is ready (null when the manifest lacks it); absent otherwise.</summary>
    [JsonPropertyName("page_count"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] public Field<int?> PageCount { get; init; }
    [JsonPropertyName("rendered"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] public Field<bool?> Rendered { get; init; }
    [JsonPropertyName("error"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Error { get; init; }
    [JsonPropertyName("finished_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? FinishedAt { get; init; }
}

/// <summary>One stdout line per finished evidence job.</summary>
internal sealed record EvidenceProgressLine(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("state")] string? State,
    [property: JsonPropertyName("page_count")] int? PageCount,
    [property: JsonPropertyName("cached")] bool? Cached,
    [property: JsonPropertyName("error")] string? Error);

/// <summary><c>evidence-status</c> output. Run, curation and per-job status files are embedded verbatim: they are reported as
/// found on disk, including files written by other tool versions or by curators.</summary>
internal sealed record EvidenceBatchStatus
{
    [JsonPropertyName("schema_version")] public string SchemaVersion => "1.0";
    [JsonPropertyName("job_count")] public required int JobCount { get; init; }
    [JsonPropertyName("runs")] public required IReadOnlyDictionary<string, JsonElement> Runs { get; init; }
    [JsonPropertyName("curation")] public JsonElement? Curation { get; init; }
    [JsonPropertyName("jobs")] public required IReadOnlyList<EvidenceBatchRow> Jobs { get; init; }
}

internal sealed record EvidenceBatchRow
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("selection")] public required SourceSelection Selection { get; init; }
    [JsonPropertyName("existing_package")] public string? ExistingPackage { get; init; }
    [JsonPropertyName("evidence"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public JsonElement? Evidence { get; init; }
    [JsonPropertyName("audio"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public JsonElement? Audio { get; init; }
}

/// <summary>The binding field of a curator's <c>curation-index.json</c>.</summary>
internal sealed record CurationIdentity([property: JsonPropertyName("source_manifest_sha256")] string? SourceManifestSha256);

/// <summary><c>evidence/structure-draft.json</c>.</summary>
internal sealed record StructureDraft
{
    [JsonPropertyName("status")] public string Status => "requires_structure_review";
    [JsonPropertyName("reviewed_import")] public bool ReviewedImport => false;
    [JsonPropertyName("note")] public string Note => "Heading candidates and complete page text; no inferred questions or keys.";
    [JsonPropertyName("selection")] public required SourceSelection Selection { get; init; }
    [JsonPropertyName("source_refs")] public required IReadOnlyList<SourceRef> SourceRefs { get; init; }
    [JsonPropertyName("pages")] public required IReadOnlyList<HeadingCandidate> Pages { get; init; }
}

internal sealed record HeadingCandidate(
    [property: JsonPropertyName("source_id")] string SourceId,
    [property: JsonPropertyName("page")] int Page,
    [property: JsonPropertyName("headings")] IReadOnlyList<string> Headings,
    [property: JsonPropertyName("source_refs")] IReadOnlyList<SourceRef> SourceRefs);

/// <summary><c>evidence/artifact-manifest.json</c> of a batch job.</summary>
internal sealed record EvidenceManifest
{
    [JsonPropertyName("schema_version")] public string SchemaVersion { get; init; } = "1.0";
    [JsonPropertyName("selection")] public required SourceSelection Selection { get; init; }
    [JsonPropertyName("source_refs")] public required IReadOnlyList<SourceRef> SourceRefs { get; init; }
    [JsonPropertyName("reviewed_import")] public bool ReviewedImport { get; init; }
    [JsonPropertyName("rendered")] public bool? Rendered { get; init; }
    [JsonPropertyName("page_count")] public int? PageCount { get; init; }
    [JsonPropertyName("artifacts")] public required IReadOnlyList<ArtifactRecord> Artifacts { get; init; }
}

/// <summary>One file listed in an artifact manifest.</summary>
internal sealed record ArtifactRecord
{
    [JsonPropertyName("path"), JsonRequired] public required string Path { get; init; }
    [JsonPropertyName("bytes"), JsonRequired] public required long Bytes { get; init; }
    [JsonPropertyName("sha256"), JsonRequired] public required string Sha256 { get; init; }
    [JsonPropertyName("source_refs"), JsonRequired] public required IReadOnlyList<SourceRef> SourceRefs { get; init; }
}

/// <summary>One PDF source as extracted into <c>evidence/extracted.json</c>.</summary>
internal sealed record PdfDocument(
    [property: JsonPropertyName("source_id")] string SourceId,
    [property: JsonPropertyName("url")] string Url,
    [property: JsonPropertyName("sha256")] string Sha256,
    [property: JsonPropertyName("pages")] IReadOnlyList<PdfPage> Pages);

internal sealed record PdfPage(
    [property: JsonPropertyName("page")] int Page,
    [property: JsonPropertyName("width_pt")] double WidthPt,
    [property: JsonPropertyName("height_pt")] double HeightPt,
    [property: JsonPropertyName("text")] string Text,
    [property: JsonPropertyName("source_refs")] IReadOnlyList<SourceRef> SourceRefs);

internal sealed record ExtractedEvidence(
    [property: JsonPropertyName("generator")] string Generator,
    [property: JsonPropertyName("source_archive")] string SourceArchive,
    [property: JsonPropertyName("documents")] IReadOnlyList<PdfDocument> Documents);

/// <summary><c>evidence/page-index.json</c>: rendered page images.</summary>
internal sealed record PageIndex(
    [property: JsonPropertyName("source_archive")] string SourceArchive,
    [property: JsonPropertyName("pages")] IReadOnlyList<PageImage> Pages);

internal sealed record PageImage(
    [property: JsonPropertyName("path"), JsonRequired] string Path,
    [property: JsonPropertyName("sha256"), JsonRequired] string Sha256,
    [property: JsonPropertyName("source_refs"), JsonRequired] IReadOnlyList<SourceRef> SourceRefs);

/// <summary><c>extract</c> output.</summary>
internal sealed record ExtractionSummary([property: JsonPropertyName("documents")] int Documents, [property: JsonPropertyName("pages")] int Pages);

/// <summary>The source selection of a reviewed exam profile.</summary>
internal sealed record ProfileSelection([property: JsonPropertyName("source_selection")] SourceSelection? SourceSelection);
