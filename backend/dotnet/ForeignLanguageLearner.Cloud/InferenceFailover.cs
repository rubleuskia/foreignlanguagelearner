using System.Text.Json;
using System.Text.Json.Serialization;

namespace ForeignLanguageLearner.Cloud;

/// <summary>
/// The OpenAI credential secret: <c>{"api_key": ..., "fallback_api_key": ..., "fallback_model": ...}</c>. The fallback key should
/// belong to another OpenAI project, so a revoked key, an exhausted budget or a rate limit of the primary project does not reach it.
/// The fallback model defaults to the cheapest supported model.
/// </summary>
public sealed record InferenceCredentials(string ApiKey, string? FallbackApiKey, string FallbackModel)
{
    public const string DefaultFallbackModel = "gpt-6-luna";

    public static InferenceCredentials Parse(string secret)
    {
        var raw = CloudJson.ReadObject<InferenceSecret>(System.Text.Encoding.UTF8.GetBytes(secret)) ?? throw new InvalidDataException("Invalid inference credential");
        var key = Key(raw.ApiKey) ?? throw new InvalidDataException("Missing inference credential");
        var fallback = Key(raw.FallbackApiKey);
        var model = raw.FallbackModel ?? DefaultFallbackModel;
        if (!TranslationProtocol.ModelReasoning.ContainsKey(model)) throw new InvalidDataException("Unsupported fallback model");
        return new InferenceCredentials(key, fallback == key ? null : fallback, model);

        static string? Key(string? value) => value is null ? null :
            value.Length > 0 && value.Trim() == value ? value : throw new InvalidDataException("Invalid inference credential");
    }

    private sealed record InferenceSecret
    {
        [JsonPropertyName("api_key"), JsonConverter(typeof(LooseStringConverter))] public string? ApiKey { get; init; }
        [JsonPropertyName("fallback_api_key"), JsonConverter(typeof(LooseStringConverter))] public string? FallbackApiKey { get; init; }
        [JsonPropertyName("fallback_model"), JsonConverter(typeof(LooseStringConverter))] public string? FallbackModel { get; init; }
    }
}

/// <summary>
/// Calls the primary key and, when it fails for a reason of the key, its project or its model
/// (<see cref="InferenceFailureReasons.AllowsFallback"/>), repeats the request once on the fallback key with the fallback model,
/// or with its own model when <c>keepModel</c> is set.
/// Every failed attempt and every fallback answer is written as a CloudWatch embedded metric (namespace <see cref="Namespace"/>), so
/// alarms see a revoked key or an exhausted budget even though the request itself settles normally.
/// </summary>
public sealed class InferenceFailover(OpenAiResponse primary, OpenAiResponse? fallback, string fallbackModel, InferenceTelemetry telemetry)
{
    public const string Namespace = "FLL/Inference";

    public async Task<(JsonElement Result, TokenUsage Usage)> Generate<TBody>(TBody body, Func<JsonElement, JsonElement> validate,
        CancellationToken cancellation, bool keepModel = false) where TBody : notnull
    {
        var model = ModelOf(body);
        try { return await primary.Generate<object>(body, validate, cancellation); }
        catch (InferenceFailure error)
        {
            telemetry.Failure(error, "primary", model);
            if (fallback is null || !error.Reason.AllowsFallback()) throw;
        }
        object degraded = keepModel ? body : Degrade(body, fallbackModel);
        var degradedModel = ModelOf(degraded);
        try
        {
            var answer = await fallback.Generate<object>(degraded, validate, cancellation);
            telemetry.FallbackServed(degradedModel);
            return answer;
        }
        catch (InferenceFailure error)
        {
            telemetry.Failure(error, "fallback", degradedModel);
            throw;
        }
    }

    /// <summary>The request for the fallback model: a Responses API body gets the model and its cheapest reasoning effort; another body
    /// (an exam assessment template) is sent unchanged.</summary>
    public static object Degrade(object body, string model) => body is OpenAiRequest request
        ? request with { Model = model, Reasoning = new OpenAiReasoning(TranslationProtocol.DefaultEffort(model)) }
        : body;

    private static string? ModelOf(object body) => body is OpenAiRequest request ? request.Model : null;
}

/// <summary>Structured log lines in CloudWatch embedded metric format. <paramref name="service"/> is the <c>Service</c> dimension that
/// separates the stacks sharing the namespace.</summary>
public sealed class InferenceTelemetry(string service, Action<string> write, TimeProvider? clock = null)
{
    private readonly TimeProvider clock = clock ?? TimeProvider.System;

    /// <summary>Metric <c>ProviderFailure</c> with the dimension sets <c>[Service, Reason]</c> and <c>[Service, Slot]</c>.</summary>
    public void Failure(InferenceFailure error, string slot, string? model) => write(JsonSerializer.Serialize(new Dictionary<string, object?>
    {
        ["_aws"] = Metadata("ProviderFailure", ["Service", "Reason"], ["Service", "Slot"]),
        ["event"] = "provider_failure", ["Service"] = service, ["Reason"] = error.Reason.Name(), ["Slot"] = slot, ["model"] = model,
        ["http_status"] = error.Status, ["uncertain"] = error.Uncertain, ["ProviderFailure"] = 1,
    }));

    /// <summary>Metric <c>FallbackServed</c> with the dimension set <c>[Service]</c>: a request answered by the fallback key.</summary>
    public void FallbackServed(string? model) => write(JsonSerializer.Serialize(new Dictionary<string, object?>
    {
        ["_aws"] = Metadata("FallbackServed", ["Service"]),
        ["event"] = "provider_fallback_served", ["Service"] = service, ["model"] = model, ["FallbackServed"] = 1,
    }));

    /// <summary>A configured model the scheduled check found. Metric <c>ModelDaysLeft</c> with the dimension set <c>[Service]</c> only when
    /// a shutdown is announced; <paramref name="datedModels"/> counts the models of the key's list that carry a shutdown date.</summary>
    public void ModelChecked(string slot, string model, DateOnly? shutdown, int? daysLeft, int datedModels)
    {
        var line = new Dictionary<string, object?>
        {
            ["event"] = "model_checked", ["Service"] = service, ["Slot"] = slot, ["model"] = model, ["shutdown_date"] = shutdown,
            ["dated_models"] = datedModels,
        };
        if (daysLeft is { } days)
        {
            line["_aws"] = Metadata("ModelDaysLeft", ["Service"]);
            line["ModelDaysLeft"] = days;
        }
        write(JsonSerializer.Serialize(line));
    }

    /// <summary>Metric <c>ModelCheckPassed</c> with the dimension set <c>[Service]</c>: every configured model is available to its key.</summary>
    public void ModelCheckPassed() => write(JsonSerializer.Serialize(new Dictionary<string, object?>
    {
        ["_aws"] = Metadata("ModelCheckPassed", ["Service"]),
        ["event"] = "model_check_passed", ["Service"] = service, ["ModelCheckPassed"] = 1,
    }));

    private object Metadata(string metric, params string[][] dimensions) => new
    {
        Timestamp = clock.GetUtcNow().ToUnixTimeMilliseconds(),
        CloudWatchMetrics = new[]
        {
            new { Namespace = InferenceFailover.Namespace, Dimensions = dimensions, Metrics = new[] { new { Name = metric, Unit = "Count" } } },
        },
    };
}
