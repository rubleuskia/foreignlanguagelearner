using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using Amazon.Runtime;
using ForeignLanguageLearner.Books;

namespace ForeignLanguageLearner.PrivateCloud;

// Public wire contracts of the operator API and the operator table. Property names, their order and whether a null field is
// written or omitted are part of the contract with the iOS app; change them only together.

/// <summary>Serializer settings for Private Cloud documents.</summary>
internal static class PrivateCloudJson
{
    /// <summary>HTTP bodies, queue messages and log lines: default escaping, explicit nulls kept.</summary>
    public static readonly JsonSerializerOptions Wire = new();

    /// <summary>DynamoDB records: absent optional attributes are not written.</summary>
    public static readonly JsonSerializerOptions Storage = new() { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

    /// <summary>Request bodies whose field set is the contract: every field present, no others, no duplicates.</summary>
    public static readonly JsonSerializerOptions Exact = new()
    {
        AllowDuplicateProperties = false, UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
    };

    public static string Serialize<T>(T value) => JsonSerializer.Serialize(value, Wire);

    /// <summary>Wire name of an enum member, as stored and returned.</summary>
    public static string Name<T>(T value) where T : struct, Enum => JsonSerializer.Serialize(value).Trim('"');
}

#region Gateway

/// <summary>API Gateway HTTP API (payload 2.0) Lambda response; every Private Cloud response is <c>no-store</c>.</summary>
internal sealed record GatewayResponse
{
    [JsonPropertyName("statusCode")] public required int StatusCode { get; init; }
    [JsonPropertyName("headers")] public GatewayHeaders Headers { get; init; } = new();
    [JsonPropertyName("body")] public required string Body { get; init; }
}

internal sealed record GatewayHeaders
{
    [JsonPropertyName("content-type")] public string ContentType { get; init; } = "application/json";
    [JsonPropertyName("cache-control")] public string CacheControl { get; init; } = "no-store";
}

internal sealed record ErrorResponse([property: JsonPropertyName("error")] ErrorDetail Error);

internal sealed record ErrorDetail
{
    [JsonPropertyName("code")] public required string Code { get; init; }
    /// <summary>Details of an exam error (<see cref="ForeignLanguageLearner.Exams.ExamException.Details"/>).</summary>
    [JsonPropertyName("details"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public ForeignLanguageLearner.Exams.ExamErrorDetails? Details { get; init; }
}

#endregion

#region Operator API

internal sealed record HealthResponse
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("status")] public string Status { get; init; } = "ok";
    [JsonPropertyName("mode")] public string Mode { get; init; } = "account";
}

/// <summary><c>GET /v1/me</c>: the role (<c>operator</c> or <c>user</c>), its features and, for a user, the limits.</summary>
internal sealed record OperatorProfile
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("user_id")] public required string UserId { get; init; }
    [JsonPropertyName("role")] public required string Role { get; init; }
    [JsonPropertyName("features")] public required OperatorFeatures Features { get; init; }
    /// <summary>Premium, free book places and model requests; absent for operators, who have no limits.</summary>
    [JsonPropertyName("library"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public LibraryAllowance? Library { get; init; }
}

/// <summary>What an account may use: whether it has Premium, its catalog books and how many more it may add, the model requests left and
/// the numbers of both plans.</summary>
internal sealed record LibraryAllowance
{
    [JsonPropertyName("premium")] public required bool Premium { get; init; }
    /// <summary>Unix seconds; absent without an active Premium.</summary>
    [JsonPropertyName("premium_expires_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? PremiumExpiresAt { get; init; }
    /// <summary>The free places for catalog books. Books added with Premium take them too, so <c>used</c> may pass <c>limit</c>.</summary>
    [JsonPropertyName("catalog_books")] public required CatalogBookStatus CatalogBooks { get; init; }
    /// <summary>Every catalog book the person has added, on any grounds: they stay, and adding one again is free.</summary>
    [JsonPropertyName("added_catalog_books")] public required IReadOnlyList<string> AddedCatalogBooks { get; init; }
    /// <summary>The new catalog books of this UTC month with Premium; <c>null</c> without it.</summary>
    [JsonPropertyName("catalog_month")] public required CatalogBookStatus? CatalogMonth { get; init; }
    [JsonPropertyName("model_requests")] public required ModelRequestStatus ModelRequests { get; init; }
    [JsonPropertyName("limits")] public required PlanLimits Limits { get; init; }
    /// <summary>What the App Store may sell this person; absent while purchases are not configured.</summary>
    [JsonPropertyName("purchases"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public PurchaseOffer? Purchases { get; init; }
    /// <summary>What Google Play may sell this person; absent while its purchases are not configured. Apart from <c>purchases</c>, because
    /// each app reads the presence of its own store's offer as "on sale".</summary>
    [JsonPropertyName("google_purchases"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public GooglePurchaseOffer? GooglePurchases { get; init; }
}

/// <summary>Catalog books that take a place: the limit, those added and those left.</summary>
internal sealed record CatalogBookStatus(
    [property: JsonPropertyName("limit")] int Limit,
    [property: JsonPropertyName("used")] int Used)
{
    [JsonPropertyName("remaining")] public int Remaining => Math.Max(0, Limit - Used);
    /// <summary>Unix seconds of the next month's start; absent for the places of a lifetime.</summary>
    [JsonPropertyName("resets_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? ResetsAt { get; init; }
}

internal sealed record PurchaseOffer
{
    /// <summary>The app attaches it to the purchase as <c>appAccountToken</c>.</summary>
    [JsonPropertyName("app_account_token")] public required Guid AppAccountToken { get; init; }
    [JsonPropertyName("products")] public required IReadOnlyList<string> Products { get; init; }
}

internal sealed record GooglePurchaseOffer
{
    /// <summary>The app attaches it to the purchase as <c>obfuscatedAccountId</c>.</summary>
    [JsonPropertyName("account_id")] public required Guid AccountId { get; init; }
    /// <summary>Subscriptions; their base plans are the billing periods.</summary>
    [JsonPropertyName("products")] public required IReadOnlyList<string> Products { get; init; }
}

/// <summary><c>POST /v1/purchases/apple</c> and <c>/google</c>: the allowance after activating the purchase, as in <c>GET /v1/me</c>.</summary>
internal sealed record PurchaseActivated
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("library")] public required LibraryAllowance Library { get; init; }
}

/// <summary>Answer to a store notification; the store reads only the status code.</summary>
internal sealed record NotificationAccepted
{
    [JsonPropertyName("accepted")] public bool Accepted { get; init; } = true;
}

/// <summary>Answer to <c>DELETE /v1/me</c>.</summary>
internal sealed record AccountDeleted
{
    [JsonPropertyName("deleted")] public bool Deleted { get; init; } = true;
}

/// <summary>
/// The numbers of the free plan and of Premium, the same for every account. The apps show them on the Premium screen and in the
/// texts about limits instead of numbers of their own.
/// </summary>
internal sealed record PlanLimits
{
    /// <summary>Catalog books an account chooses without Premium, for good.</summary>
    [JsonPropertyName("catalog_books")] public required int CatalogBooks { get; init; }
    /// <summary>New catalog books per UTC month with Premium. They stay when it ends.</summary>
    [JsonPropertyName("premium_books_per_month")] public required int PremiumBooksPerMonth { get; init; }
    /// <summary>Works of the catalog shorter than this many minutes count in neither.</summary>
    [JsonPropertyName("short_work_minutes")] public required int ShortWorkMinutes { get; init; }
    /// <summary>Model requests of an account without Premium, for life.</summary>
    [JsonPropertyName("trial_requests")] public required int TrialRequests { get; init; }
    /// <summary>Model requests per UTC month with Premium.</summary>
    [JsonPropertyName("premium_requests")] public required int PremiumRequests { get; init; }
    /// <summary>Sentence questions per person per UTC day, with and without Premium.</summary>
    [JsonPropertyName("questions_per_day")] public required int QuestionsPerDay { get; init; }
    /// <summary>Sentences of a page translation that cost one request.</summary>
    [JsonPropertyName("page_sentences_per_request")] public required int PageSentencesPerRequest { get; init; }
    /// <summary>Requests that one precise translation of a phrase costs.</summary>
    [JsonPropertyName("precise_translation_requests")] public required int PreciseTranslationRequests { get; init; }
    /// <summary>Audio hours of own books aligned per UTC month with Premium.</summary>
    [JsonPropertyName("alignment_hours")] public required int AlignmentHours { get; init; }
    /// <summary>Own books sent for alignment per UTC day.</summary>
    [JsonPropertyName("alignments_per_day")] public required int AlignmentsPerDay { get; init; }
    /// <summary>Gigabytes (10^9 bytes) of own books one person keeps in the cloud.</summary>
    [JsonPropertyName("storage_gigabytes")] public required int StorageGigabytes { get; init; }
    /// <summary>Gigabytes (10^9 bytes) of books a person may download per UTC day.</summary>
    [JsonPropertyName("download_gigabytes_per_day")] public required int DownloadGigabytesPerDay { get; init; }
}

/// <summary>Model requests of the free trial or the current Premium month, counted in units (a page translation costs several): the
/// limit, those used (running ones included) and those left.</summary>
internal sealed record ModelRequestStatus(
    [property: JsonPropertyName("limit")] int Limit,
    [property: JsonPropertyName("used")] int Used,
    [property: JsonPropertyName("remaining")] int Remaining)
{
    /// <summary>Unix seconds of the next month's start with Premium; absent for the lifetime trial.</summary>
    [JsonPropertyName("resets_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? ResetsAt { get; init; }
}

internal sealed record OperatorFeatures(
    [property: JsonPropertyName("translations")] bool Translations,
    [property: JsonPropertyName("alignment")] bool Alignment);

/// <summary>Public state of a model request (<c>GET /v1/requests/...</c> and the submit routes).</summary>
internal sealed record OperatorRequestView
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("request_id")] public required string RequestId { get; init; }
    [JsonPropertyName("state")] public required OperatorRequestState State { get; init; }
    /// <summary>The validated model result. Its shape depends on the request kind and is defined by the translation and exam
    /// validators, so it is returned as stored.</summary>
    [JsonPropertyName("result"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public JsonElement? Result { get; init; }
    /// <summary>The person's daily question quota; only on sentence question requests.</summary>
    [JsonPropertyName("question_quota"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public QuestionQuota? QuestionQuota { get; init; }
}

/// <summary>Sentence questions of the person per UTC day: the limit, those used (running ones included) and those left.</summary>
internal sealed record QuestionQuota(
    [property: JsonPropertyName("limit")] int Limit,
    [property: JsonPropertyName("used")] int Used,
    [property: JsonPropertyName("remaining")] int Remaining);

/// <summary>Input of the idempotency fingerprint of a model request. The payload is the validated request body, which the
/// translation and exam validators (Cloud, Exams) accept as JSON.</summary>
internal sealed record OperatorSubmission(
    [property: JsonPropertyName("kind")] string Kind,
    [property: JsonPropertyName("payload")] JsonElement Payload);

/// <summary>The answer of the daily model check: whether every configured model is available to its key.</summary>
internal sealed record ModelCheckResult([property: JsonPropertyName("passed")] bool Passed);

/// <summary>A model request counted against a daily limit: <c>plan</c> is <c>trial</c>, <c>premium</c> or <c>operator</c>.</summary>
internal sealed record ModelAdmittedLog
{
    [JsonPropertyName("event")] public string Event { get; init; } = "model_admitted";
    [JsonPropertyName("request_id")] public required string RequestId { get; init; }
    [JsonPropertyName("plan")] public required string Plan { get; init; }
    [JsonPropertyName("units")] public required int Units { get; init; }
}

/// <summary>A catalog book entered a person's library for the first time. Like the other catalog events it names neither.</summary>
internal sealed record CatalogBookAddedLog([property: JsonPropertyName("by")] CatalogBookGrounds By)
{
    [JsonPropertyName("event"), JsonPropertyOrder(-1)] public string Event => "catalog_book_added";
}

/// <summary>A free place was taken: which one it is, whether the book is a popular one, and whether it was the last place.</summary>
internal sealed record CatalogPlaceTakenLog(
    [property: JsonPropertyName("used")] int Used,
    [property: JsonPropertyName("limit")] int Limit,
    [property: JsonPropertyName("popular")] bool Popular,
    [property: JsonPropertyName("last")] bool Last)
{
    [JsonPropertyName("event"), JsonPropertyOrder(-1)] public string Event => "catalog_place_taken";
}

/// <summary>An addition refused for the free places (<c>catalog_limit_reached</c>) or the Premium month (<c>catalog_month_limit_reached</c>).</summary>
internal sealed record CatalogLimitLog(
    [property: JsonPropertyName("event")] string Event,
    [property: JsonPropertyName("limit")] int Limit);

/// <summary>A subscription recorded for the first time, and the free places its buyer had used.</summary>
internal sealed record PremiumStartedLog(
    [property: JsonPropertyName("store")] EntitlementSource Store,
    [property: JsonPropertyName("places_used")] int PlacesUsed)
{
    [JsonPropertyName("event"), JsonPropertyOrder(-1)] public string Event => "premium_started";
}

internal sealed record ModelCompletedLog
{
    [JsonPropertyName("event")] public string Event { get; init; } = "model_completed";
    [JsonPropertyName("request_id")] public required string RequestId { get; init; }
    [JsonPropertyName("duration_ms")] public required long DurationMs { get; init; }
    [JsonPropertyName("input_tokens")] public required long InputTokens { get; init; }
    [JsonPropertyName("output_tokens")] public required long OutputTokens { get; init; }
}

internal sealed record ModelFailedLog
{
    [JsonPropertyName("event")] public string Event { get; init; } = "model_failed";
    [JsonPropertyName("state")] public required OperatorRequestState State { get; init; }
    [JsonPropertyName("request_id")] public required string RequestId { get; init; }
}

/// <summary>An unexpected failure of an API route: the kinds of the exceptions and the codes AWS gave, never their messages, which may
/// quote the request.</summary>
internal sealed record ApiErrorLog
{
    [JsonPropertyName("event")] public required string Event { get; init; }
    [JsonPropertyName("route")] public required string? Route { get; init; }
    [JsonPropertyName("errors")] public required IReadOnlyList<string> Errors { get; init; }

    public static ApiErrorLog Of(string name, string? route, Exception error)
    {
        List<string> errors = [];
        for (var current = error; current is not null && errors.Count < 5; current = current.InnerException)
            errors.Add(current is AmazonServiceException { ErrorCode: { Length: > 0 } code } ? $"{current.GetType().Name}:{code}" : current.GetType().Name);
        return new ApiErrorLog { Event = name, Route = route, Errors = errors };
    }
}

#endregion

#region Operator library

/// <summary><c>library/catalog.json</c> written by the release tool.</summary>
internal sealed record LibraryCatalog
{
    /// <summary>Catalog entries. The list route publishes each entry as written by the release tool (minus its object key), so
    /// entries stay JSON objects; the download route reads them through <see cref="LibraryBook"/>.</summary>
    [JsonPropertyName("books"), JsonRequired] public required IReadOnlyList<JsonObject> Books { get; init; }
}

internal sealed record LibraryBook
{
    [JsonPropertyName("id"), JsonConverter(typeof(Alignment.LenientString))] public string? Id { get; init; }
    [JsonPropertyName("key")] public string? Key { get; init; }
    [JsonPropertyName("bytes")] public long? Bytes { get; init; }
    [JsonPropertyName("sha256")] public string? Sha256 { get; init; }
}

internal sealed record LibraryListing
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    /// <summary>Release-tool catalog entries without <c>key</c>, see <see cref="LibraryCatalog.Books"/>.</summary>
    [JsonPropertyName("books")] public required IReadOnlyList<JsonObject> Books { get; init; }
}

internal sealed record LibraryDownload
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("url")] public required string Url { get; init; }
    /// <summary>Headers the download must send; without them S3 refuses <see cref="Url"/>.</summary>
    [JsonPropertyName("headers")] public required DownloadHeaders Headers { get; init; }
    [JsonPropertyName("expires_in")] public required int ExpiresIn { get; init; }
    [JsonPropertyName("bytes")] public required long? Bytes { get; init; }
    [JsonPropertyName("sha256")] public required string? Sha256 { get; init; }
}

#endregion

#region Operator table

/// <summary>State of a model request (<c>state</c> attribute and public field).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<OperatorRequestState>))]
internal enum OperatorRequestState
{
    [JsonStringEnumMemberName("running")] Running,
    [JsonStringEnumMemberName("succeeded")] Succeeded,
    [JsonStringEnumMemberName("failed")] Failed,
    [JsonStringEnumMemberName("outcome_unknown")] OutcomeUnknown,
}

/// <summary>
/// Model request record, <c>id={request_id}</c> = SHA-256 of <c>{owner}:{idempotency key}</c>. Written as running by admission;
/// <c>result_json</c> and <c>token_usage</c> appear when it finishes. The same table holds the operator pin (<c>id=operator</c>,
/// owned by <see cref="ForeignLanguageLearner.Cloud.CognitoOperator"/>) and daily admission counters (<c>id=day:{n}</c>).
/// </summary>
internal sealed record OperatorRequest
{
    [JsonPropertyName("id"), JsonRequired] public required string Id { get; init; }
    [JsonPropertyName("request_id"), JsonRequired] public required string RequestId { get; init; }
    [JsonPropertyName("owner"), JsonRequired] public required string Owner { get; init; }
    [JsonPropertyName("fingerprint"), JsonRequired] public required string Fingerprint { get; init; }
    [JsonPropertyName("state"), JsonRequired] public required OperatorRequestState State { get; init; }
    [JsonPropertyName("created_at"), JsonRequired] public required long CreatedAt { get; init; }
    [JsonPropertyName("delete_after"), JsonRequired] public required long DeleteAfter { get; init; }
    /// <summary>The model result as JSON text; <c>"null"</c> when the request did not succeed.</summary>
    [JsonPropertyName("result_json")] public string? ResultJson { get; init; }
    [JsonPropertyName("token_usage")] public StoredTokenUsage? TokenUsage { get; init; }
    /// <summary>The trial or Premium month counter the request is counted against; absent for operators.</summary>
    [JsonPropertyName("allowance_counter")] public string? AllowanceCounter { get; init; }
    /// <summary>The daily question counter (<c>askday:{day}:{trial key}</c>) a sentence question is counted against; absent for other
    /// kinds.</summary>
    [JsonPropertyName("question_counter")] public string? QuestionCounter { get; init; }
    /// <summary>What the request took from the allowance counter, given back if it does not succeed; absent for one unit.</summary>
    [JsonPropertyName("units")] public int? Units { get; init; }
}

/// <summary>Provider token usage; an empty map when the provider reported none.</summary>
internal sealed record StoredTokenUsage
{
    [JsonPropertyName("input_tokens")] public long? InputTokens { get; init; }
    [JsonPropertyName("output_tokens")] public long? OutputTokens { get; init; }
}

#endregion
