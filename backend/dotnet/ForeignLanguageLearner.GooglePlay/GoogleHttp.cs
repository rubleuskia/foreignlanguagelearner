using System.Text.Json;

namespace ForeignLanguageLearner.GooglePlay;

/// <summary>One bounded request to Google. Any failure to get an answer is <c>GOOGLE_STATUS_UNAVAILABLE</c>.</summary>
internal static class GoogleHttp
{
    private const int MaximumBytes = 1024 * 1024;

    public static async Task<T> Send<T>(HttpClient http, Func<HttpRequestMessage> create, Func<HttpResponseMessage, CancellationToken, Task<T>> read,
        CancellationToken cancellation)
    {
        using var request = create();
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        deadline.CancelAfter(TimeSpan.FromSeconds(10));
        try
        {
            using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            return await read(response, deadline.Token);
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested) { throw GooglePlayException.Unavailable(); }
        catch (Exception error) when (error is HttpRequestException or IOException or JsonException or InvalidDataException or FormatException)
        {
            throw GooglePlayException.Unavailable();
        }
    }

    public static async Task<T> Read<T>(HttpResponseMessage response, CancellationToken cancellation) where T : class =>
        CloudJson.ReadObject<T>(await CloudHttp.ReadBounded(response.Content, MaximumBytes, cancellation)) ?? throw new JsonException("The answer is not an object");
}
