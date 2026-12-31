using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

/// <summary>
/// The operation records in <c>operations/&lt;id&gt;.json</c>. A record is a journal: it starts as <see cref="OperationQueued"/> and each
/// lifecycle step merges the fields of its typed step record (the records below) into it, so the fields present and their order
/// depend on the steps that ran. The stored document is returned to the panel as it is; that open merge result is the only place
/// where the record is handled as an untyped <see cref="JsonObject"/>. Code that reads a record goes through
/// <see cref="OperationHeader"/> or <see cref="PreparedPlan"/>.
/// </summary>
internal sealed class OperationJournal(string operations)
{
    private const int JournalLimit = 750000;
    private readonly object disk = new();

    /// <summary>Records for the panel, newest first.</summary>
    public JsonArray List(bool all = false)
    {
        lock (disk)
            return new JsonArray(Directory.EnumerateFiles(operations, "*.json").Where(file => Regex.IsMatch(Path.GetFileName(file), @"\A[a-f0-9]{32}\.json\z"))
                .Select(Read).OrderByDescending(job => Required(OperationHeader.Of(job).CreatedAt, "created_at"), StringComparer.Ordinal)
                .Take(all ? int.MaxValue : 60).ToArray());
    }

    public IEnumerable<OperationHeader> Headers(bool all = false) => List(all).OfType<JsonObject>().Select(OperationHeader.Of);

    /// <summary>The stored record, as returned to the panel.</summary>
    public JsonObject Get(string id)
    {
        if (!Regex.IsMatch(id, @"\A[a-f0-9]{32}\z")) throw new ControlError("Операция не найдена.");
        lock (disk)
        {
            var file = File(id);
            if (!System.IO.File.Exists(file)) throw new ControlError("Операция не найдена.");
            return Read(file);
        }
    }

    public PreparedPlan Plan(string id) => PreparedPlan.Of(Get(id));

    public void Create(OperationQueued record)
    {
        lock (disk) Write(File(record.Id), JsonSerializer.SerializeToNode(record)!);
    }

    /// <summary>Merges the fields of a typed step record into the stored record; a field already present keeps its position.</summary>
    public void Update<T>(string id, T step)
    {
        var fields = JsonSerializer.SerializeToNode(step)!.AsObject();
        lock (disk)
        {
            var job = Get(id);
            foreach (var (key, value) in fields) job[key] = value?.DeepClone();
            Write(File(id), job);
        }
    }

    public void Log(string id, string text, int outputLimit)
    {
        lock (disk)
        {
            var message = OperationHeader.Of(Get(id)).Log + ControlMonitoring.Redact(text, outputLimit) + "\n";
            Update(id, new OperationLog(message[^Math.Min(message.Length, JournalLimit)..]));
        }
    }

    /// <summary>Appends a stage mark to the record's <c>phases</c>, so the panel can show which stage of the operation is running
    /// and how long each one took. A stage ends when the next one starts or the operation ends.</summary>
    public void Phase(string id, string phase)
    {
        lock (disk)
        {
            var marks = Get(id).Deserialize<OperationPhases>()?.Phases ?? [];
            Update(id, new OperationPhases([.. marks, new PhaseMark(phase, Stamp())]));
        }
    }

    private string File(string id) => Path.Combine(operations, $"{id}.json");
}

/// <summary>An operation bound to its record: steps of a running operation write through it.</summary>
internal sealed class OperationRun(OperationJournal journal, string id, int outputLimit)
{
    public string Id => id;
    public void Update<T>(T step) => journal.Update(id, step);
    public void Log(string text) => journal.Log(id, text, outputLimit);
    public void Phase(string phase) => journal.Phase(id, phase);
}

#region Read views

/// <summary>The fields of any operation record that the panel logic reads.</summary>
internal sealed record OperationHeader
{
    [JsonPropertyName("id")] public string? Id { get; init; }
    [JsonPropertyName("action")] public string? Action { get; init; }
    [JsonPropertyName("state")] public string? State { get; init; }
    [JsonPropertyName("created_at")] public string? CreatedAt { get; init; }
    [JsonPropertyName("account_id")] public string? AccountId { get; init; }
    [JsonPropertyName("tag")] public string? Tag { get; init; }
    [JsonPropertyName("child_pid")] public int? ChildPid { get; init; }
    [JsonPropertyName("log")] public string? Log { get; init; }

    public static OperationHeader Of(JsonObject record) => record.Deserialize<OperationHeader>()!;
}

