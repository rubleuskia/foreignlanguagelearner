using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Cloud;

public sealed record TokenUsage(long InputTokens, long OutputTokens);
/// <summary>Why a provider call failed. The wire names are the <c>Reason</c> dimension of the inference metrics.</summary>
public enum InferenceFailureReason
{
    /// <summary>The call completed but its output was refused, incomplete or failed validation.</summary>
    InvalidOutput,
    /// <summary>401/403: the key was revoked, deleted or lacks access to the project.</summary>
    Unauthorized,
    /// <summary>429 <c>insufficient_quota</c>: credits are exhausted or the project budget was reached.</summary>
    QuotaExhausted,
    /// <summary>Any other 429: request or token rate limit.</summary>
    RateLimited,
    /// <summary>404 or <c>model_not_found</c>: the model was retired or is not available to the key.</summary>
    ModelUnavailable,
    /// <summary>Another 4xx (or a redirect): the provider rejected the request itself.</summary>
    Rejected,
    /// <summary>5xx, a timeout or a transport error: the provider may have processed the request.</summary>
    ProviderError,
    /// <summary>The credential could not be read, so no request was sent.</summary>
    CredentialUnavailable,
}

public static class InferenceFailureReasons
{
    public static string Name(this InferenceFailureReason reason) => reason switch
    {
        InferenceFailureReason.InvalidOutput => "invalid_output",
        InferenceFailureReason.Unauthorized => "unauthorized",
        InferenceFailureReason.QuotaExhausted => "quota_exhausted",
        InferenceFailureReason.RateLimited => "rate_limited",
        InferenceFailureReason.ModelUnavailable => "model_unavailable",
        InferenceFailureReason.Rejected => "rejected",
        InferenceFailureReason.ProviderError => "provider_error",
        _ => "credential_unavailable",
    };

    /// <summary>Failures of the key, its project or its model rather than of the request: another key and model may still succeed,
    /// and the failed attempt was not processed, so retrying it on the fallback cannot duplicate work.</summary>
    public static bool AllowsFallback(this InferenceFailureReason reason) => reason is InferenceFailureReason.Unauthorized or
        InferenceFailureReason.QuotaExhausted or InferenceFailureReason.RateLimited or InferenceFailureReason.ModelUnavailable or
        InferenceFailureReason.CredentialUnavailable;

    /// <summary>The reason of a non-success provider response from its status and the <c>error.code</c>/<c>error.type</c> of its body.</summary>
    public static InferenceFailureReason FromResponse(int status, string? code, string? type) => status switch
    {
        401 or 403 => InferenceFailureReason.Unauthorized,
        429 when code == "insufficient_quota" || type == "insufficient_quota" => InferenceFailureReason.QuotaExhausted,
        429 => InferenceFailureReason.RateLimited,
        404 => InferenceFailureReason.ModelUnavailable,
        >= 500 => InferenceFailureReason.ProviderError,
        _ when code == "model_not_found" => InferenceFailureReason.ModelUnavailable,
        _ => InferenceFailureReason.Rejected,
    };
}

public sealed class InferenceFailure(bool uncertain = false, TokenUsage? usage = null,
    InferenceFailureReason reason = InferenceFailureReason.InvalidOutput, int? status = null) : Exception($"Inference failed: {reason.Name()}")
{
    public bool Uncertain { get; } = uncertain;
    public TokenUsage? Usage { get; } = usage;
    public InferenceFailureReason Reason { get; } = reason;
    /// <summary>The provider's HTTP status, when it answered.</summary>
    public int? Status { get; } = status;
}

