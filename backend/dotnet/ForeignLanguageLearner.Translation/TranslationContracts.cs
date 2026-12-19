using System.Text.Json;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Translation;

// Public wire contracts of the translation service and its stored records. Property names and whether a null field is written or
// omitted are part of the contract with the iOS app, the queues and existing DynamoDB items; change them only together.

/// <summary>Kind of a translation request (<c>kind</c> attribute and public field).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<TranslationKind>))]
internal enum TranslationKind
{
    [JsonStringEnumMemberName("context")] Context,
    [JsonStringEnumMemberName("word")] Word,
    [JsonStringEnumMemberName("exam_assessment")] ExamAssessment,
}

/// <summary>Lifecycle state of a translation request (<c>state</c> attribute and public field).</summary>
[JsonConverter(typeof(JsonStringEnumConverter<TranslationState>))]
internal enum TranslationState
{
    [JsonStringEnumMemberName("accepted")] Accepted,
    [JsonStringEnumMemberName("running")] Running,
    [JsonStringEnumMemberName("succeeded")] Succeeded,
    [JsonStringEnumMemberName("failed")] Failed,
    [JsonStringEnumMemberName("cancelled")] Cancelled,
    [JsonStringEnumMemberName("outcome_unknown")] OutcomeUnknown,
}

internal static class TranslationKinds
{
    /// <summary>Wire name of a kind, as stored, fingerprinted and passed to the text validation.</summary>
    public static string Name(this TranslationKind kind) => kind switch
    {
        TranslationKind.Context => "context", TranslationKind.Word => "word", _ => "exam_assessment",
    };

    public static bool IsPending(this TranslationState state) => state is TranslationState.Accepted or TranslationState.Running;
}

#region HTTP

