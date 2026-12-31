using System.Diagnostics;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Release;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

/// <summary>Runs panel operations one at a time and keeps their records in <c>operations/&lt;id&gt;.json</c> (see <see cref="OperationJournal"/>).
/// <see cref="Prepare"/> and <see cref="Deploy"/> are short sequences of the release steps in <c>ControlRelease.cs</c>.</summary>
internal sealed class ControlJobs
{
    private readonly string root;
    private readonly string operations;
    private readonly string plans;
    private readonly string configuration;
    private readonly OperationJournal journal;
    private readonly ControlEvals evals;
    private readonly SemaphoreSlim busy = new(1, 1);
    public CloudReleases Releases { get; }
    public SyncReportTriage Triage { get; }
    public volatile string? Active;

    public ControlJobs(string root, string directory)
    {
        this.root = root;
        configuration = Path.Combine(directory, "config.json");
        operations = PrivateDirectory(Path.Combine(directory, "operations"));
        plans = PrivateDirectory(Path.Combine(directory, "plans"));
        journal = new OperationJournal(operations);
        evals = new ControlEvals(root, directory);
        Releases = new CloudReleases(root);
        Triage = new SyncReportTriage(directory);
        foreach (var job in journal.Headers(all: true))
            if (job.State is "queued" or "running")
                journal.Update(Required(job.Id, "id"), new OperationInterrupted("interrupted", Stamp(),
                    "Панель была остановлена. Проверьте состояние AWS перед повторным запуском."));
    }

    public JsonObject? PublicConfig() => File.Exists(configuration) ? Read(configuration) : null;
    public ControlConfig Configuration() => ControlConfig.Validate(PublicConfig() ?? throw new ControlError("Откройте настройки и укажите проект и профиль AWS."));
    public void SaveConfig(JsonObject value)
    {
        if (!busy.Wait(0)) throw new ControlError("Дождитесь окончания текущей операции.");
        try { Write(configuration, ControlConfig.Validate(value).Raw); }
        finally { busy.Release(); }
    }

    /// <summary>Operation records for the panel, newest first.</summary>
    public JsonArray List(bool all = false) => journal.List(all);

    public OperationQueued Start(string action, OperationRequest body)
    {
        if (!busy.Wait(0)) throw new ControlError("Уже выполняется операция. Дождитесь её завершения.");
        var id = Guid.NewGuid().ToString("N");
        try
        {
            RequireNoLiveChild();
            if (action is not ("refresh" or "prepare" or "deploy" or "tests" or "evals")) throw new ControlError("Неизвестная операция.");
            var config = action == "refresh" ? null : Configuration();
            PreparedPlan? plan = null;
            if (action == "deploy")
            {
                plan = journal.Plan(Required(body.PlanId.Value, "plan_id"));
                ControlDeployment.ValidatePlan(plans, plan, config!, body, Now);
            }
            var mode = body.Mode.Value ?? "smoke";
            if (action == "tests" && mode == "inference" && body.Confirm.Value != "2")
                throw new ControlError("Подтвердите до двух платных запросов вводом числа 2.");
            if (action == "tests" && mode is not ("smoke" or "inference")) throw new ControlError("Неизвестный набор тестов.");
            if (action == "evals") ControlEvals.Validate(body);
            var job = new OperationQueued(id, action, "queued", Stamp(), config?.Account, config is not null ? ControlConfig.Region : null,
                body.Tag.Value ?? plan?.Tag, "");
            journal.Create(job);
            Active = id;
            _ = Task.Run(() => Perform(new OperationRun(journal, id, OperationCommands.OutputLimit), action, body, config));
            return job;
        }
        catch { busy.Release(); throw; }
    }

    private void RequireNoLiveChild()
    {
        foreach (var operation in journal.Headers(all: true))
        {
            if (operation.ChildPid is not { } pid) continue;
            try
            {
                using var child = Process.GetProcessById(pid);
                if (!child.HasExited) throw new ControlError("Дочерний процесс предыдущей операции ещё работает.");
            }
            catch (ArgumentException) { }
        }
    }

    private async Task Perform(OperationRun run, string action, OperationRequest body, ControlConfig? config)
    {
        try
        {
            run.Update(new OperationStarted("running", Stamp()));
            if (action == "refresh")
            {
                run.Phase("refresh");
                run.Update(new ReleasesRefreshed(await Releases.Refresh(), "passed"));
            }
            else if (action == "prepare") await Prepare(run, config!, body);
            else if (action == "deploy") await Deploy(run, config!, body);
            else if (action == "evals") await evals.Run(run, config!, body);
            else
            {
                run.Phase("probes");
                var report = await ControlHealth.Run(config!, await new ControlAws(root, config!).Snapshot(), body.Mode.Value ?? "smoke",
                    value => run.Update(new HealthCheckpoint(value)));
                run.Update(new OperationState(Required(report.State, "state")));
            }
        }
        catch (Exception error) { run.Update(new OperationFailed("failed", ControlAws.Safe(error))); }
        finally
        {
            try { run.Update(new OperationEnded(Stamp())); }
            finally { Active = null; busy.Release(); }
        }
    }