public sealed class OpenAiResponse(HttpClient http, string apiKey, TimeSpan? timeout = null)
{
    /// <summary>Calls the Responses API with <paramref name="body"/>, sent in canonical JSON, and returns the structured output after
    /// <paramref name="validate"/>. The output is passed as raw JSON: its shape is defined by the request's JSON schema, which differs
    /// between callers (translation kinds, exam assessment contracts).</summary>
    public async Task<(JsonElement Result, TokenUsage Usage)> Generate<TBody>(TBody body,
        Func<JsonElement, JsonElement> validate, CancellationToken cancellation)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, "https://api.openai.com/v1/responses")
        {
            Content = new StringContent(CanonicalJson.Serialize(JsonSerializer.SerializeToElement(body)), Encoding.UTF8, "application/json"),
        };
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", apiKey);
        request.Headers.ConnectionClose = true;
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        deadline.CancelAfter(timeout ?? TimeSpan.FromSeconds(45));
        TokenUsage? usage = null;
        try
        {
            using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            if (!response.IsSuccessStatusCode)
            {
                var status = (int)response.StatusCode;
                var error = await ReadError(response.Content, deadline.Token);
                var reason = InferenceFailureReasons.FromResponse(status, error?.Code, error?.Type);
                throw new InferenceFailure(uncertain: reason == InferenceFailureReason.ProviderError, reason: reason, status: status);
            }
            var raw = await CloudHttp.ReadBounded(response.Content, 131_072, deadline.Token);
            var result = CloudJson.ReadObject<OpenAiResult>(raw) ?? new OpenAiResult();
            usage = new TokenUsage(Math.Max(0, result.Usage?.InputTokens ?? 0), Math.Max(0, result.Usage?.OutputTokens ?? 0));
            if (result.Status != "completed") throw new InferenceFailure(usage: usage);
            var content = (result.Output ?? []).SelectMany(item => item?.Content ?? []).ToArray();
            if (content.Any(item => item?.Type == "refusal")) throw new InferenceFailure(usage: usage);
            var output = string.Concat(content.Where(item => item?.Type == "output_text").Select(item => item!.Text));
            using var parsed = JsonDocument.Parse(output);
            return (validate(parsed.RootElement).Clone(), usage);
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested)
        {
            throw new InferenceFailure(uncertain: true, reason: InferenceFailureReason.ProviderError);
        }
        catch (Exception error) when (error is HttpRequestException or IOException)
        {
            throw new InferenceFailure(uncertain: true, reason: InferenceFailureReason.ProviderError);
        }
        catch (Exception error) when (error is CloudException or JsonException or InvalidDataException or FormatException or InvalidOperationException)
        {
            throw new InferenceFailure(usage: usage);
        }
    }

    /// <summary>The <c>error</c> object of a failed response, or <c>null</c> when the body is not the documented error shape.</summary>
    private static async Task<OpenAiError?> ReadError(HttpContent content, CancellationToken cancellation)
    {
        try { return CloudJson.ReadObject<OpenAiErrorBody>(await CloudHttp.ReadBounded(content, 16_384, cancellation))?.Error; }
        catch (Exception error) when (error is JsonException or InvalidDataException or IOException or HttpRequestException) { return null; }
    }
}

internal sealed record OpenAiErrorBody
{
    [JsonPropertyName("error"), JsonConverter(typeof(LooseObjectConverter<OpenAiError>))] public OpenAiError? Error { get; init; }
}

internal sealed record OpenAiError
{
    [JsonPropertyName("code"), JsonConverter(typeof(LooseStringConverter))] public string? Code { get; init; }
    [JsonPropertyName("type"), JsonConverter(typeof(LooseStringConverter))] public string? Type { get; init; }
}

/// <summary>The fields of a Responses API result that the client reads.</summary>
internal sealed record OpenAiResult
{
    [JsonPropertyName("status"), JsonConverter(typeof(LooseStringConverter))] public string? Status { get; init; }
    [JsonPropertyName("usage"), JsonConverter(typeof(LooseObjectConverter<OpenAiUsage>))] public OpenAiUsage? Usage { get; init; }
    [JsonPropertyName("output"), JsonConverter(typeof(LooseListConverter<OpenAiOutputItem>))] public IReadOnlyList<OpenAiOutputItem?>? Output { get; init; }
}

internal sealed record OpenAiUsage
{
    [JsonPropertyName("input_tokens"), JsonConverter(typeof(LooseInt64Converter))] public long? InputTokens { get; init; }
    [JsonPropertyName("output_tokens"), JsonConverter(typeof(LooseInt64Converter))] public long? OutputTokens { get; init; }
}

internal sealed record OpenAiOutputItem
{
    [JsonPropertyName("content"), JsonConverter(typeof(LooseListConverter<OpenAiContent>))] public IReadOnlyList<OpenAiContent?>? Content { get; init; }
}

internal sealed record OpenAiContent
{
    [JsonPropertyName("type"), JsonConverter(typeof(LooseStringConverter))] public string? Type { get; init; }
    [JsonPropertyName("text"), JsonConverter(typeof(LooseStringConverter))] public string? Text { get; init; }
}

/// <summary>Request body of the Responses API with a strict JSON schema output.</summary>
public sealed record OpenAiRequest
{
    [JsonPropertyName("model")] public required string Model { get; init; }
    [JsonPropertyName("store")] public bool Store { get; init; }
    [JsonPropertyName("max_output_tokens")] public required int MaxOutputTokens { get; init; }
    [JsonPropertyName("reasoning")] public required OpenAiReasoning Reasoning { get; init; }
    [JsonPropertyName("instructions")] public required string Instructions { get; init; }
    /// <summary>The user input, itself serialized JSON.</summary>
    [JsonPropertyName("input")] public required string Input { get; init; }
    [JsonPropertyName("text")] public required OpenAiText Text { get; init; }
}

public sealed record OpenAiReasoning([property: JsonPropertyName("effort")] string Effort);

public sealed record OpenAiText([property: JsonPropertyName("format")] OpenAiTextFormat Format);

public sealed record OpenAiTextFormat
{
    [JsonPropertyName("type")] public string Type { get; init; } = "json_schema";
    [JsonPropertyName("strict")] public bool Strict { get; init; } = true;
    [JsonPropertyName("name")] public required string Name { get; init; }
    [JsonPropertyName("schema")] public required JsonSchemaNode Schema { get; init; }
}
