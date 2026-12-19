using System.Net.Http.Json;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// ECS task scale-in protection through the container agent endpoint. The worker protects itself before it may consume work and
/// releases protection when it is idle, so the controller can stop the task without interrupting a claimed job.
/// Protection always carries an expiry: a hung worker can never pin compute forever.
/// </summary>
internal sealed class TaskProtection(HttpClient http, string? agent)
{
    public const int ExpiresInMinutes = 10;
    public static readonly TimeSpan Renewal = TimeSpan.FromMinutes(3);

    public static TaskProtection FromEnvironment(HttpClient http) => new(http, Environment.GetEnvironmentVariable("ECS_AGENT_URI"));

    public Task Enable(CancellationToken cancellation) => Set(true, cancellation);

    public Task Disable(CancellationToken cancellation) => Set(false, cancellation);

    private async Task Set(bool enabled, CancellationToken cancellation)
    {
        if (string.IsNullOrEmpty(agent)) throw new InvalidOperationException("ECS_AGENT_URI is not available; refusing to take work without scale-in protection");
        var body = new TaskProtectionRequest(enabled, enabled ? ExpiresInMinutes : null);
        using var response = await http.PutAsJsonAsync($"{agent.TrimEnd('/')}/task-protection/v1/state", body, cancellation);
        response.EnsureSuccessStatusCode();
        var result = await response.Content.ReadFromJsonAsync<TaskProtectionResponse>(cancellation);
        if (result?.Failed == true) throw new InvalidOperationException("ECS rejected the task protection change");
    }
}
