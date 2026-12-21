namespace ForeignLanguageLearner.Cloud;

/// <summary>Outbound HTTP shared by the cloud services: no redirects and size-bounded response bodies.</summary>
public static class CloudHttp
{
    public static HttpClient CreateClient() => new(new HttpClientHandler { AllowAutoRedirect = false });

    public static async Task<byte[]> ReadBounded(HttpContent content, int maximumBytes, CancellationToken cancellation)
    {
        if (content.Headers.ContentLength > maximumBytes) throw new InvalidDataException("Provider response exceeds the maximum size");
        await using var stream = await content.ReadAsStreamAsync(cancellation);
        using var output = new MemoryStream();
        var buffer = new byte[8192];
        int read;
        while ((read = await stream.ReadAsync(buffer, cancellation)) > 0)
        {
            if (output.Length + read > maximumBytes) throw new InvalidDataException("Provider response exceeds the maximum size");
            output.Write(buffer, 0, read);
        }
        return output.ToArray();
    }
}
