using System.Text.Json.Nodes;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

/// <summary>
/// Maintenance gate for the scale-to-zero book worker. A deployment pauses admission durably, waits until the worker cluster has no
/// task at all, deploys, forces the old service back to zero if CloudFormation rolled back, and resumes admission only after success.
/// </summary>
internal sealed class ControlWorkerGate(ControlAws aws, string table, string cluster, string service, string? scalableTarget)
{
    private const string Key = """{"owner":{"S":"control"},"job_id":{"S":"book-worker"}}""";
    public static readonly TimeSpan DrainLimit = TimeSpan.FromHours(2);

    public static async Task<ControlWorkerGate?> Find(ControlAws aws)
    {
        if (await aws.Stack(ControlConfig.OperatorAlignment) is null) return null;
        var resources = await aws.Resources(ControlConfig.OperatorAlignment);
        string? Physical(string type, string prefix) => resources.FirstOrDefault(row => Maybe(row, "ResourceType") == type &&
            Value(row, "LogicalResourceId").StartsWith(prefix, StringComparison.Ordinal)) is { } row ? Maybe(row, "PhysicalResourceId") : null;
        var table = Physical("AWS::DynamoDB::Table", "BooksRequests");
        var cluster = Physical("AWS::ECS::Cluster", "WorkerCluster");
        var service = Physical("AWS::ECS::Service", "BooksWorkers");
        if (table is null || cluster is null || service is null) throw new ControlError("Не найдены таблица, кластер или сервис обработчика книг.");
        return new(aws, table, cluster, service, Physical("AWS::ApplicationAutoScaling::ScalableTarget", "BooksWorkers"));
    }

    public Task Pause() => Admission(paused: true);

    public Task Resume() => Admission(paused: false);

    private Task Admission(bool paused) => aws.Cli.Run("dynamodb", "update-item", "--table-name", table, "--key", Key,
        "--update-expression", paused ? "SET paused=:paused, revision=if_not_exists(revision, :zero) + :one"
            : "SET paused=:paused, failed_launches=:zero, revision=if_not_exists(revision, :zero) + :one",
        "--expression-attribute-values", new JsonObject
        {
            [":paused"] = new JsonObject { ["BOOL"] = paused }, [":zero"] = new JsonObject { ["N"] = "0" }, [":one"] = new JsonObject { ["N"] = "1" },
        }.ToJsonString());

    /// <summary>Running plus pending tasks of the whole worker cluster, one-shot tasks included.</summary>
    public async Task<int> Tasks()
    {
        var listed = await aws.Cli.Json("ecs", "list-tasks", "--cluster", cluster, "--desired-status", "RUNNING");
        var described = await aws.Cli.Json("ecs", "describe-services", "--cluster", cluster, "--services", service);
        var current = Objects(described, "services").Single();
        var own = (current["runningCount"]?.GetValue<int>() ?? 0) + (current["pendingCount"]?.GetValue<int>() ?? 0);
        return Math.Max(Array(listed, "taskArns").Count, own);
    }

    public async Task Drain(Action<string> log, CancellationToken cancellation)
    {
        var deadline = DateTimeOffset.UtcNow + DrainLimit;
        while (true)
        {
            var tasks = await Tasks();
            if (tasks == 0) return;
            if (DateTimeOffset.UtcNow > deadline)
                throw new ControlError("Обработчик книг не освободился за два часа. Приём остаётся на паузе; разберитесь с активной задачей.");
            log($"Ожидание завершения активной обработки: задач в кластере {tasks}.");
            await Task.Delay(TimeSpan.FromSeconds(30), cancellation);
        }
    }

    /// <summary>
    /// After a deployment the service must sit at zero while admission is paused. A CloudFormation rollback can restore an older template
    /// with a desired count or minimum capacity of 1; this puts the service back to zero and freezes any restored scaling target.
    /// </summary>
    public async Task<bool> Settle()
    {
        var corrected = false;
        if (scalableTarget is not null && await StillExists())
        {
            await aws.Cli.Run("application-autoscaling", "register-scalable-target", "--service-namespace", "ecs",
                "--scalable-dimension", "ecs:service:DesiredCount", "--resource-id", ResourceId, "--min-capacity", "0", "--max-capacity", "0",
                "--suspended-state", "DynamicScalingInSuspended=true,DynamicScalingOutSuspended=true,ScheduledScalingSuspended=true");
            corrected = true;
        }
        var described = await aws.Cli.Json("ecs", "describe-services", "--cluster", cluster, "--services", service);
        if ((Objects(described, "services").Single()["desiredCount"]?.GetValue<int>() ?? 0) > 0)
        {
            await aws.Cli.Run("ecs", "update-service", "--cluster", cluster, "--service", service, "--desired-count", "0");
            corrected = true;
        }
        return corrected;
    }

    private string ResourceId => $"service/{cluster}/{service.Split('/')[^1]}";

    private async Task<bool> StillExists()
    {
        var response = await aws.Cli.Json("application-autoscaling", "describe-scalable-targets", "--service-namespace", "ecs",
            "--resource-ids", ResourceId);
        return Array(response, "ScalableTargets").Count > 0;
    }
}
