using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Release;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlApplication(string root, ControlJobs jobs)
{
    private readonly ConcurrentDictionary<string, Cache> cached = new(StringComparer.Ordinal);
    public string Token { get; } = Convert.ToBase64String(System.Security.Cryptography.RandomNumberGenerator.GetBytes(32)).TrimEnd('=').Replace('+', '-').Replace('/', '_');
    public ControlJobs Jobs => jobs;

    public void Invalidate() => cached.Clear();

    public async Task<PanelState> State()
    {
        var records = jobs.List();
        return new PanelState(records, jobs.Active, await Tags(records), jobs.PublicConfig());
    }

    public Task<object> Status() => Cached<object>("status", jobs.PublicConfig() ?? new JsonObject(), async () =>
    {
        try { return await new ControlAws(root, jobs.Configuration()).Status(); }
        catch (Exception error)
        {
            return new StatusUnavailable(jobs.PublicConfig() is not null, $"Нет доступа к AWS: {ControlAws.Safe(error)}. Проверьте вход в локальный профиль.");
        }
    }, 15);

    public Task<ReadinessReport> Readiness() => new ControlAws(root, jobs.Configuration()).Readiness();

    public async Task<object> Read(string kind, Dictionary<string, string> parameters)
    {
        var config = jobs.Configuration();
        var result = await Cached<object>(kind + ":" + JsonSerializer.Serialize(parameters.OrderBy(field => field.Key)), config.Raw, async () =>
        {
            try
            {
                var monitor = new ControlMonitoring(config, new ControlAws(root, config));
                var now = DateTimeOffset.UtcNow;
                if (kind == "costs") return await monitor.Costs(now);
                var discovery = await Discovery(config);
                return kind switch
                {
                    "storage" => await monitor.Storage(discovery, parameters.GetValueOrDefault("bucket"), parameters.GetValueOrDefault("cursor"), parameters.GetValueOrDefault("prefix") ?? ""),
                    "alignment" => await monitor.Alignment(discovery, Integer(parameters, "days", 30), now),
                    "errors" => await monitor.Errors(discovery, parameters.GetValueOrDefault("group"), parameters.GetValueOrDefault("cursor"), Integer(parameters, "hours", 24), now),
                    "sync-reports" => await ControlSyncReports.Read(new ControlAws(root, config), discovery, Integer(parameters, "days", 30), now),
                    "feedback" => await ControlFeedback.Read(new ControlAws(root, config), discovery),
                    "deployment" => await ControlDeployment.Summary(root, config, discovery, jobs.List(), await Tags(jobs.List()), parameters.GetValueOrDefault("tag")),
                    _ => throw new ControlError("Неизвестный раздел диагностики."),
                };
            }
            catch (Exception error)
            {
                return new SectionUnavailable(Stamp(), $"Данные недоступны: {ControlAws.Safe(error)}.");
            }
        }, kind == "costs" ? 900 : 15);
        // Triage is local and changes with each click, so it is merged after the cached AWS read.
        return result is SyncReportsView reports ? reports.WithTriage(jobs.Triage.Load()) : result;
    }

    public async Task<FeedbackAnswered> AnswerFeedback(FeedbackAnswer answer)
    {
        var config = jobs.Configuration();
        var saved = await ControlFeedback.Answer(new ControlAws(root, config), await Discovery(config), answer, DateTimeOffset.UtcNow);
        // The next read must not return the message as pending from the cache.
        foreach (var key in cached.Keys.Where(key => key.Contains(":feedback:", StringComparison.Ordinal))) cached.TryRemove(key, out _);
        return saved;
    }

    public async Task<(ControlConfig Config, Discovery Discovery, IReadOnlyList<ApiRoute> Routes)> DescribeApi()
    {
        var config = jobs.Configuration();
        var discovery = await Discovery(config);
        var routes = await Cached("api-routes", config.Raw, () => new ControlMonitoring(config, new ControlAws(root, config)).Routes(discovery), 30);
        return (config, discovery, routes);
    }

    public async Task<ProfileList> Profiles()
    {
        try
        {
            var value = await ExternalCommand.Run(root, "aws", ["configure", "list-profiles"]);
            return new ProfileList(value.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries));
        }
        catch (Exception) { return new ProfileList([]); }
    }

    private Task<Discovery> Discovery(ControlConfig config) => Cached("discovery", config.Raw, () => new ControlMonitoring(config, new ControlAws(root, config)).Discover(), 30);

    private async Task<IReadOnlyList<ReleaseTag>> Tags(JsonArray records)
    {
        var refreshed = records.OfType<JsonObject>().Select(OperationHeader.Of).FirstOrDefault(row => row is { Action: "refresh", State: "passed" });
        var key = refreshed is null ? "" : Required(refreshed.Id, "id");
        return await Cached<IReadOnlyList<ReleaseTag>>("release-tags:" + key, new JsonObject(), async () => await jobs.Releases.List(), 30);
    }

    /// <summary>Caches immutable panel results per configuration. Results reporting an unavailable source expire within 15 seconds.
    /// Mutable open documents (<see cref="JsonObject"/>) are cloned on the way in and out.</summary>
    private async Task<T> Cached<T>(string key, JsonObject config, Func<Task<T>> collect, int ttl) where T : class
    {
        key = $"{Digest(config)}:{key}";
        if (cached.Count > 64)
            foreach (var old in cached.OrderBy(pair => pair.Value.Timestamp).Take(cached.Count - 64)) cached.TryRemove(old.Key, out _);
        var record = cached.GetOrAdd(key, _ => new Cache());
        await record.Gate.WaitAsync();
        try
        {
            var effective = Unavailable(record.Value) ? Math.Min(ttl, 15) : ttl;
            if (record.Value is T value && Stopwatch.GetElapsedTime(record.Timestamp).TotalSeconds < effective) return Copy(value);
            record.Value = Copy(await collect());
            record.Timestamp = Stopwatch.GetTimestamp();
            return Copy((T)record.Value);
        }
        finally { record.Gate.Release(); }
    }

    private static T Copy<T>(T value) => value is JsonNode node ? (T)(object)node.DeepClone() : value;

    private static bool Unavailable(object? value) => value switch
    {
        IPanelSection section => !section.Available,
        JsonObject document => document["available"]?.GetValue<bool>() == false,
        _ => false,
    };

    private static int Integer(Dictionary<string, string> parameters, string key, int fallback) =>
        !parameters.TryGetValue(key, out var value) ? fallback : int.TryParse(value, out var number) ? number : throw new ControlError("Некорректный период.");

    private sealed class Cache
    {
        public readonly SemaphoreSlim Gate = new(1, 1);
        public object? Value;
        public long Timestamp;
    }
}

