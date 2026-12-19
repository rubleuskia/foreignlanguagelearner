using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Cloud;

public sealed record TokenUsage(long InputTokens, long OutputTokens);
public sealed class InferenceFailure(bool uncertain = false, TokenUsage? usage = null) : Exception("Inference failed")
{
    public bool Uncertain { get; } = uncertain;
    public TokenUsage? Usage { get; } = usage;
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
            if (!response.IsSuccessStatusCode) throw new InferenceFailure(uncertain: (int)response.StatusCode >= 500);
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
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested) { throw new InferenceFailure(uncertain: true); }
        catch (Exception error) when (error is HttpRequestException or IOException) { throw new InferenceFailure(uncertain: true); }
        catch (Exception error) when (error is CloudException or JsonException or InvalidDataException or FormatException or InvalidOperationException)
        {
            throw new InferenceFailure(usage: usage);
        }
    }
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
