using System.Text.Json;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Alignment;

namespace ForeignLanguageLearner.Books;

// Wire contracts of the book alignment and catalog APIs, the book queue, the dispatch Lambda and the worker's archive files.
// Property names, order and null handling are part of the contract with the iOS app and the worker image.

#region HTTP

/// <summary>Body of <c>POST /v1/book-alignments</c>: exactly these four fields. Values are read leniently so that a value of the
/// wrong type reaches the field's own validation error.</summary>
internal sealed record BookUploadRequest
{
    [JsonPropertyName("title"), JsonRequired, JsonConverter(typeof(LenientString))] public string? Title { get; init; }
    [JsonPropertyName("language"), JsonRequired, JsonConverter(typeof(LenientString))] public string? Language { get; init; }
    [JsonPropertyName("size_bytes"), JsonRequired, JsonConverter(typeof(LenientLong))] public long? SizeBytes { get; init; }
    [JsonPropertyName("sha256"), JsonRequired, JsonConverter(typeof(LenientString))] public string? Sha256 { get; init; }
}

/// <summary>Body of <c>POST /v1/catalog/recognize</c>: the SHA-256 of each audio file the learner chose.</summary>
internal sealed record CatalogRecognitionRequest
{
    [JsonPropertyName("audio_sha256"), JsonRequired] public IReadOnlyList<string>? AudioSha256 { get; init; }
}

/// <summary>The prepared catalog book the files are, or null.</summary>
internal sealed record CatalogRecognitionResponse([property: JsonPropertyName("book")] CatalogBookView? Book);

/// <summary>The validated upload declaration; its canonical JSON is the idempotency fingerprint.</summary>
internal sealed record BookUploadDeclaration(
    [property: JsonPropertyName("title")] string Title,
    [property: JsonPropertyName("language")] string Language,
    [property: JsonPropertyName("size_bytes")] long SizeBytes,
    [property: JsonPropertyName("sha256")] string Sha256);

