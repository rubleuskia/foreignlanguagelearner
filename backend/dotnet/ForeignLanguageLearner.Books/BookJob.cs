using System.Text.Json;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Alignment;

namespace ForeignLanguageLearner.Books;

/// <summary>Lifecycle state of a book job (<c>status</c> attribute, history entry and public field).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<BookJobStatus>))]
internal enum BookJobStatus
{
    [JsonStringEnumMemberName("awaiting_upload")] AwaitingUpload,
    [JsonStringEnumMemberName("uploaded")] Uploaded,
    [JsonStringEnumMemberName("queued")] Queued,
    [JsonStringEnumMemberName("downloading")] Downloading,
    [JsonStringEnumMemberName("preparing")] Preparing,
    [JsonStringEnumMemberName("aligning")] Aligning,
    [JsonStringEnumMemberName("validating")] Validating,
    [JsonStringEnumMemberName("publishing")] Publishing,
    [JsonStringEnumMemberName("succeeded")] Succeeded,
    [JsonStringEnumMemberName("succeeded_with_review")] SucceededWithReview,
    [JsonStringEnumMemberName("failed")] Failed,
}

/// <summary>What a book job produces (<c>kind</c> attribute and queue field). Uploads are stored without <c>kind</c>.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<BookJobKind>))]
internal enum BookJobKind
{
    [JsonStringEnumMemberName("upload")] Upload,
    [JsonStringEnumMemberName("catalog_import")] CatalogImport,
    [JsonStringEnumMemberName("catalog_refresh")] CatalogRefresh,
}

/// <summary>Partition of the <c>Recovery</c> index (<c>dispatch_state</c>); jobs that need no compute are not in the index.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<DispatchState>))]
internal enum DispatchState
{
    [JsonStringEnumMemberName("active")] Active,
}

internal static class BookJobStatuses
{
    public static bool IsTerminal(this BookJobStatus status) =>
        status is BookJobStatus.Succeeded or BookJobStatus.SucceededWithReview or BookJobStatus.Failed;

    public static bool IsSuccess(this BookJobStatus status) => status is BookJobStatus.Succeeded or BookJobStatus.SucceededWithReview;

    /// <summary>States in which the job is owed compute and stays in the <c>Recovery</c> index.</summary>
    public static bool IsDispatched(this BookJobStatus status) => status is BookJobStatus.Queued or BookJobStatus.Downloading or
        BookJobStatus.Preparing or BookJobStatus.Aligning or BookJobStatus.Validating or BookJobStatus.Publishing;
}

/// <summary>
/// Book job record, <c>owner=system</c> or <c>owner=user-{person}</c>, <c>job_id={64 hex}</c> (see <see cref="BookRepository"/>). Fields set at creation are
/// non-nullable; the others appear with the upload (<c>title</c>..<c>fingerprint</c>), the catalog admission (<c>kind</c>..<c>pipeline</c>),
/// dispatch, leasing and completion.
/// </summary>
internal sealed record BookJob
{
    [JsonPropertyName("owner"), JsonRequired] public required string Owner { get; init; }
    [JsonPropertyName("job_id"), JsonRequired] public required string JobId { get; init; }
    [JsonPropertyName("status"), JsonRequired] public required BookJobStatus Status { get; init; }
    [JsonPropertyName("progress"), JsonRequired] public required int Progress { get; init; }
    [JsonPropertyName("revision"), JsonRequired] public required long Revision { get; init; }
    [JsonPropertyName("created_at"), JsonRequired] public required long CreatedAt { get; init; }
    [JsonPropertyName("updated_at"), JsonRequired] public required long UpdatedAt { get; init; }
    [JsonPropertyName("attempts"), JsonRequired] public required int Attempts { get; init; }
    /// <summary>Status changes, oldest first, at most 100.</summary>
    [JsonPropertyName("history"), JsonRequired] public required IReadOnlyList<BookJobEvent> History { get; init; }

