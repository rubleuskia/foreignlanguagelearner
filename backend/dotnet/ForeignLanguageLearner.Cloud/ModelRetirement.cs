using System.Net.Http.Headers;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Cloud;

/// <summary>A model of the Models API. <see cref="ShutdownDate"/> is <c>null</c> while the provider has announced no shutdown.</summary>
public sealed record OpenAiModel
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("shutdown_date")] public DateOnly? ShutdownDate { get; init; }
}

internal sealed record OpenAiModelList
{
    [JsonPropertyName("data")] public required IReadOnlyList<OpenAiModel> Data { get; init; }
}

/// <summary>The models a key can use (<c>GET /v1/models</c>). Generates nothing, so it spends no tokens.</summary>
public sealed class OpenAiModels(HttpClient http, string apiKey, TimeSpan? timeout = null)
{
    public async Task<IReadOnlyList<OpenAiModel>> List(CancellationToken cancellation)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, "https://api.openai.com/v1/models");
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", apiKey);
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        deadline.CancelAfter(timeout ?? TimeSpan.FromSeconds(10));
        try
        {
            using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            if (!response.IsSuccessStatusCode)
            {
                var status = (int)response.StatusCode;
                throw new InferenceFailure(reason: InferenceFailureReasons.FromResponse(status, null, null), status: status);
            }
            var list = CloudJson.ReadObject<OpenAiModelList>(await CloudHttp.ReadBounded(response.Content, 4_194_304, deadline.Token));
            return list?.Data ?? throw new InferenceFailure();
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested)
        {
            throw new InferenceFailure(reason: InferenceFailureReason.ProviderError);
        }
        catch (Exception error) when (error is HttpRequestException or IOException)
        {
            throw new InferenceFailure(reason: InferenceFailureReason.ProviderError);
        }
        catch (Exception error) when (error is JsonException or InvalidDataException)
        {
            throw new InferenceFailure();
        }
    }
}

/// <summary>A key and the configured models that run on it.</summary>
public sealed record ModelCheckTarget(string Slot, OpenAiModels Provider, IReadOnlyList<string> Models);

/// <summary>
/// The scheduled check that finds a retiring model before requests fail on it, and a broken key without waiting for a request.
/// Failures use the reasons and so the alarms of real requests, under their own slots <c>check-primary</c> and <c>check-fallback</c>.
/// </summary>
public sealed class ModelRetirementCheck(InferenceTelemetry telemetry, TimeProvider clock)
{
    /// <summary>Checks every target even after a failure of another one. Returns whether all configured models are available.</summary>
    public async Task<bool> Run(IEnumerable<ModelCheckTarget> targets, CancellationToken cancellation)
    {
        var today = DateOnly.FromDateTime(clock.GetUtcNow().UtcDateTime);
        var passed = true;
        foreach (var target in targets)
        {
            IReadOnlyList<OpenAiModel> available;
            try { available = await target.Provider.List(cancellation); }
            catch (InferenceFailure error)
            {
                telemetry.Failure(error, target.Slot, null);
                passed = false;
                continue;
            }
            // Tells a provider that announces no shutdown of our models from one that no longer reports shutdown dates at all.
            var dated = available.Count(model => model.ShutdownDate is not null);
            foreach (var id in target.Models.Distinct(StringComparer.Ordinal))
            {
                if (available.FirstOrDefault(model => model.Id == id) is not { } model)
                {
                    telemetry.Failure(new InferenceFailure(reason: InferenceFailureReason.ModelUnavailable), target.Slot, id);
                    passed = false;
                    continue;
                }
                telemetry.ModelChecked(target.Slot, id, model.ShutdownDate, model.ShutdownDate?.DayNumber - today.DayNumber, dated);
            }
        }
        if (passed) telemetry.ModelCheckPassed();
        return passed;
    }
}