/// <summary>Public view of a book job.</summary>
internal sealed record BookJobView
{
    [JsonPropertyName("job_id")] public required string JobId { get; init; }
    [JsonPropertyName("title"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Title { get; init; }
    [JsonPropertyName("language"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Language { get; init; }
    [JsonPropertyName("status")] public required BookJobStatus Status { get; init; }
    [JsonPropertyName("progress")] public required int Progress { get; init; }
    [JsonPropertyName("created_at")] public required long CreatedAt { get; init; }
    [JsonPropertyName("updated_at")] public required long UpdatedAt { get; init; }
    [JsonPropertyName("error_code"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? ErrorCode { get; init; }
    [JsonPropertyName("attempts")] public required int Attempts { get; init; }
    [JsonPropertyName("requires_review"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? RequiresReview { get; init; }
    /// <summary>Own files only: the id the app gave the book, which tells it that the result was prepared here.</summary>
    [JsonPropertyName("personal_book_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? PersonalBookId { get; init; }
    /// <summary>Own files that failed with <c>CATALOG_BOOK</c>: the prepared catalog book they are.</summary>
    [JsonPropertyName("catalog_book_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? CatalogBookId { get; init; }
    /// <summary>Own files only: the bytes the job holds of the person's cloud storage (<see cref="BookJob.StoredBytes"/>).</summary>
    [JsonPropertyName("stored_bytes"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? StoredBytes { get; init; }
    /// <summary>Jobs waiting for a worker: their place among the waiting jobs, 1 being the next to start.</summary>
    [JsonPropertyName("queue_position"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? QueuePosition { get; init; }
    /// <summary>Jobs waiting for a worker: every worker slot is processing another book.</summary>
    [JsonPropertyName("workers_busy"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? WorkersBusy { get; init; }
    /// <summary>Jobs owed compute: estimated seconds until the result, waiting included (<see cref="BookEstimate"/>).</summary>
    [JsonPropertyName("remaining_seconds"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? RemainingSeconds { get; init; }

    public static BookJobView From(BookJob job, BookQueueEstimate? estimate = null) => new()
    {
        JobId = job.JobId, Title = job.Title, Language = job.Language, Status = job.Status, Progress = job.Progress,
        CreatedAt = job.CreatedAt, UpdatedAt = job.UpdatedAt, ErrorCode = job.ErrorCode, Attempts = job.Attempts, RequiresReview = job.RequiresReview,
        PersonalBookId = job.PersonalBookId, CatalogBookId = job.RecognizedBook, QueuePosition = estimate?.Position, WorkersBusy = estimate?.AllBusy,
        RemainingSeconds = estimate?.RemainingSeconds,
        StoredBytes = BookRepository.IsPerson(job.Owner) ? job.StoredBytes : null,
    };
}

/// <summary><c>DELETE /v1/book-alignments/{id}</c>: the job and every version of its files are gone.</summary>
internal sealed record BookJobDeleted
{
    [JsonPropertyName("deleted")] public bool Deleted { get; init; } = true;
}

/// <summary>
/// <c>GET /v1/book-alignments/usage</c>: what the person has used of the limits on aligning own files. Hours and jobs of deleted
/// books stay counted until their month or day ends; storage is what the cloud holds now.
/// </summary>
internal sealed record AlignmentUsageView
{
    /// <summary>Audio seconds aligned this UTC month, of the Premium hours.</summary>
    [JsonPropertyName("audio_seconds")] public required UsedOfLimit AudioSeconds { get; init; }
    /// <summary>Alignments created this UTC day.</summary>
    [JsonPropertyName("jobs_today")] public required UsedOfLimit JobsToday { get; init; }
    /// <summary>Bytes of uploads and results in the cloud.</summary>
    [JsonPropertyName("storage_bytes")] public required UsedOfLimit StorageBytes { get; init; }
    /// <summary>Unix seconds of the next UTC month's start, when the hours start again.</summary>
    [JsonPropertyName("hours_reset_at")] public required long HoursResetAt { get; init; }
}

/// <summary>A limit and what is used of it; <c>used</c> may pass <c>limit</c>.</summary>
internal sealed record UsedOfLimit([property: JsonPropertyName("limit")] long Limit, [property: JsonPropertyName("used")] long Used);

internal sealed record BookJobPage(
    [property: JsonPropertyName("jobs")] IReadOnlyList<BookJobView> Jobs,
    [property: JsonPropertyName("cursor")] string? Cursor);

/// <summary>One page of an owner's job records, newest first, and the cursor of the next page.</summary>
internal sealed record BookJobRows(IReadOnlyList<BookJob> Jobs, string? Cursor);

/// <summary>Import status of a catalog book that has no job yet.</summary>
internal sealed record NoImportJob([property: JsonPropertyName("job")] object? Job);

internal sealed record BookUploadResponse(
    [property: JsonPropertyName("url")] string Url,
    [property: JsonPropertyName("headers")] BookUploadHeaders Headers);

/// <summary>Headers the client must send with the presigned PUT; all of them are signed.</summary>
internal sealed record BookUploadHeaders
{
    [JsonPropertyName("content-type")] public string ContentType { get; init; } = "application/zip";
    [JsonPropertyName("x-amz-checksum-sha256")] public required string ChecksumSha256 { get; init; }
    [JsonPropertyName("x-amz-sdk-checksum-algorithm")] public string ChecksumAlgorithm { get; init; } = "SHA256";
    [JsonPropertyName("x-amz-server-side-encryption")] public string ServerSideEncryption { get; init; } = "AES256";
}

internal sealed record BookResultResponse
{
    [JsonPropertyName("key")] public required string Key { get; init; }
    [JsonPropertyName("version_id")] public required string VersionId { get; init; }
    [JsonPropertyName("bytes"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? Bytes { get; init; }
    [JsonPropertyName("sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Sha256 { get; init; }
    [JsonPropertyName("url")] public required string Url { get; init; }
    /// <summary>Headers the download must send; without them S3 refuses <see cref="Url"/>.</summary>
    [JsonPropertyName("headers")] public required DownloadHeaders Headers { get; init; }
}

/// <summary>The headers signed into a download address. The address names the header but not its value, so an address passed on alone
/// opens nothing.</summary>
internal sealed record DownloadHeaders([property: JsonPropertyName(DownloadHeaders.KeyName)] string Key)
{
    public const string KeyName = "x-download-key";
}

/// <summary>Public view of a catalog book. Every field is always present.</summary>
internal record CatalogBookView
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("title")] public required string Title { get; init; }
    [JsonPropertyName("language")] public required string Language { get; init; }
    [JsonPropertyName("author")] public required string Author { get; init; }
    [JsonPropertyName("genres")] public required IReadOnlyList<string> Genres { get; init; }
    [JsonPropertyName("shelves")] public required IReadOnlyList<string> Shelves { get; init; }
    [JsonPropertyName("coverURL")] public required string? CoverUrl { get; init; }
    [JsonPropertyName("duration")] public required string? Duration { get; init; }
    [JsonPropertyName("excerpt")] public required string Excerpt { get; init; }
    [JsonPropertyName("chapterCount")] public required int ChapterCount { get; init; }
    [JsonPropertyName("parentID")] public required string? ParentId { get; init; }
    [JsonPropertyName("parentTitle")] public required string? ParentTitle { get; init; }
    [JsonPropertyName("sourceURL")] public required string SourceUrl { get; init; }
    [JsonPropertyName("sourceVersion")] public required string SourceVersion { get; init; }
    /// <summary>Whether adding the book uses one of the free books, or one of the month's books with Premium; a short work does not.</summary>
    [JsonPropertyName("takesPlace")] public required bool TakesPlace { get; init; }

    public static CatalogBookView From(CatalogBook book, CatalogPlan plan) => new()
    {
        Id = book.Id, Title = book.Title, Language = book.Language, Author = book.Author, Genres = book.Genres, Shelves = book.Shelves,
        CoverUrl = book.CoverUrl, Duration = book.Duration, Excerpt = book.Excerpt, ChapterCount = book.ChapterCount, ParentId = book.ParentId,
        ParentTitle = book.ParentTitle, SourceUrl = book.SourceUrl, SourceVersion = book.SourceVersion, TakesPlace = plan.TakesPlace(book.Duration),
    };
}

/// <summary><c>GET /v1/catalog/books/{id}</c>: the book and its chapter titles.</summary>
internal sealed record CatalogBookDetail : CatalogBookView
{
    [JsonPropertyName("chapters"), JsonPropertyOrder(1)] public required IReadOnlyList<string?> Chapters { get; init; }
}

/// <summary>A page of the catalog. <see cref="Popular"/> and <see cref="Plan"/> come with the first page only.</summary>
internal sealed record CatalogPage(
    [property: JsonPropertyName("books")] IReadOnlyList<CatalogBookView> Books,
    [property: JsonPropertyName("cursor")] string? Cursor)
{
    /// <summary>Ids of the books to offer first, the best one first.</summary>
    [JsonPropertyName("popular")] public IReadOnlyList<string>? Popular { get; init; }
    [JsonPropertyName("plan")] public CatalogPlan? Plan { get; init; }
}

/// <summary>What an account gets from the catalog without Premium. A guest reads it here, because <c>GET /v1/me</c> needs a sign-in.</summary>
internal sealed record CatalogPlan(
    [property: JsonPropertyName("freeBooks")] int FreeBooks,
    [property: JsonPropertyName("shortWorkMinutes")] int ShortWorkMinutes)
{
    /// <summary>Works shorter than <see cref="ShortWorkMinutes"/> take no place. A book whose length is unknown takes one.</summary>
    public bool TakesPlace(string? duration) =>
        duration is null || BookEstimate.Duration(duration) is not { } seconds || seconds >= ShortWorkMinutes * 60;
}

/// <summary>The settings of the catalog: the free plan and the ids of the popular books in their order.</summary>
internal sealed record CatalogSettings(CatalogPlan Plan, IReadOnlyList<string> Popular);

/// <summary>Popular books of the settings that the catalog does not have ready, so they are not offered.</summary>
internal sealed record PopularBooksMissingLog([property: JsonPropertyName("books")] IReadOnlyList<string> Books)
{
    [JsonPropertyName("event"), JsonPropertyOrder(-1)] public string Event => "popular_books_missing";
}

#endregion

#region Queue and dispatch

/// <summary>Book queue message: a pointer to a job and its pinned input. Read leniently by the worker, which rejects any mismatch.</summary>
internal sealed record BookQueueMessage
{
    [JsonPropertyName("owner"), JsonConverter(typeof(LenientString))] public string? Owner { get; init; }
    [JsonPropertyName("job_id"), JsonConverter(typeof(LenientString))] public string? JobId { get; init; }
    [JsonPropertyName("bucket"), JsonConverter(typeof(LenientString))] public string? Bucket { get; init; }
    [JsonPropertyName("key"), JsonConverter(typeof(LenientString))] public string? Key { get; init; }
    [JsonPropertyName("version_id"), JsonConverter(typeof(LenientString))] public string? VersionId { get; init; }
    [JsonPropertyName("kind"), JsonConverter(typeof(LenientString))] public string? Kind { get; init; }

    public static BookQueueMessage Read(string body)
    {
        using var document = JsonDocument.Parse(body);
        return document.RootElement.ValueKind == JsonValueKind.Object ? document.RootElement.Deserialize<BookQueueMessage>()! : new BookQueueMessage();
    }
}

/// <summary>Input of the dispatch Lambda: the weekly refresh (<c>action</c>), the recovery schedule (<c>source=aws.events</c>) or a
/// DynamoDB stream batch of the jobs table.</summary>
internal sealed record BookDispatchEvent
{
    [JsonPropertyName("action"), JsonConverter(typeof(LenientString))] public string? Action { get; init; }
    [JsonPropertyName("source"), JsonConverter(typeof(LenientString))] public string? Source { get; init; }
    [JsonPropertyName("Records"), JsonConverter(typeof(LenientList<StreamRecord>))] public IReadOnlyList<StreamRecord?>? Records { get; init; }

    public static BookDispatchEvent Read(JsonElement value) =>
        value.ValueKind == JsonValueKind.Object ? value.Deserialize<BookDispatchEvent>()! : new BookDispatchEvent();
}

internal sealed record StreamRecord
{
    [JsonPropertyName("dynamodb"), JsonConverter(typeof(LenientObject<StreamChange>))] public StreamChange? Change { get; init; }
}

internal sealed record StreamChange
{
    [JsonPropertyName("NewImage"), JsonConverter(typeof(LenientObject<StreamJobImage>))] public StreamJobImage? NewImage { get; init; }
    [JsonPropertyName("OldImage"), JsonConverter(typeof(LenientObject<StreamJobImage>))] public StreamJobImage? OldImage { get; init; }
    [JsonPropertyName("SequenceNumber"), JsonConverter(typeof(LenientString))] public string? SequenceNumber { get; init; }
}

/// <summary>The job attributes the dispatcher reads from a stream image, in DynamoDB JSON.</summary>
internal sealed record StreamJobImage
{
    [JsonPropertyName("status"), JsonConverter(typeof(LenientObject<StreamString>))] public StreamString? Status { get; init; }
    [JsonPropertyName("owner"), JsonConverter(typeof(LenientObject<StreamString>))] public StreamString? Owner { get; init; }
    [JsonPropertyName("job_id"), JsonConverter(typeof(LenientObject<StreamString>))] public StreamString? JobId { get; init; }
    [JsonPropertyName("input_version"), JsonConverter(typeof(LenientObject<StreamString>))] public StreamString? InputVersion { get; init; }
    [JsonPropertyName("kind"), JsonConverter(typeof(LenientObject<StreamString>))] public StreamString? Kind { get; init; }
}

internal sealed record StreamString([property: JsonPropertyName("S"), JsonConverter(typeof(LenientString))] string? S);

/// <summary>Lambda partial batch response; <see cref="Failures"/> is omitted for scheduled invocations.</summary>
internal sealed record BatchResponse
{
    [JsonPropertyName("batchItemFailures"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<BatchItemFailure>? Failures { get; init; }
}

internal sealed record BatchItemFailure(
    [property: JsonPropertyName("itemIdentifier"), JsonIgnore(Condition = JsonIgnoreCondition.Never)] string? ItemIdentifier);

#endregion

#region Log lines

internal sealed record CatalogRefreshScheduledLog([property: JsonPropertyName("status")] BookJobStatus Status)
{
    [JsonPropertyName("event"), JsonPropertyOrder(-1)] public string Event { get; init; } = "catalog_refresh_scheduled";
}

internal sealed record WorkerRetryLog([property: JsonPropertyName("error")] string Error, [property: JsonPropertyName("code")] string? Code)
{
    [JsonPropertyName("event"), JsonPropertyOrder(-1)] public string Event { get; init; } = "book_worker_retry";
}

internal sealed record CatalogRefreshLog(
    [property: JsonPropertyName("event")] string Event,
    [property: JsonPropertyName("reason"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Reason = null,
    [property: JsonPropertyName("error"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Error = null);

/// <summary>One line per controller reconciliation.</summary>
internal sealed record CapacityReport
{
    [JsonPropertyName("event")] public string Event { get; init; } = "book_capacity";
    [JsonPropertyName("reason")] public required string Reason { get; init; }
    [JsonPropertyName("applied")] public required bool Applied { get; init; }
    [JsonPropertyName("paused")] public required bool Paused { get; init; }
    [JsonPropertyName("failed_launches")] public required int FailedLaunches { get; init; }
    /// <summary>Most worker tasks the controller may run (<c>BOOK_WORKER_LIMIT</c>).</summary>
    [JsonPropertyName("limit")] public required int Limit { get; init; }
    [JsonPropertyName("desired")] public required int Desired { get; init; }
    [JsonPropertyName("tasks")] public required int Tasks { get; init; }
    [JsonPropertyName("runnable")] public required int Runnable { get; init; }
    [JsonPropertyName("leased")] public required int Leased { get; init; }
    [JsonPropertyName("idle_compute")] public required int IdleCompute { get; init; }
    [JsonPropertyName("starved")] public required int Starved { get; init; }
    /// <summary>Stale pointers to terminal jobs deleted from the queue while the worker was down.</summary>
    [JsonPropertyName("drained")] public required int Drained { get; init; }
}

#endregion

#region Task protection

/// <summary>ECS agent <c>PUT /task-protection/v1/state</c> body.</summary>
internal sealed record TaskProtectionRequest(
    [property: JsonPropertyName("ProtectionEnabled")] bool ProtectionEnabled,
    [property: JsonPropertyName("ExpiresInMinutes"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] int? ExpiresInMinutes);

/// <summary>ECS agent response; a non-null <c>failure</c> means the change was rejected.</summary>
internal sealed record TaskProtectionResponse
{
    [JsonPropertyName("failure"), JsonConverter(typeof(Presence))] public bool Failed { get; init; }
}

#endregion

#region Archive files

/// <summary><c>input.json</c> of a book source archive.</summary>
internal sealed record BookInputManifest
{
    [JsonPropertyName("schemaVersion")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("audio")] public required IReadOnlyList<string> Audio { get; init; }
    [JsonPropertyName("text")] public required string Text { get; init; }
}

/// <summary><c>input.json</c> as read back from an uploaded archive: three fields, version 1, audio paths and a text path.</summary>
internal sealed record BookInputView
{
    [JsonPropertyName("schemaVersion"), JsonConverter(typeof(LenientLong))] public long? SchemaVersion { get; init; }
    [JsonPropertyName("audio"), JsonConverter(typeof(LenientStrings))] public IReadOnlyList<string>? Audio { get; init; }
    [JsonPropertyName("text"), JsonConverter(typeof(LenientString))] public string? Text { get; init; }
}

/// <summary>An array of strings in which any other element reads as an empty string; any other value reads as absent.</summary>
internal sealed class LenientStrings : JsonConverter<IReadOnlyList<string>?>
{
    public override IReadOnlyList<string>? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType != JsonTokenType.StartArray)
        {
            reader.Skip();
            return null;
        }
        var items = new List<string>();
        while (reader.Read() && reader.TokenType != JsonTokenType.EndArray)
        {
            items.Add(reader.TokenType == JsonTokenType.String ? reader.GetString()! : "");
            reader.Skip();
        }
        return items;
    }

    public override void Write(Utf8JsonWriter writer, IReadOnlyList<string>? value, JsonSerializerOptions options) =>
        JsonSerializer.Serialize(writer, value, options);
}

/// <summary><c>provenance.json</c> of a catalog import archive.</summary>
internal sealed record BookProvenance
{
    [JsonPropertyName("provider")] public string Provider { get; init; } = "Wolne Lektury";
    [JsonPropertyName("url")] public required string? Url { get; init; }
    [JsonPropertyName("title")] public required string Title { get; init; }
    [JsonPropertyName("author")] public required string Author { get; init; }
    [JsonPropertyName("sourceVersion")] public required string SourceVersion { get; init; }
    [JsonPropertyName("files")] public required IReadOnlyList<ProvenanceFile> Files { get; init; }
    [JsonPropertyName("narration")] public required IReadOnlyList<CatalogTrack> Narration { get; init; }
    [JsonPropertyName("licenseInfoURL")] public string LicenseInfoUrl { get; init; } = "https://wolnelektury.pl/info/zasady-wykorzystania/";
    [JsonPropertyName("originalNotices"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? OriginalNotices { get; set; }
    [JsonPropertyName("originalTextURL"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? OriginalTextUrl { get; set; }
}

internal sealed record ProvenanceFile([property: JsonPropertyName("path")] string Path, [property: JsonPropertyName("sha256")] string Sha256);

/// <summary><c>manifest.json</c> of a <c>.book</c> archive read by the app.</summary>
internal sealed record BookPackageManifest
{
    [JsonPropertyName("format")] public string Format { get; init; } = "foreign-language-learner.book";
    [JsonPropertyName("schemaVersion")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("title")] public required string? Title { get; init; }
    [JsonPropertyName("sourceLanguage")] public required string? SourceLanguage { get; init; }
    [JsonPropertyName("transcript")] public string Transcript { get; init; } = "transcript.txt";
    [JsonPropertyName("tracks")] public required IReadOnlyList<PackageTrack> Tracks { get; init; }
}

/// <summary>A track of the package; the two kinds order their fields differently, as the app has always received them.</summary>
[JsonPolymorphic]
[JsonDerivedType(typeof(ChapterTrack))]
[JsonDerivedType(typeof(WholeBookTrack))]
internal abstract record PackageTrack;

internal sealed record ChapterTrack : PackageTrack
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("title")] public required string Title { get; init; }
    [JsonPropertyName("audio")] public required string Audio { get; init; }
    [JsonPropertyName("alignmentStatus")] public required string AlignmentStatus { get; init; }
    [JsonPropertyName("subtitle"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Subtitle { get; init; }
    [JsonPropertyName("wordTimings"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? WordTimings { get; init; }
}

internal sealed record WholeBookTrack : PackageTrack
{
    [JsonPropertyName("id")] public string Id { get; init; } = "book";
    [JsonPropertyName("title")] public required string? Title { get; init; }
    [JsonPropertyName("audio")] public string Audio { get; init; } = "audio.m4a";
    [JsonPropertyName("subtitle")] public string Subtitle { get; init; } = "subtitles.srt";
    [JsonPropertyName("wordTimings")] public string WordTimings { get; init; } = "words.json";
    [JsonPropertyName("alignmentStatus")] public required string AlignmentStatus { get; init; }
}

#endregion

#region Tools

/// <summary><c>ffprobe -of json</c> output: the fields used to accept an audio file.</summary>
internal sealed record AudioProbe
{
    [JsonPropertyName("streams"), JsonConverter(typeof(LenientList<AudioProbeStream>))] public IReadOnlyList<AudioProbeStream?>? Streams { get; init; }
    [JsonPropertyName("format"), JsonConverter(typeof(LenientObject<AudioProbeFormat>))] public AudioProbeFormat? Format { get; init; }
}

internal sealed record AudioProbeStream
{
    [JsonPropertyName("codec_type"), JsonConverter(typeof(LenientString))] public string? CodecType { get; init; }
    [JsonPropertyName("disposition"), JsonConverter(typeof(LenientObject<AudioProbeDisposition>))] public AudioProbeDisposition? Disposition { get; init; }
}

internal sealed record AudioProbeDisposition([property: JsonPropertyName("attached_pic"), JsonConverter(typeof(LenientLong))] long? AttachedPic);

internal sealed record AudioProbeFormat([property: JsonPropertyName("duration"), JsonConverter(typeof(LenientString))] string? Duration);

#endregion