    // Upload (POST /v1/book-alignments).
    [JsonPropertyName("title")] public string? Title { get; init; }
    [JsonPropertyName("language")] public string? Language { get; init; }
    [JsonPropertyName("size_bytes")] public long? SizeBytes { get; init; }
    [JsonPropertyName("sha256")] public string? Sha256 { get; init; }
    [JsonPropertyName("fingerprint")] public string? Fingerprint { get; init; }
    [JsonPropertyName("input_version")] public string? InputVersion { get; init; }
    /// <summary>The app's UUID of the book (the idempotency key), which the app repeats when it imports the result.</summary>
    [JsonPropertyName("personal_book_id")] public string? PersonalBookId { get; init; }
    /// <summary>Own files the worker recognized as a prepared catalog book (<see cref="CatalogRecognition"/>): that book's id.</summary>
    [JsonPropertyName("recognized_book")] public string? RecognizedBook { get; init; }
    /// <summary>
    /// Own files of a person with Premium: the audio seconds left in the person's month when the job was queued. The worker fails a
    /// longer book with <c>ALIGNMENT_HOURS_LIMIT</c> as soon as it has decoded the audio, before the long stage.
    /// </summary>
    [JsonPropertyName("audio_seconds_limit")] public long? AudioSecondsLimit { get; init; }

    // Catalog admission.
    [JsonPropertyName("kind")] public BookJobKind? Kind { get; init; }
    [JsonPropertyName("catalog_id")] public string? CatalogId { get; init; }
    [JsonPropertyName("source_version")] public string? SourceVersion { get; init; }
    /// <summary>Snapshot of the catalog record the import was admitted from.</summary>
    [JsonPropertyName("source_book")] public CatalogBook? SourceBook { get; init; }
    [JsonPropertyName("pipeline")] public string? Pipeline { get; init; }

    // Dispatch and lease.
    [JsonPropertyName("dispatch_state")] public DispatchState? DispatchState { get; init; }
    [JsonPropertyName("ready_at")] public long? ReadyAt { get; init; }
    [JsonPropertyName("lease_token")] public string? LeaseToken { get; init; }
    [JsonPropertyName("lease_until")] public long? LeaseUntil { get; init; }
    /// <summary>When the current lease was taken: the start of this attempt's processing, for estimates and controller progress.</summary>
    [JsonPropertyName("claimed_at")] public long? ClaimedAt { get; init; }

    // Completion.
    [JsonPropertyName("error_code")] public string? ErrorCode { get; init; }
    /// <summary>The published archive; an empty map after a catalog import restart.</summary>
    [JsonPropertyName("result")] public BookArtifact? Result { get; init; }
    [JsonPropertyName("requires_review")] public bool? RequiresReview { get; init; }
    /// <summary>Length of the aligned audio, as decoded by the worker; recorded when alignment starts, for estimates.</summary>
    [JsonPropertyName("audio_seconds")] public long? AudioSeconds { get; init; }
    [JsonPropertyName("catalog_count")] public int? CatalogCount { get; init; }

    [JsonIgnore] public BookJobKind EffectiveKind => Kind ?? BookJobKind.Upload;
    /// <summary>Whether the measured audio is longer than the Premium hours the job was queued with.</summary>
    [JsonIgnore] public bool OverAudioLimit => AudioSecondsLimit is { } left && AudioSeconds > left;

    /// <summary>The audio seconds the job uses of the Premium hours of the UTC month that starts at <paramref name="month"/>: those of
    /// a finished alignment queued in that month. Failed jobs use none.</summary>
    public long CountedSeconds(long month) =>
        Status.IsSuccess() && History.FirstOrDefault(entry => entry.Status == BookJobStatus.Queued)?.At >= month ? AudioSeconds ?? 0 : 0;

    /// <summary>
    /// The bytes the job holds of the person's cloud storage: the upload and the result. An upload counts from its declaration, before
    /// the file arrives, so several declarations cannot pass the limit together, and it counts until the job is deleted: the file of a
    /// job that failed or was never completed is still in storage.
    /// </summary>
    [JsonIgnore] public long StoredBytes => (SizeBytes ?? 0) + (Result?.Bytes ?? 0);
}