/// <summary><c>/api/state</c>. Operation records and the saved configuration are open documents (see <see cref="ControlJobs"/> and
/// <see cref="ControlConfig.Raw"/>).</summary>
internal sealed record PanelState(
    [property: JsonPropertyName("jobs")] JsonArray Jobs,
    [property: JsonPropertyName("active")] string? Active,
    [property: JsonPropertyName("tags")] IReadOnlyList<ReleaseTag> Tags,
    [property: JsonPropertyName("configuration")] JsonObject? Configuration);

/// <summary><c>/api/status</c> when AWS cannot be reached.</summary>
internal sealed record StatusUnavailable(
    [property: JsonPropertyName("configured")] bool Configured,
    [property: JsonPropertyName("error"), JsonPropertyOrder(2)] string Error) : IPanelSection
{
    [JsonPropertyName("available"), JsonPropertyOrder(1)] public bool Available => false;
}

/// <summary>A monitoring section whose data could not be collected.</summary>
internal sealed record SectionUnavailable(
    [property: JsonPropertyName("checked_at")] string CheckedAt,
    [property: JsonPropertyName("error")] string Error) : IPanelSection
{
    [JsonPropertyName("available"), JsonPropertyOrder(-1)] public bool Available => false;
}

internal sealed record ProfileList([property: JsonPropertyName("profiles")] IReadOnlyList<string> Profiles);