    private async Task Prepare(OperationRun run, ControlConfig config, OperationRequest body)
    {
        var commands = new OperationCommands(run);
        var context = config.DeploymentContext();
        run.Phase("verify");
        var release = await Releases.Verify(Required(body.Tag.Value, "tag"));
        run.Update(release);
        var aws = new ControlAws(root, config);
        run.Phase("baseline");
        var baseline = await ReleaseBaseline.Capture(aws, config, context);
        run.Phase("source");
        var workspace = await PlanWorkspace.Extract(commands, plans, run.Id, root, release.Sha);
        run.Phase("worker");
        await WorkerImageRequirement.Check(run, aws, config, workspace);
        run.Phase("package");
        await new ReleasePackager(commands, config, context, workspace).Package();
        var cdk = new CdkApp(commands, config, workspace);
        run.Phase("synth");
        var stacks = await cdk.Synthesize(context);
        run.Phase("review");
        var changes = await cdk.Review(aws, stacks, baseline);
        run.Update(new PlanReady
        {
            PreparedAt = Now, ArtifactHash = ControlDeployment.TreeDigest(workspace.Area), ResourceChanges = changes, ConfigHash = Digest(config.Raw),
            Baseline = baseline, Context = context, AccountId = config.Account, Region = ControlConfig.Region,
        });
    }

    private async Task Deploy(OperationRun run, ControlConfig config, OperationRequest body)
    {
        var plan = journal.Plan(Required(body.PlanId.Value, "plan_id"));
        ControlDeployment.ValidatePlan(plans, plan, config, body, Now);
        var (planId, tag, sha) = (Required(plan.Id, "id"), Required(plan.Tag, "tag"), Required(plan.Sha, "sha"));
        run.Phase("verify");
        if ((await Releases.Verify(tag)).Sha != sha) throw new ControlError("Ревизия тега изменилась.");
        var aws = new ControlAws(root, config);
        run.Phase("baseline");
        var before = await ReleaseBaseline.Unchanged(aws, plan);
        var workspace = PlanWorkspace.Open(plans, planId);
        run.Phase("worker");
        await WorkerImageRequirement.Check(run, aws, config, workspace);
        journal.Update(planId, new OperationState("consumed"));
        run.Update(new DeploymentStarted(tag, sha, planId, before));
        run.Phase("pause");
        var window = await MaintenanceWindow.Open(run, aws, config);
        run.Phase("deploy");
        await window.Around(() => new CdkApp(new OperationCommands(run), config, workspace)
            .Deploy(Path.Combine(operations, $"{run.Id}.outputs.json"), tag, sha, run.Id));
        run.Update(new StacksDeployed(true));
        await Verify(run, aws, config, window, tag, sha);
    }

    /// <summary>Checks the deployed stacks: smoke API checks and the release marks on every expected stack. Only a fully verified
    /// deployment passes and reopens the book worker; anything else, including an unavailable check, ends as a warning.</summary>
    private static async Task Verify(OperationRun run, ControlAws aws, ControlConfig config, MaintenanceWindow window, string tag, string sha)
    {
        try
        {
            run.Phase("checks");
            var after = await aws.Snapshot();
            run.Update(new StacksAfterDeployment(after));
            var report = await ControlHealth.Run(config, after, "smoke", value => run.Update(new HealthCheckpoint(value)));
            var marked = after.Where(row => config.ExpectedStacks().Contains(row.Name))
                .All(row => row.Tags.GetValueOrDefault("ControlRevision") == sha && row.Tags.GetValueOrDefault("ControlReleaseTag") == tag);
            var good = report.State == "passed" && marked;
            run.Phase("resume");
            await window.Close(good);
            run.Update(new DeploymentOutcome(good ? "passed" : "warning", good ? null : "CDK завершил деплой, но проверки или метки версии требуют внимания."));
        }
        catch (Exception error)
        {
            run.Update(new DeploymentOutcome("warning", $"CDK завершил деплой. Итоговые проверки недоступны: {ControlAws.Safe(error)}"));
        }
    }

    internal static string PrivateDirectory(string path)
    {
        if (OperatingSystem.IsWindows()) Directory.CreateDirectory(path);
        else Directory.CreateDirectory(path, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        return Path.GetFullPath(path);
    }

    private static long Now => DateTimeOffset.UtcNow.ToUnixTimeSeconds();
}

/// <summary>The body of <c>POST /api/operations/{action}</c>. Unknown fields are ignored; a non-string value reads as absent.</summary>
internal sealed record OperationRequest
{
    [JsonPropertyName("plan_id")] public Lenient<string> PlanId { get; init; }
    [JsonPropertyName("tag")] public Lenient<string> Tag { get; init; }
    [JsonPropertyName("mode")] public Lenient<string> Mode { get; init; }
    /// <summary>The model of an <c>evals</c> run.</summary>
    [JsonPropertyName("model")] public Lenient<string> Model { get; init; }
    [JsonPropertyName("confirm")] public Lenient<string> Confirm { get; init; }
}
