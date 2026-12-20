using System.Collections.Concurrent;
using System.Diagnostics;
using System.Formats.Tar;
using System.Text;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

// The parts a release operation is built from. ControlJobs.Prepare and ControlJobs.Deploy only order these steps; each class owns the
// files, commands and record fields of its own part.

/// <summary>Runs external commands of an operation: the command line and the tail of its output go to the record's log, and the
/// running process id is kept in <c>child_pid</c> so a restarted panel refuses to start over a live child.</summary>
internal sealed class OperationCommands(OperationRun run)
{
    public const int OutputLimit = 500000;

    public async Task Execute(string cwd, string[] arguments, IReadOnlyDictionary<string, string?>? environment = null, bool fullOutput = false, int timeout = 1200)
    {
        var start = new ProcessStartInfo(arguments[0]) { WorkingDirectory = cwd, RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false };
        foreach (var argument in arguments.Skip(1)) start.ArgumentList.Add(argument);
        foreach (var (key, value) in environment ?? new Dictionary<string, string?>())
        {
            if (value is null) start.Environment.Remove(key);
            else start.Environment[key] = value;
        }
        run.Log($"→ {Path.GetFileName(arguments[0])} {string.Join(' ', arguments.Skip(1).Take(2))}");
        using var process = Process.Start(start) ?? throw new ControlError("Не удалось запустить команду.");
        run.Update(new ChildProcess(process.Id));
        var pending = new ConcurrentQueue<string>();
        var output = Pump(process.StandardOutput, pending);
        var errors = Pump(process.StandardError, pending);
        using var streaming = new CancellationTokenSource();
        var flusher = Stream(pending, streaming.Token);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(timeout));
        var expired = false;
        try { await process.WaitForExitAsync(deadline.Token); }
        catch (OperationCanceledException)
        {
            expired = true;
            try { process.Kill(entireProcessTree: true); }
            catch (InvalidOperationException) { }
            await process.WaitForExitAsync();
        }
        finally { run.Update(new ChildProcess(null)); }
        var total = await output + await errors;
        await streaming.CancelAsync();
        await flusher;
        Flush(pending);
        if (expired) throw new ControlError("Превышено время операции. Проверьте состояние AWS перед повтором.");
        if (fullOutput && total > OutputLimit) throw new ControlError("Изменений слишком много для просмотра. План требует ручной проверки.");
        if (process.ExitCode != 0) throw new ControlError("Команда завершилась с ошибкой. Подробности в журнале.");
    }

    /// <summary>Queues the lines of one output stream for <see cref="Stream"/> and returns the number of characters read.</summary>
    private static async Task<long> Pump(StreamReader source, ConcurrentQueue<string> pending)
    {
        var total = 0L;
        while (await source.ReadLineAsync() is { } line)
        {
            total += line.Length + 1;
            pending.Enqueue(line);
        }
        return total;
    }

    /// <summary>Writes queued output to the record's log about once a second while the command runs, so a long CDK deployment shows
    /// its progress in the panel as it happens instead of after it exits. The journal keeps the tail of the log.</summary>
    private async Task Stream(ConcurrentQueue<string> pending, CancellationToken stop)
    {
        while (!stop.IsCancellationRequested)
        {
            try { await Task.Delay(TimeSpan.FromSeconds(1), stop); }
            catch (OperationCanceledException) { }
            Flush(pending);
        }
    }

    /// <summary>Appends queued lines to the log in chunks below the redaction limit of <see cref="OperationJournal.Log"/>.</summary>
    private void Flush(ConcurrentQueue<string> pending)
    {
        var chunk = new StringBuilder();
        while (pending.TryDequeue(out var line))
        {
            if (chunk.Length > 0 && chunk.Length + line.Length + 1 > OutputLimit)
            {
                run.Log(chunk.ToString());
                chunk.Clear();
            }
            if (chunk.Length > 0) chunk.Append('\n');
            chunk.Append(line);
        }
        if (chunk.Length > 0) run.Log(chunk.ToString());
    }

    /// <summary>The environment of release tooling: only the configured profile, never ambient credentials.</summary>
    internal static Dictionary<string, string?> EnvironmentFor(ControlConfig config) => new()
    {
        ["AWS_ACCESS_KEY_ID"] = null, ["AWS_SECRET_ACCESS_KEY"] = null, ["AWS_SESSION_TOKEN"] = null, ["AWS_SECURITY_TOKEN"] = null,
        ["AWS_WEB_IDENTITY_TOKEN_FILE"] = null, ["AWS_ROLE_ARN"] = null, ["AWS_ROLE_SESSION_NAME"] = null, ["AWS_PROFILE"] = config.Profile,
        ["AWS_REGION"] = ControlConfig.Region, ["AWS_DEFAULT_REGION"] = ControlConfig.Region, ["CDK_DEFAULT_ACCOUNT"] = config.Account,
        ["CDK_DEFAULT_REGION"] = ControlConfig.Region, ["CI"] = "true", ["NO_COLOR"] = "1",
    };
}