/// <summary>One person's alignments: created this UTC day, audio seconds finished this UTC month, whether one is running, and the
/// bytes of the uploads and results in storage.</summary>
internal sealed record AlignmentUsage(int CreatedToday, long MonthSeconds, bool Running, long StoredBytes);

internal sealed record BookJobEvent(
    [property: JsonPropertyName("status")] BookJobStatus Status,
    [property: JsonPropertyName("at")] long At);

/// <summary>A version-pinned book archive in S3 (<c>result</c> attribute and result response).</summary>
internal sealed record BookArtifact
{
    [JsonPropertyName("key")] public string? Key { get; init; }
    [JsonPropertyName("version_id")] public string? VersionId { get; init; }
    [JsonPropertyName("bytes")] public long? Bytes { get; init; }
    [JsonPropertyName("sha256")] public string? Sha256 { get; init; }
}

/// <summary>Fields a catalog admission adds to a new job.</summary>
internal sealed record CatalogAdmission
{
    public BookJobKind? Kind { get; init; }
    public string? Title { get; init; }
    public string? Language { get; init; }
    public string? CatalogId { get; init; }
    public string? SourceVersion { get; init; }
    public CatalogBook? SourceBook { get; init; }
    public string? Pipeline { get; init; }
}

/// <summary>
/// Book worker controller state, <c>owner=control</c>, <c>job_id=book-worker</c>, in the jobs table. An operator pause may create the
/// item with only <c>paused</c>, so every controller field is optional.
/// </summary>
internal sealed record CapacityControlRecord
{
    [JsonPropertyName("paused")] public bool? Paused { get; init; }
    [JsonPropertyName("idle_since")] public long? IdleSince { get; init; }
    [JsonPropertyName("idle_checks")] public int? IdleChecks { get; init; }
    [JsonPropertyName("starved_since")] public long? StarvedSince { get; init; }
    [JsonPropertyName("failed_launches")] public int? FailedLaunches { get; init; }
    [JsonPropertyName("revision")] public long? Revision { get; init; }
    [JsonPropertyName("target")] public int? Target { get; init; }
    [JsonPropertyName("reason")] public string? Reason { get; init; }
    [JsonPropertyName("decided_at")] public long? DecidedAt { get; init; }
}

#region Catalog