/// <summary>A <c>prepare</c> record as read by deployment: <see cref="PlanReady"/> merged over the queued record.</summary>
internal sealed record PreparedPlan
{
    [JsonPropertyName("id")] public string? Id { get; init; }
    [JsonPropertyName("action")] public string? Action { get; init; }
    [JsonPropertyName("state")] public string? State { get; init; }
    [JsonPropertyName("tag")] public string? Tag { get; init; }
    [JsonPropertyName("sha")] public string? Sha { get; init; }
    [JsonPropertyName("account_id")] public string? AccountId { get; init; }
    [JsonPropertyName("region")] public string? Region { get; init; }
    [JsonPropertyName("prepared_at")] public double? PreparedAt { get; init; }
    [JsonPropertyName("config_hash")] public string? ConfigHash { get; init; }
    [JsonPropertyName("artifact_hash")] public string? ArtifactHash { get; init; }
    [JsonPropertyName("baseline")] public IReadOnlyList<StackSnapshot>? Baseline { get; init; }
    [JsonPropertyName("resource_changes")] public IReadOnlyList<ResourceChange>? ResourceChanges { get; init; }

    public static PreparedPlan Of(JsonObject record) => record.Deserialize<PreparedPlan>()!;
}

#endregion

#region Step records

// Each record is merged into the operation record in property order. A property without WhenWritingNull is written even when null:
// such steps deliberately store an explicit null (for example child_pid after a command, warning after a clean deployment).

/// <summary>The initial record of <c>POST /api/{action}</c>, also its response.</summary>
internal sealed record OperationQueued(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("action")] string Action,
    [property: JsonPropertyName("state")] string State,
    [property: JsonPropertyName("created_at")] string CreatedAt,
    [property: JsonPropertyName("account_id")] string? AccountId,
    [property: JsonPropertyName("region")] string? Region,
    [property: JsonPropertyName("tag")] string? Tag,
    [property: JsonPropertyName("log")] string Log);

internal sealed record OperationStarted([property: JsonPropertyName("state")] string State, [property: JsonPropertyName("started_at")] string StartedAt);

internal sealed record OperationState([property: JsonPropertyName("state")] string State);

internal sealed record OperationFailed([property: JsonPropertyName("state")] string State, [property: JsonPropertyName("error")] string Error);

internal sealed record OperationEnded([property: JsonPropertyName("ended_at")] string EndedAt);

/// <summary>Written at startup for a record that was queued or running when the panel stopped.</summary>
internal sealed record OperationInterrupted(
    [property: JsonPropertyName("state")] string State,
    [property: JsonPropertyName("ended_at")] string EndedAt,
    [property: JsonPropertyName("error")] string Error);

internal sealed record OperationLog([property: JsonPropertyName("log")] string Log);

/// <summary>The stages an operation has entered, in order; see <see cref="OperationJournal.Phase"/>. The stage names are the panel's
/// progress vocabulary: refresh, verify, baseline, source, worker, package, synth, review, pause, deploy, checks, resume, probes, evals, timings.</summary>
internal sealed record OperationPhases([property: JsonPropertyName("phases")] IReadOnlyList<PhaseMark>? Phases);

internal sealed record PhaseMark([property: JsonPropertyName("id")] string Id, [property: JsonPropertyName("at")] string At);

/// <summary>The running external command, or null once it exits.</summary>
internal sealed record ChildProcess([property: JsonPropertyName("child_pid")] int? ChildPid);

internal sealed record ReleasesRefreshed(
    [property: JsonPropertyName("tags")] IReadOnlyList<ForeignLanguageLearner.Release.ReleaseTag> Tags,
    [property: JsonPropertyName("state")] string State);

/// <summary>Progress of the API checks; replaced after every probe.</summary>
internal sealed record HealthCheckpoint([property: JsonPropertyName("report")] HealthReport Report);

internal sealed record WorkerImageVerified([property: JsonPropertyName("worker_image")] WorkerImageCheck WorkerImage);

internal sealed record PlanReady
{
    [JsonPropertyName("state")] public string State { get; init; } = "ready";
    [JsonPropertyName("prepared_at")] public required long PreparedAt { get; init; }
    [JsonPropertyName("artifact_hash")] public required string ArtifactHash { get; init; }
    [JsonPropertyName("resource_changes")] public required IReadOnlyList<ResourceChange> ResourceChanges { get; init; }
    [JsonPropertyName("config_hash")] public required string ConfigHash { get; init; }
    [JsonPropertyName("baseline")] public required IReadOnlyList<StackSnapshot> Baseline { get; init; }
    [JsonPropertyName("context")] public required IReadOnlyDictionary<string, string> Context { get; init; }
    [JsonPropertyName("account_id")] public required string AccountId { get; init; }
    [JsonPropertyName("region")] public required string Region { get; init; }
}

internal sealed record DeploymentStarted(
    [property: JsonPropertyName("tag")] string Tag,
    [property: JsonPropertyName("sha")] string Sha,
    [property: JsonPropertyName("plan_id")] string PlanId,
    [property: JsonPropertyName("before")] IReadOnlyList<StackSnapshot> Before);

internal sealed record StacksDeployed([property: JsonPropertyName("deployed")] bool Deployed);

internal sealed record StacksAfterDeployment([property: JsonPropertyName("after")] IReadOnlyList<StackSnapshot> After);

internal sealed record DeploymentOutcome([property: JsonPropertyName("state")] string State, [property: JsonPropertyName("warning")] string? Warning);

#endregion