/// <summary>The private plan directory of a prepared release, <c>plans/&lt;id&gt;</c>: the tag's source tree, build artifacts and the
/// synthesized cloud assembly.</summary>
internal sealed class PlanWorkspace
{
    private PlanWorkspace(string area)
    {
        Area = area;
        Source = Path.Combine(area, "source");
    }

    public string Area { get; }
    public string Source { get; }
    public string Assembly => Path.Combine(Area, "assembly");
    public string CdkRoot => Path.Combine(Source, "infra/alignment");
    public bool Contains(string file) => File.Exists(Path.Combine(Source, file));

    /// <summary>Creates the plan directory and extracts the tag's tree from git into it.</summary>
    public static async Task<PlanWorkspace> Extract(OperationCommands commands, string plans, string id, string root, string sha)
    {
        var workspace = new PlanWorkspace(ControlJobs.PrivateDirectory(ControlDeployment.Inside(plans, id)));
        ControlJobs.PrivateDirectory(workspace.Source);
        var archive = Path.Combine(workspace.Area, "source.tar");
        await commands.Execute(root, ["git", "archive", "--format=tar", "--output", archive, sha]);
        TarFile.ExtractToDirectory(archive, workspace.Source, overwriteFiles: false);
        File.Delete(archive);
        return workspace;
    }

    public static PlanWorkspace Open(string plans, string id) => new(ControlDeployment.Inside(plans, id));
}

/// <summary>Builds the deployment assets of a release (Lambda packages, Apple roots, policy) into the plan directory and records their
/// paths in the CDK context.</summary>
internal sealed class ReleasePackager(OperationCommands commands, ControlConfig config, Dictionary<string, string> context, PlanWorkspace workspace)
{
    private const string ReleaseProject = "tools/deployment/dotnet/ForeignLanguageLearner.Release";
    private const string Infrastructure = "infra/dotnet/ForeignLanguageLearner.Infrastructure";
    private readonly List<string> buildArgs = [];
    private readonly Dictionary<string, string?> environment = OperationCommands.EnvironmentFor(config);

    private bool IncludesAlignment => config.AudioEnabled || config.PaidAudioEnabled;
    private bool Component(string name) => workspace.Contains($"backend/dotnet/ForeignLanguageLearner.{name}/ForeignLanguageLearner.{name}.csproj");

    public async Task Package()
    {
        RequireSupportedTag();
        context["stage"] = "prod";
        if (config.IsOperator) buildArgs.AddRange(["--mode", "operator"]);
        else CopySubscriptionInputs();
        CopyBenchmark();
        if (NeedsPythonBuild()) await PackagePython();
        if (config.IsOperator && Component("PrivateCloud")) await Zip("operator");
        if (!config.IsOperator && Component("Billing")) await Zip("billing", buildArgs);
        if (config.IncludesTranslation && Component("Translation")) await Zip("translation");
        if (IncludesAlignment && Component("Alignment")) await Zip("alignment");
    }

    private void RequireSupportedTag()
    {
        var dotnetCdk = workspace.Contains($"{Infrastructure}/CloudAssembly.cs");
        if (!dotnetCdk && !workspace.Contains("infra/alignment/bin/cloud.ts")) throw new ControlError("Этот тег не содержит поддерживаемый облачный бэкенд.");
        if (config.IsOperator && !(dotnetCdk ? workspace.Contains($"{Infrastructure}/OperatorStack.cs") : workspace.Contains("infra/alignment/bin/operator.ts")))
            throw new ControlError("Этот тег ещё не содержит первый этап.");
    }

    private void CopySubscriptionInputs()
    {
        var roots = ControlJobs.PrivateDirectory(Path.Combine(workspace.Area, "roots"));
        foreach (var file in Directory.EnumerateFiles(config.AppleRoots!, "*.cer")) File.Copy(file, Path.Combine(roots, Path.GetFileName(file)));
        var policy = Path.Combine(workspace.Area, "policy.json");
        File.Copy(config.PolicyFile!, policy);
        context["cloudPolicy"] = policy;
        buildArgs.AddRange(["--apple-roots", roots]);
        foreach (var hash in config.RootSha256) buildArgs.AddRange(["--root-sha256", hash]);
    }

    private void CopyBenchmark()
    {
        if (!IncludesAlignment || config.AlignmentBenchmarkFile is not { } legacy || !File.Exists(legacy)) return;
        var file = Path.Combine(workspace.Area, "benchmark.json");
        File.Copy(legacy, file);
        context["alignmentBenchmarkReport"] = file;
    }