/// <summary>Request status returned by the submit, status and cancel routes; the result fields appear only after success.</summary>
internal sealed record TranslationStatusResponse
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("request_id")] public required string RequestId { get; init; }
    [JsonPropertyName("state")] public required TranslationState State { get; init; }
    [JsonPropertyName("policy_version")] public required string PolicyVersion { get; init; }
    [JsonPropertyName("kind")] public required TranslationKind Kind { get; init; }
    [JsonPropertyName("created_at")] public required long CreatedAt { get; init; }

    /// <summary>The validated model output (translation) or graded assessment; its shape depends on the kind and, for assessments, on
    /// the exam's runtime contract, so it is passed through as raw JSON.</summary>
    [JsonPropertyName("result"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public JsonElement? Result { get; init; }

    [JsonPropertyName("result_expires_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? ResultExpiresAt { get; init; }
}

/// <summary>Input of the request fingerprint that detects a reused idempotency key with a different request.</summary>
internal sealed record RequestFingerprint
{
    [JsonPropertyName("kind")] public required string Kind { get; init; }
    [JsonPropertyName("input")] public required JsonElement Input { get; init; }
}

#endregion

#region Queues

/// <summary>Inference queue message.</summary>
internal sealed record InferenceMessage
{
    [JsonPropertyName("id"), JsonConverter(typeof(LooseStringConverter))] public string? Id { get; init; }
}

/// <summary>Maintenance queue message: sweep <c>requests</c> or <c>contents</c> from <c>cursor</c>.</summary>
internal sealed record MaintenanceTask
{
    [JsonPropertyName("kind"), JsonConverter(typeof(LooseStringConverter))] public string? Kind { get; init; }
    [JsonPropertyName("cursor"), JsonConverter(typeof(LooseObjectConverter<MaintenanceCursor>)), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public MaintenanceCursor? Cursor { get; init; }
}

/// <summary>DynamoDB scan position in DynamoDB JSON: <c>{"request_id":{"S":...}}</c>.</summary>
internal sealed record MaintenanceCursor
{
    [JsonPropertyName("request_id"), JsonConverter(typeof(LooseObjectConverter<DynamoStreamValue>))] public DynamoStreamValue? RequestId { get; init; }
}

/// <summary>The OpenAI credential secret.</summary>
internal sealed record InferenceSecret
{
    [JsonPropertyName("api_key"), JsonConverter(typeof(LooseStringConverter))] public string? ApiKey { get; init; }
}

#endregion

#region Stored records

/// <summary>
/// Request record, key <c>request_id</c>, in the requests table. Attributes written at admission are required; the reservation fields
/// are added by the admission transaction and the completion fields by settlement.
/// </summary>
internal sealed record TranslationRequestRecord
{
    [JsonPropertyName("request_id"), JsonRequired] public required string RequestId { get; init; }
    [JsonPropertyName("user_id"), JsonRequired] public required string UserId { get; init; }
    [JsonPropertyName("kind"), JsonRequired] public required TranslationKind Kind { get; init; }
    /// <summary>The quota feature the request is charged to; always <c>translations</c>.</summary>
    [JsonPropertyName("feature"), JsonRequired] public required string Feature { get; init; }
    [JsonPropertyName("state"), JsonRequired] public required TranslationState State { get; init; }
    [JsonPropertyName("revision"), JsonRequired] public required long Revision { get; init; }
    [JsonPropertyName("fingerprint"), JsonRequired] public required string Fingerprint { get; init; }
    [JsonPropertyName("created_at"), JsonRequired] public required long CreatedAt { get; init; }
    [JsonPropertyName("deadline"), JsonRequired] public required long Deadline { get; init; }
    [JsonPropertyName("period_id"), JsonRequired] public required string PeriodId { get; init; }
    [JsonPropertyName("reset_at"), JsonRequired] public required long ResetAt { get; init; }
    [JsonPropertyName("policy_version"), JsonRequired] public required string PolicyVersion { get; init; }
    [JsonPropertyName("model"), JsonRequired] public required string Model { get; init; }
    /// <summary>Absent on records admitted before reasoning effort was configurable.</summary>
    [JsonPropertyName("reasoning_effort")] public string? ReasoningEffort { get; init; }
    [JsonPropertyName("output_tokens"), JsonRequired] public required int OutputTokens { get; init; }
    [JsonPropertyName("delete_after"), JsonRequired] public required long DeleteAfter { get; init; }

    // Usage reservation.
    [JsonPropertyName("quota_key")] public string? QuotaKey { get; init; }
    [JsonPropertyName("release_keys")] public IReadOnlyList<string>? ReleaseKeys { get; init; }
    [JsonPropertyName("settled")] public bool? Settled { get; init; }

    // Settlement.
    [JsonPropertyName("completed_at")] public long? CompletedAt { get; init; }
    [JsonPropertyName("result_expires_at")] public long? ResultExpiresAt { get; init; }
    [JsonPropertyName("tokens")] public TokenCounts? Tokens { get; init; }

    /// <summary>Attributes of earlier schema versions, kept when settlement rewrites the record.</summary>
    [JsonExtensionData] public Dictionary<string, JsonElement>? Legacy { get; init; }
}

/// <summary>Token usage of a settled request; empty when the provider reported none.</summary>
internal sealed record TokenCounts
{
    [JsonPropertyName("input_tokens")] public long? InputTokens { get; init; }
    [JsonPropertyName("output_tokens")] public long? OutputTokens { get; init; }
}

/// <summary>
/// Content record, key <c>request_id</c>, in the contents table: the input until inference, then the result until it expires.
/// <c>input</c> and <c>result</c> are polymorphic: a translation input (<see cref="TranslationInput"/>) and model output, or a
/// prepared exam assessment and its grade, whose shape belongs to the Exams contract. They are stored as raw JSON.
/// </summary>
internal sealed record TranslationContentRecord
{
    [JsonPropertyName("request_id"), JsonRequired] public required string RequestId { get; init; }
    [JsonPropertyName("input")] public JsonElement? Input { get; init; }
    [JsonPropertyName("result")] public JsonElement? Result { get; init; }
    /// <summary>Provenance of an assessment result (Exams contract).</summary>
    [JsonPropertyName("assessment_receipt")] public JsonElement? AssessmentReceipt { get; init; }
    [JsonPropertyName("expires_at"), JsonRequired] public required long ExpiresAt { get; init; }
    [JsonPropertyName("delete_after"), JsonRequired] public required long DeleteAfter { get; init; }
}

/// <summary>The contents-table attributes read by the retention sweep.</summary>
internal sealed record ContentExpiry
{
    [JsonPropertyName("request_id")] public string? RequestId { get; init; }
    [JsonPropertyName("expires_at")] public long? ExpiresAt { get; init; }
}

/// <summary>Projection of a paid account (billing <c>accounts</c> table) read by translation.</summary>
internal sealed record TranslationAccount
{
    [JsonPropertyName("user_id")] public string? UserId { get; init; }
    [JsonPropertyName("state")] public string? State { get; init; }
    [JsonPropertyName("chain_ids")] public IReadOnlyList<string>? ChainIds { get; init; }
    [JsonPropertyName("valid_after")] public long? ValidAfter { get; init; }
    public bool IsActive => State == "active";
}

/// <summary>Projection of a verified subscription chain (billing <c>subscriptions</c> table) read by translation.</summary>
internal sealed record TranslationSubscription
{
    [JsonPropertyName("chain_key")] public string? ChainKey { get; init; }
    [JsonPropertyName("user_id")] public string? UserId { get; init; }
    [JsonPropertyName("status")] public string? Status { get; init; }
    [JsonPropertyName("product_id")] public string? ProductId { get; init; }
    [JsonPropertyName("access_expires_at")] public long? AccessExpiresAt { get; init; }
    [JsonPropertyName("verified_at")] public long? VerifiedAt { get; init; }
    [JsonPropertyName("revision")] public long? Revision { get; init; }
}

#endregion
