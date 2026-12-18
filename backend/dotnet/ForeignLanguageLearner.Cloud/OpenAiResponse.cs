using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Cloud;

public sealed record TokenUsage(long InputTokens, long OutputTokens);
public sealed class InferenceFailure(bool uncertain = false, TokenUsage? usage = null) : Exception("Inference failed")
{
    public bool Uncertain { get; } = uncertain;
    public TokenUsage? Usage { get; } = usage;
}

public sealed class OpenAiResponse(HttpClient http, string apiKey, TimeSpan? timeout = null)
{
    public async Task<(JsonElement Result, TokenUsage Usage)> Generate(JsonObject body,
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
            using var document = JsonDocument.Parse(raw);
            var result = document.RootElement;
            var counts = result.Child("usage");
            usage = new TokenUsage(Math.Max(0, counts.Integer("input_tokens") ?? 0), Math.Max(0, counts.Integer("output_tokens") ?? 0));
            if (result.Text("status") != "completed") throw new InferenceFailure(usage: usage);
            var content = result.Array("output").SelectMany(item => item.Array("content")).ToArray();
            if (content.Any(item => item.Text("type") == "refusal")) throw new InferenceFailure(usage: usage);
            var output = string.Concat(content.Where(item => item.Text("type") == "output_text").Select(item => item.Text("text")));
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
