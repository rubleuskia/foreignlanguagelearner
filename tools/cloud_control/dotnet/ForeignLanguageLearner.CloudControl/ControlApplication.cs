using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Release;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlApplication(string root, ControlJobs jobs)
{
    private readonly ConcurrentDictionary<string, Cache> cached = new(StringComparer.Ordinal);
    public string Token { get; } = Convert.ToBase64String(System.Security.Cryptography.RandomNumberGenerator.GetBytes(32)).TrimEnd('=').Replace('+', '-').Replace('/', '_');
    public ControlJobs Jobs => jobs;

    public void Invalidate() => cached.Clear();

    public async Task<JsonObject> State()
    {
        var records = jobs.List();
        return new JsonObject { ["jobs"] = records, ["active"] = jobs.Active, ["tags"] = await Tags(records), ["configuration"] = jobs.PublicConfig() };
    }

    public Task<JsonObject> Status() => Cached("status", jobs.PublicConfig() ?? new JsonObject(), async () =>
    {
        try { return await new ControlAws(root, jobs.Configuration()).Status(); }
        catch (Exception error) { return new JsonObject { ["configured"] = jobs.PublicConfig() is not null, ["available"] = false,
            ["error"] = $"Нет доступа к AWS: {ControlAws.Safe(error)}. Проверьте вход в локальный профиль." }; }
    }, 15);

    public Task<JsonObject> Readiness() => new ControlAws(root, jobs.Configuration()).Readiness();

    public async Task<JsonObject> Read(string kind, Dictionary<string, string> parameters)
    {
        var config = jobs.Configuration();
        return await Cached(kind + ":" + JsonSerializer.Serialize(parameters.OrderBy(field => field.Key)), config.Raw, async () =>
        {
            try
            {
                var monitor = new ControlMonitoring(config, new ControlAws(root, config));
                JsonObject result;
                var now = DateTimeOffset.UtcNow;
                if (kind == "costs") result = await monitor.Costs(now);
                else
                {
                    var discovery = await Discovery(config);
                    result = kind switch
                    {
                        "storage" => await monitor.Storage(discovery, parameters.GetValueOrDefault("bucket"), parameters.GetValueOrDefault("cursor"), parameters.GetValueOrDefault("prefix") ?? ""),
                        "alignment" => await monitor.Alignment(discovery, Integer(parameters, "days", 30), now),
                        "errors" => await monitor.Errors(discovery, parameters.GetValueOrDefault("group"), parameters.GetValueOrDefault("cursor"), Integer(parameters, "hours", 24), now),
                        "deployment" => await ControlDeployment.Summary(root, config, discovery, jobs.List(), await Tags(jobs.List()), parameters.GetValueOrDefault("tag")),
                        _ => throw new ControlError("Неизвестный раздел диагностики."),
                    };
                }
                if (!result.ContainsKey("available")) result["available"] = true;
                return result;
            }
            catch (Exception error)
            {
                return new JsonObject { ["available"] = false, ["checked_at"] = Stamp(), ["error"] = $"Данные недоступны: {ControlAws.Safe(error)}." };
            }
        }, kind == "costs" ? 900 : 15);
    }

    public async Task<(ControlConfig Config, JsonObject Discovery, JsonArray Routes)> DescribeApi()
    {
        var config = jobs.Configuration();
        var discovery = await Discovery(config);
        var result = await Cached("api-routes", config.Raw, async () => new JsonObject
        {
            ["routes"] = await new ControlMonitoring(config, new ControlAws(root, config)).Routes(discovery),
        }, 30);
        return (config, discovery, Array(result, "routes"));
    }

    public async Task<JsonObject> Profiles()
    {
        try
        {
            var value = await ExternalCommand.Run(root, "aws", ["configure", "list-profiles"]);
            return new JsonObject { ["profiles"] = JsonSerializer.SerializeToNode(value.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)) };
        }
        catch (Exception) { return new JsonObject { ["profiles"] = new JsonArray() }; }
    }

    private Task<JsonObject> Discovery(ControlConfig config) => Cached("discovery", config.Raw, () => new ControlMonitoring(config, new ControlAws(root, config)).Discover(), 30);

    private async Task<JsonArray> Tags(JsonArray records)
    {
        var refreshed = records.OfType<JsonObject>().FirstOrDefault(row => Maybe(row, "action") == "refresh" && Maybe(row, "state") == "passed");
        var key = refreshed is null ? "" : Value(refreshed, "id");
        return Detached(await Cached("release-tags:" + key, new JsonObject(), async () => new JsonObject { ["tags"] = await jobs.Releases.List() }, 30), "tags");
    }

    private async Task<JsonObject> Cached(string key, JsonObject config, Func<Task<JsonObject>> collect, int ttl)
    {
        key = $"{Digest(config)}:{key}";
        if (cached.Count > 64)
            foreach (var old in cached.OrderBy(pair => pair.Value.Timestamp).Take(cached.Count - 64)) cached.TryRemove(old.Key, out _);
        var record = cached.GetOrAdd(key, _ => new Cache());
        await record.Gate.WaitAsync();
        try
        {
            var effective = record.Value?["available"]?.GetValue<bool>() == false ? Math.Min(ttl, 15) : ttl;
            if (record.Value is not null && Stopwatch.GetElapsedTime(record.Timestamp).TotalSeconds < effective) return record.Value.DeepClone().AsObject();
            record.Value = await collect();
            record.Timestamp = Stopwatch.GetTimestamp();
            return record.Value.DeepClone().AsObject();
        }
        finally { record.Gate.Release(); }
    }

    private static int Integer(Dictionary<string, string> parameters, string key, int fallback) =>
        !parameters.TryGetValue(key, out var value) ? fallback : int.TryParse(value, out var number) ? number : throw new ControlError("Некорректный период.");

    private sealed class Cache
    {
        public readonly SemaphoreSlim Gate = new(1, 1);
        public JsonObject? Value;
        public long Timestamp;
    }
}