/// <summary>
/// Catalog book, table <c>generation</c>/<c>id</c>: one record per book of a published generation. Absent provider values are stored
/// as NULL attributes, and the API returns them as <c>null</c>.
/// </summary>
internal sealed record CatalogBook
{
    [JsonPropertyName("id"), JsonRequired] public required string Id { get; init; }
    [JsonPropertyName("title"), JsonRequired] public required string Title { get; init; }
    [JsonPropertyName("language"), JsonRequired] public required string Language { get; init; }
    [JsonPropertyName("author"), JsonRequired] public required string Author { get; init; }
    [JsonPropertyName("genres"), JsonRequired] public required IReadOnlyList<string> Genres { get; init; }
    [JsonPropertyName("shelves"), JsonRequired] public required IReadOnlyList<string> Shelves { get; init; }
    [JsonPropertyName("coverURL"), JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? CoverUrl { get; init; }
    [JsonPropertyName("duration"), JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? Duration { get; init; }
    [JsonPropertyName("chapterCount"), JsonRequired] public required int ChapterCount { get; init; }
    [JsonPropertyName("parentID"), JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? ParentId { get; init; }
    [JsonPropertyName("parentTitle"), JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? ParentTitle { get; init; }
    [JsonPropertyName("sourceURL"), JsonRequired] public required string SourceUrl { get; init; }
    [JsonPropertyName("excerpt"), JsonRequired] public required string Excerpt { get; init; }
    /// <summary>Canonical fingerprint of <see cref="Source"/>.</summary>
    [JsonPropertyName("sourceVersion"), JsonRequired] public required string SourceVersion { get; init; }
    [JsonPropertyName("source"), JsonRequired] public required CatalogSource Source { get; init; }

    /// <summary>Partition key: the generation the record belongs to. Not part of a freshly normalized book.</summary>
    [JsonPropertyName("generation"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Generation { get; init; }
}

/// <summary>Where the book's files come from; its canonical JSON is the book's <c>sourceVersion</c>.</summary>
internal sealed record CatalogSource
{
    [JsonPropertyName("slug")] public required string Slug { get; init; }
    [JsonPropertyName("text")] public required string Text { get; init; }
    [JsonPropertyName("textFormat")] public required string TextFormat { get; init; }
    [JsonPropertyName("tracks")] public required IReadOnlyList<CatalogTrack> Tracks { get; init; }
    [JsonPropertyName("validators")] public required IReadOnlyList<SourceValidator> Validators { get; init; }
}

/// <summary>One narrated chapter; also the <c>narration</c> entry of <c>provenance.json</c>.</summary>
internal sealed record CatalogTrack
{
    [JsonPropertyName("url")] public required string Url { get; init; }
    [JsonPropertyName("title"), JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? Title { get; init; }
    [JsonPropertyName("artist"), JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? Artist { get; init; }
    [JsonPropertyName("director"), JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? Director { get; init; }
}

/// <summary>HTTP validators of a source file seen at refresh time; a download must still match them.</summary>
internal sealed record SourceValidator
{
    [JsonPropertyName("url")] public required string Url { get; init; }
    [JsonPropertyName("etag")] public required string Etag { get; init; }
    [JsonPropertyName("modified")] public required string Modified { get; init; }
    [JsonPropertyName("bytes")] public required long Bytes { get; init; }
}

/// <summary>Pointer to the published generation, <c>generation=control</c>, <c>id=active</c>.</summary>
internal sealed record CatalogControl
{
    [JsonPropertyName("value")] public required string Value { get; init; }
    [JsonPropertyName("updated_at")] public required long UpdatedAt { get; init; }
    [JsonPropertyName("count")] public required int Count { get; init; }
}

#endregion

#region Wolne Lektury API

// Provider documents are read leniently: a value of an unexpected type reads as absent, so one odd field never fails a refresh;
// the fields the catalog cannot do without are checked where they are used.

/// <summary>Entry of <c>/api/audiobooks/</c>.</summary>
internal sealed record WlListingItem([property: JsonPropertyName("slug"), JsonConverter(typeof(LenientString))] string? Slug);

/// <summary><c>/api/books/{slug}/</c>: the fields the catalog reads.</summary>
internal sealed record WlBookDetail
{
    [JsonPropertyName("language"), JsonConverter(typeof(LenientString))] public string? Language { get; init; }
    [JsonPropertyName("preview"), JsonConverter(typeof(ProviderTruthy))] public bool Preview { get; init; }
    [JsonPropertyName("title"), JsonConverter(typeof(LenientString))] public string? Title { get; init; }
    [JsonPropertyName("url"), JsonConverter(typeof(LenientString))] public string? Url { get; init; }
    [JsonPropertyName("txt"), JsonConverter(typeof(LenientString))] public string? Txt { get; init; }
    [JsonPropertyName("epub"), JsonConverter(typeof(LenientString))] public string? Epub { get; init; }
    [JsonPropertyName("cover"), JsonConverter(typeof(LenientString))] public string? Cover { get; init; }
    [JsonPropertyName("simple_cover"), JsonConverter(typeof(LenientString))] public string? SimpleCover { get; init; }
    [JsonPropertyName("fragment_data"), JsonConverter(typeof(LenientObject<WlFragment>))] public WlFragment? FragmentData { get; init; }
    [JsonPropertyName("parent"), JsonConverter(typeof(LenientObject<WlParent>))] public WlParent? Parent { get; init; }
    [JsonPropertyName("authors"), JsonConverter(typeof(LenientList<WlName>))] public IReadOnlyList<WlName?>? Authors { get; init; }
    [JsonPropertyName("genres"), JsonConverter(typeof(LenientList<WlName>))] public IReadOnlyList<WlName?>? Genres { get; init; }
    [JsonPropertyName("media"), JsonConverter(typeof(LenientList<WlMedia>))] public IReadOnlyList<WlMedia?>? Media { get; init; }

    /// <summary><c>audio_length</c>; absent and <c>null</c> are different (absent becomes an empty duration).</summary>
    [JsonPropertyName("audio_length"), JsonConverter(typeof(LenientString))]
    public string? AudioLength
    {
        get;
        init
        {
            field = value;
            HasAudioLength = true;
        }
    }

    [JsonIgnore] public bool HasAudioLength { get; private init; }
}

internal sealed record WlFragment([property: JsonPropertyName("html"), JsonConverter(typeof(LenientString))] string? Html);

internal sealed record WlName([property: JsonPropertyName("name"), JsonConverter(typeof(LenientString))] string? Name);

internal sealed record WlParent
{
    [JsonPropertyName("slug"), JsonConverter(typeof(LenientString))]
    public string? Slug
    {
        get;
        init
        {
            field = value;
            HasSlug = true;
        }
    }

    [JsonPropertyName("title"), JsonConverter(typeof(LenientString))]
    public string? Title
    {
        get;
        init
        {
            field = value;
            HasTitle = true;
        }
    }

    /// <summary>Other parent fields; only whether the parent object is empty matters.</summary>
    [JsonExtensionData] public Dictionary<string, System.Text.Json.JsonElement>? Other { get; init; }

    [JsonIgnore] public bool HasSlug { get; private init; }
    [JsonIgnore] public bool HasTitle { get; private init; }
    [JsonIgnore] public bool IsEmpty => !HasSlug && !HasTitle && Other is not { Count: > 0 };
}

internal sealed record WlMedia
{
    [JsonPropertyName("type"), JsonConverter(typeof(LenientString))] public string? Type { get; init; }
    [JsonPropertyName("url"), JsonConverter(typeof(LenientString))] public string? Url { get; init; }
    /// <summary><c>name</c>; any non-empty value counts as a title, see <see cref="HasName"/>.</summary>
    [JsonPropertyName("name"), JsonConverter(typeof(LenientString))] public string? Name { get; init; }

    /// <summary>Absent becomes an empty string, <c>null</c> stays <c>null</c>.</summary>
    [JsonPropertyName("artist"), JsonConverter(typeof(LenientString))]
    public string? Artist
    {
        get;
        init
        {
            field = value;
            HasArtist = true;
        }
    }

    [JsonPropertyName("director"), JsonConverter(typeof(LenientString))]
    public string? Director
    {
        get;
        init
        {
            field = value;
            HasDirector = true;
        }
    }

    [JsonIgnore] public bool HasName => !string.IsNullOrEmpty(Name);
    [JsonIgnore] public bool HasArtist { get; private init; }
    [JsonIgnore] public bool HasDirector { get; private init; }
}

#endregion

/// <summary>Reads any JSON value as its truthiness: <c>false</c>, <c>null</c>, <c>""</c>, <c>0</c>, <c>{}</c> and <c>[]</c> are false.</summary>
internal sealed class ProviderTruthy : JsonConverter<bool>
{
    public override bool HandleNull => true;

    public override bool Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        using var value = System.Text.Json.JsonDocument.ParseValue(ref reader);
        var root = value.RootElement;
        return root.ValueKind switch
        {
            System.Text.Json.JsonValueKind.True => true,
            System.Text.Json.JsonValueKind.String => root.GetString()!.Length != 0,
            System.Text.Json.JsonValueKind.Number => root.GetRawText() != "0",
            System.Text.Json.JsonValueKind.Object => root.EnumerateObject().Any(),
            System.Text.Json.JsonValueKind.Array => root.GetArrayLength() != 0,
            _ => false,
        };
    }

    public override void Write(Utf8JsonWriter writer, bool value, JsonSerializerOptions options) => writer.WriteBooleanValue(value);
}