    /// <summary>Historical release archives must be built using the tooling recorded in that tag.</summary>
    private bool NeedsPythonBuild() =>
        (IncludesAlignment && !workspace.Contains("backend/dotnet/ForeignLanguageLearner.Alignment/AlignmentApi.cs")) ||
        (config.IsOperator ? !Component("PrivateCloud") : !Component("Billing") || (config.IncludesTranslation && !Component("Translation")));

    private async Task PackagePython()
    {
        context["cloudAsset"] = Path.Combine(workspace.Area, "lambda");
        string[] command;
        if (workspace.Contains($"{ReleaseProject}/PythonCloudPackage.cs"))
            command = ["dotnet", "run", "--project", ReleaseProject, "--", "package-python-cloud", "--python", "python3"];
        else if (workspace.Contains("scripts/build-cloud.py")) command = ["python3", Path.Combine(workspace.Source, "scripts/build-cloud.py")];
        else throw new ControlError("Этот тег не содержит сборщик облачного бэкенда.");
        await commands.Execute(workspace.Source, [.. command, "--output", context["cloudAsset"], .. buildArgs], environment);
    }

    private async Task Zip(string name, IEnumerable<string>? additional = null)
    {
        var path = Path.Combine(workspace.Area, $"{name}.zip");
        context[$"{name}Asset"] = path;
        await commands.Execute(workspace.Source, ["dotnet", "run", "--project", ReleaseProject, "--", $"package-{name}", "--output", path, .. additional ?? []], environment);
    }
}

/// <summary>The CDK app of a release tag in <c>infra/alignment</c>: installs its toolchain, synthesizes and reviews the plan, deploys it.</summary>
internal sealed class CdkApp(OperationCommands commands, ControlConfig config, PlanWorkspace workspace)
{
    private readonly Dictionary<string, string?> environment = OperationCommands.EnvironmentFor(config);
    private string Cdk => Path.Combine(workspace.CdkRoot, "node_modules/.bin/cdk");

    /// <summary>Installs the tag's CDK toolchain and synthesizes the expected prod stacks into the plan's cloud assembly.</summary>
    public async Task<Dictionary<string, CdkArtifact>> Synthesize(IReadOnlyDictionary<string, string> context)
    {
        await commands.Execute(workspace.CdkRoot, ["npm", "ci", "--ignore-scripts", "--no-audit", "--no-fund"], environment);
        var entry = config.IsOperator ? "operator" : "cloud";
        var app = workspace.Contains("infra/dotnet/ForeignLanguageLearner.Infrastructure/CloudAssembly.cs")
            ? $"dotnet run --project ../dotnet/ForeignLanguageLearner.Infrastructure -- {entry}" : $"node_modules/.bin/ts-node bin/{entry}.ts";
        await commands.Execute(workspace.CdkRoot, [Cdk, "--app", app, "synth", "--all", "--lookups=false", "--output", workspace.Assembly,
            .. context.OrderBy(field => field.Key, StringComparer.Ordinal).SelectMany(field => new[] { "--context", $"{field.Key}={field.Value}" })], environment);
        return ControlDeployment.Assembly(config, workspace.Assembly);
    }

    /// <summary>Logs the full CDK diff and returns the resource-level changes against the deployed templates, also saved as
    /// <c>resource-changes.json</c>.</summary>
    public async Task<List<ResourceChange>> Review(ControlAws aws, Dictionary<string, CdkArtifact> stacks, IReadOnlyList<StackSnapshot> baseline)
    {
        await commands.Execute(workspace.CdkRoot, [Cdk, "--app", workspace.Assembly, "diff", "--all", "--no-change-set", "--profile", config.Profile], environment, fullOutput: true);
        var changes = await ControlDeployment.PreparedChanges(aws, workspace.Assembly, stacks, baseline);
        Write(Path.Combine(workspace.Area, "resource-changes.json"), System.Text.Json.JsonSerializer.SerializeToNode(changes)!);
        return changes;
    }

    public Task Deploy(string outputs, string tag, string sha, string operation) =>
        commands.Execute(workspace.CdkRoot, [Cdk, "--app", workspace.Assembly, "deploy", "--all", "--profile", config.Profile,
            "--require-approval", "never", "--rollback", "--outputs-file", outputs,
            "--tags", $"ControlReleaseTag={tag}", "--tags", $"ControlRevision={sha}", "--tags", $"ControlOperation={operation}"], environment, timeout: 3600);
}

/// <summary>The account state a release is prepared against: the stacks must be deployable and, in operator mode, CDK must be
/// bootstrapped and the audio worker gets two Stockholm availability zones.</summary>
internal static class ReleaseBaseline
{
    public static async Task<List<StackSnapshot>> Capture(ControlAws aws, ControlConfig config, Dictionary<string, string> context)
    {
        var snapshot = await aws.Snapshot();
        ControlAws.RequireDeployable(snapshot);
        if (config.IsOperator)
        {
            await aws.Bootstrap();
            if (config.AudioEnabled) context["workerAvailabilityZones"] = string.Join(',', await WorkerZones(aws));
        }
        if (snapshot.Any(row => row.Status != "NOT_DEPLOYED" && !config.ExpectedStacks().Contains(row.Name)))
            throw new ControlError("Конфигурация исключает уже развёрнутый стек. Верните его в состав релиза.");
        return snapshot;
    }

    private static async Task<string[]> WorkerZones(ControlAws aws)
    {
        var zones = await aws.Cli.Json<AvailabilityZones>("ec2", "describe-availability-zones", "--filters", "Name=state,Values=available");
        var selected = (zones.Zones ?? []).Where(row => (row.ZoneType ?? "availability-zone") == "availability-zone")
            .Select(row => Required(row.ZoneName, "ZoneName")).Where(zone => Regex.IsMatch(zone, @"\Aeu-north-1[a-z]\z")).Order(StringComparer.Ordinal).Take(2).ToArray();
        return selected.Length == 2 ? selected : throw new ControlError("Для аудио нужны две доступные зоны Стокгольма.");
    }

    /// <summary>The snapshot before deployment; it must still be the one the plan was prepared against.</summary>
    public static async Task<List<StackSnapshot>> Unchanged(ControlAws aws, PreparedPlan plan)
    {
        var before = await aws.Snapshot();
        ControlAws.RequireDeployable(before);
        if (Digest(before) != Digest(plan.Baseline ?? [])) throw new ControlError("Prod изменился после подготовки. Подготовьте новый план.");
        return before;
    }
}

/// <summary>The audio worker image a release needs: a tag with a .NET worker requires an image that declares its contract.</summary>
internal static class WorkerImageRequirement
{
    public static async Task Check(OperationRun run, ControlAws aws, ControlConfig config, PlanWorkspace workspace)
    {
        var current = workspace.Contains("backend/dotnet/ForeignLanguageLearner.Alignment/AlignmentWorker.cs");
        // Tags before the worker got its own project kept it in the operator Lambda project.
        var bookDotnet = workspace.Contains("backend/dotnet/ForeignLanguageLearner.Books/BookWorker.cs") ||
            workspace.Contains("backend/dotnet/ForeignLanguageLearner.PrivateCloud/Books/BookWorker.cs");
        var historicalBook = workspace.Contains("backend/book_alignment/api.py");
        if ((!config.AudioEnabled && !config.PaidAudioEnabled) || (!current && !bookDotnet && !historicalBook)) return;
        var image = await aws.Worker(config.AudioEnabled);
        var contracts = image.Contracts.ToHashSet(StringComparer.Ordinal);
        if (config.AudioEnabled && bookDotnet && !contracts.Contains("book-worker-dotnet-v1") ||
            current && !contracts.Contains("alignment-worker-dotnet-v1"))
            throw new ControlError("Для выбранной версии нужен образ .NET worker. Соберите его командой alignment-image и укажите digest.");
        run.Update(new WorkerImageVerified(image));
    }
}

/// <summary>Maintenance mode around a deployment of the book worker: admission is paused durably and the cluster drained before any
/// task definition changes, the service is forced back to zero after CloudFormation (a rollback may restore an always-on worker), and
/// admission resumes only after a fully verified deployment. Without the audio worker every step is a no-op.</summary>
internal sealed class MaintenanceWindow
{
    private readonly OperationRun run;
    private readonly ControlWorkerGate? gate;

    private MaintenanceWindow(OperationRun run, ControlWorkerGate? gate)
    {
        this.run = run;
        this.gate = gate;
    }

    public static async Task<MaintenanceWindow> Open(OperationRun run, ControlAws aws, ControlConfig config)
    {
        var window = new MaintenanceWindow(run, config.AudioEnabled ? await ControlWorkerGate.Find(aws) : null);
        if (window.gate is { } gate)
        {
            await gate.Pause();
            run.Log("Приём задач обработчика книг поставлен на паузу.");
            await gate.Drain(run.Log, CancellationToken.None);
            run.Log("В кластере обработчика нет задач, можно обновлять.");
        }
        return window;
    }

    public async Task Around(Func<Task> deployment)
    {
        try { await deployment(); }
        finally
        {
            if (gate is not null && await gate.Settle()) run.Log("Сервис обработчика книг принудительно возвращён к нулю задач.");
        }
    }

    public async Task Close(bool verified)
    {
        if (gate is null) return;
        if (verified && await gate.Tasks() == 0)
        {
            await gate.Resume();
            run.Log("Приём задач обработчика книг возобновлён.");
        }
        else run.Log("Приём задач обработчика книг остаётся на паузе до ручной проверки.");
    }
}
