using System.Diagnostics;
using System.Formats.Tar;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Release;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlJobs
{
    private const int OutputLimit = 500000;
    private const int JournalLimit = 750000;
    private readonly string root;
    private readonly string directory;
    private readonly string operations;
    private readonly string plans;
    private readonly string configuration;
    private readonly SemaphoreSlim busy = new(1, 1);
    private readonly object disk = new();
    public CloudReleases Releases { get; }
    public volatile string? Active;

    public ControlJobs(string root, string directory)
    {
        this.root = root;
        this.directory = directory;
        configuration = Path.Combine(directory, "config.json");
        operations = PrivateDirectory(Path.Combine(directory, "operations"));
        plans = PrivateDirectory(Path.Combine(directory, "plans"));
        Releases = new CloudReleases(root);
        foreach (var job in List(all: true).OfType<JsonObject>())
            if (Maybe(job, "state") is "queued" or "running")
                Update(Value(job, "id"), new JsonObject
                {
                    ["state"] = "interrupted", ["ended_at"] = Stamp(),
                    ["error"] = "Панель была остановлена. Проверьте состояние AWS перед повторным запуском.",
                });
    }

    public JsonObject? PublicConfig() => File.Exists(configuration) ? Read(configuration) : null;
    public ControlConfig Configuration() => ControlConfig.Validate(PublicConfig() ?? throw new ControlError("Откройте настройки и укажите проект и профиль AWS."));
    public void SaveConfig(JsonObject value)
    {
        if (!busy.Wait(0)) throw new ControlError("Дождитесь окончания текущей операции.");
        try { Write(configuration, ControlConfig.Validate(value).Raw); }
        finally { busy.Release(); }
    }

    public JsonArray List(bool all = false)
    {
        lock (disk)
            return new JsonArray(Directory.EnumerateFiles(operations, "*.json").Where(file => Regex.IsMatch(Path.GetFileName(file), @"\A[a-f0-9]{32}\.json\z"))
                .Select(Read).OrderByDescending(job => Value(job, "created_at"), StringComparer.Ordinal).Take(all ? int.MaxValue : 60).ToArray());
    }

    public JsonObject Get(string id)
    {
        if (!Regex.IsMatch(id, @"\A[a-f0-9]{32}\z")) throw new ControlError("Операция не найдена.");
        lock (disk)
        {
            var file = Path.Combine(operations, $"{id}.json");
            if (!File.Exists(file)) throw new ControlError("Операция не найдена.");
            return Read(file);
        }
    }

    public JsonObject Start(string action, JsonObject body)
    {
        if (!busy.Wait(0)) throw new ControlError("Уже выполняется операция. Дождитесь её завершения.");
        var id = Guid.NewGuid().ToString("N");
        try
        {
            foreach (var operation in List(all: true).OfType<JsonObject>())
            {
                if (operation["child_pid"]?.GetValue<int>() is not { } pid) continue;
                try
                {
                    using var child = Process.GetProcessById(pid);
                    if (!child.HasExited) throw new ControlError("Дочерний процесс предыдущей операции ещё работает.");
                }
                catch (ArgumentException) { }
            }
            if (action is not ("refresh" or "prepare" or "deploy" or "tests")) throw new ControlError("Неизвестная операция.");
            var config = action == "refresh" ? null : Configuration();
            JsonObject? plan = null;
            if (action == "deploy")
            {
                plan = Get(Value(body, "plan_id"));
                ControlDeployment.ValidatePlan(plans, plan, config!, body, Now);
            }
            var mode = Maybe(body, "mode") ?? "smoke";
            if (action == "tests" && mode == "inference" && Maybe(body, "confirm") != "2")
                throw new ControlError("Подтвердите до двух платных запросов вводом числа 2.");
            if (action == "tests" && mode is not ("smoke" or "inference")) throw new ControlError("Неизвестный набор тестов.");
            var job = new JsonObject
            {
                ["id"] = id, ["action"] = action, ["state"] = "queued", ["created_at"] = Stamp(),
                ["account_id"] = config?.Account, ["region"] = config is not null ? ControlConfig.Region : null,
                ["tag"] = Maybe(body, "tag") ?? (plan is not null ? Maybe(plan, "tag") : null), ["log"] = "",
            };
            lock (disk) Write(Path.Combine(operations, $"{id}.json"), job);
            Active = id;
            _ = Task.Run(() => Perform(id, action, body, config));
            return job;
        }
        catch { busy.Release(); throw; }
    }

    private async Task Perform(string id, string action, JsonObject body, ControlConfig? config)
    {
        try
        {
            Update(id, new JsonObject { ["state"] = "running", ["started_at"] = Stamp() });
            if (action == "refresh") Update(id, new JsonObject { ["tags"] = await Releases.Refresh(), ["state"] = "passed" });
            else if (action == "prepare") await Prepare(id, config!, body);
            else if (action == "deploy") await Deploy(id, config!, body);
            else
            {
                var report = await ControlHealth.Run(config!, await new ControlAws(root, config!).Snapshot(), Maybe(body, "mode") ?? "smoke",
                    value => Update(id, new JsonObject { ["report"] = value.DeepClone() }));
                Update(id, new JsonObject { ["state"] = Value(report, "state") });
            }
        }
        catch (Exception error) { Update(id, new JsonObject { ["state"] = "failed", ["error"] = ControlAws.Safe(error) }); }
        finally
        {
            try { Update(id, new JsonObject { ["ended_at"] = Stamp() }); }
            finally { Active = null; busy.Release(); }
        }
    }

    private async Task Prepare(string id, ControlConfig config, JsonObject body)
    {
        var context = config.DeploymentContext();
        var release = await Releases.Verify(Value(body, "tag"));
        Update(id, release);
        var aws = new ControlAws(root, config);
        var snapshot = await aws.Snapshot();
        ControlAws.RequireDeployable(snapshot);
        if (config.IsOperator)
        {
            await aws.Bootstrap();
            if (config.AudioEnabled)
            {
                var zones = await aws.Cli.Json("ec2", "describe-availability-zones", "--filters", "Name=state,Values=available");
                var selected = Objects(zones, "AvailabilityZones").Where(row => (Maybe(row, "ZoneType") ?? "availability-zone") == "availability-zone")
                    .Select(row => Value(row, "ZoneName")).Where(zone => Regex.IsMatch(zone, @"\Aeu-north-1[a-z]\z")).Order(StringComparer.Ordinal).Take(2).ToArray();
                if (selected.Length != 2) throw new ControlError("Для аудио нужны две доступные зоны Стокгольма.");
                context["workerAvailabilityZones"] = string.Join(',', selected);
            }
        }
        if (snapshot.OfType<JsonObject>().Any(row => Value(row, "status") != "NOT_DEPLOYED" && !config.ExpectedStacks().Contains(Value(row, "name"))))
            throw new ControlError("Конфигурация исключает уже развёрнутый стек. Верните его в состав релиза.");
        var area = PrivateDirectory(ControlDeployment.Inside(plans, id));
        var source = PrivateDirectory(Path.Combine(area, "source"));
        var archive = Path.Combine(area, "source.tar");
        await Execute(id, root, ["git", "archive", "--format=tar", "--output", archive, Value(release, "sha")]);
        TarFile.ExtractToDirectory(archive, source, overwriteFiles: false);
        File.Delete(archive);
        await CheckWorker(id, aws, config, source);
        await Package(id, config, context, area, source);
        var cdkRoot = Path.Combine(source, "infra/alignment");
        var releaseEnvironment = EnvironmentFor(config);
        await Execute(id, cdkRoot, ["npm", "ci", "--ignore-scripts", "--no-audit", "--no-fund"], releaseEnvironment);
        var cdk = Path.Combine(cdkRoot, "node_modules/.bin/cdk");
        var hasCdk = File.Exists(Path.Combine(source, "infra/dotnet/ForeignLanguageLearner.Infrastructure/CloudAssembly.cs"));
        var entry = config.IsOperator ? "operator" : "cloud";
        var app = hasCdk ? $"dotnet run --project ../dotnet/ForeignLanguageLearner.Infrastructure -- {entry}" : $"node_modules/.bin/ts-node bin/{entry}.ts";
        var assembly = Path.Combine(area, "assembly");
        await Execute(id, cdkRoot, [cdk, "--app", app, "synth", "--all", "--lookups=false", "--output", assembly,
            .. context.OrderBy(field => field.Key, StringComparer.Ordinal).SelectMany(field => new[] { "--context", $"{field.Key}={field.Value}" })], releaseEnvironment);
        var stacks = ControlDeployment.Assembly(config, assembly);
        await Execute(id, cdkRoot, [cdk, "--app", assembly, "diff", "--all", "--no-change-set", "--profile", config.Profile], releaseEnvironment, fullOutput: true);
        var changes = await ControlDeployment.PreparedChanges(aws, assembly, stacks, snapshot);
        Write(Path.Combine(area, "resource-changes.json"), changes);
        Update(id, new JsonObject
        {
            ["state"] = "ready", ["prepared_at"] = Now, ["artifact_hash"] = ControlDeployment.TreeDigest(area),
            ["resource_changes"] = changes, ["config_hash"] = Digest(config.Raw), ["baseline"] = snapshot,
            ["context"] = JsonSerializer.SerializeToNode(context), ["account_id"] = config.Account, ["region"] = ControlConfig.Region,
        });
    }

    private async Task Package(string id, ControlConfig config, Dictionary<string, string> context, string area, string source)
    {
        const string releaseProject = "tools/deployment/dotnet/ForeignLanguageLearner.Release";
        const string infrastructure = "infra/dotnet/ForeignLanguageLearner.Infrastructure";
        bool FileAt(string file) => File.Exists(Path.Combine(source, file));
        bool Component(string name) => FileAt($"backend/dotnet/ForeignLanguageLearner.{name}/ForeignLanguageLearner.{name}.csproj");
        var dotnetCdk = FileAt($"{infrastructure}/CloudAssembly.cs");
        if (!dotnetCdk && !FileAt("infra/alignment/bin/cloud.ts")) throw new ControlError("Этот тег не содержит поддерживаемый облачный бэкенд.");
        if (config.IsOperator && !(dotnetCdk ? FileAt($"{infrastructure}/OperatorStack.cs") : FileAt("infra/alignment/bin/operator.ts")))
            throw new ControlError("Этот тег ещё не содержит первый этап.");
        var buildArgs = new List<string>();
        context["stage"] = "prod";
        var includesAlignment = config.AudioEnabled || config.PaidAudioEnabled;
        if (config.IsOperator) buildArgs.AddRange(["--mode", "operator"]);
        else
        {
            var roots = PrivateDirectory(Path.Combine(area, "roots"));
            foreach (var file in Directory.EnumerateFiles(config.Get("apple_roots")!, "*.cer")) File.Copy(file, Path.Combine(roots, Path.GetFileName(file)));
            var policy = Path.Combine(area, "policy.json");
            File.Copy(config.Get("policy_file")!, policy);
            context["cloudPolicy"] = policy;
            buildArgs.AddRange(["--apple-roots", roots]);
            foreach (var hash in Array(config.Raw, "root_sha256")) buildArgs.AddRange(["--root-sha256", hash!.ToString()]);
        }
        if (includesAlignment && config.Get("alignment_benchmark_file") is { } legacy && File.Exists(legacy))
        {
            var file = Path.Combine(area, "benchmark.json");
            File.Copy(legacy, file);
            context["alignmentBenchmarkReport"] = file;
        }
        // Historical release archives must be built using the tooling recorded in that tag.
        var python = (includesAlignment && !FileAt("backend/dotnet/ForeignLanguageLearner.Alignment/AlignmentApi.cs")) ||
            (config.IsOperator ? !Component("PrivateCloud") : !Component("Billing") || (config.IncludesTranslation && !Component("Translation")));
        var environment = EnvironmentFor(config);
        if (python)
        {
            context["cloudAsset"] = Path.Combine(area, "lambda");
            string[] command;
            if (FileAt($"{releaseProject}/PythonCloudPackage.cs"))
                command = ["dotnet", "run", "--project", releaseProject, "--", "package-python-cloud", "--python", "python3"];
            else if (FileAt("scripts/build-cloud.py")) command = ["python3", Path.Combine(source, "scripts/build-cloud.py")];
            else throw new ControlError("Этот тег не содержит сборщик облачного бэкенда.");
            await Execute(id, source, [.. command, "--output", context["cloudAsset"], .. buildArgs], environment);
        }
        if (config.IsOperator && Component("PrivateCloud")) await Zip("operator");
        if (!config.IsOperator && Component("Billing")) await Zip("billing", buildArgs);
        if (config.IncludesTranslation && Component("Translation")) await Zip("translation");
        if (includesAlignment && Component("Alignment")) await Zip("alignment");

        async Task Zip(string name, IEnumerable<string>? additional = null)
        {
            var path = Path.Combine(area, $"{name}.zip");
            context[$"{name}Asset"] = path;
            await Execute(id, source, ["dotnet", "run", "--project", releaseProject, "--", $"package-{name}", "--output", path, .. additional ?? []], environment);
        }
    }

    private async Task CheckWorker(string id, ControlAws aws, ControlConfig config, string source)
    {
        var current = File.Exists(Path.Combine(source, "backend/dotnet/ForeignLanguageLearner.Alignment/AlignmentWorker.cs"));
        var bookDotnet = File.Exists(Path.Combine(source, "backend/dotnet/ForeignLanguageLearner.PrivateCloud/Books/BookWorker.cs"));
        var historicalBook = File.Exists(Path.Combine(source, "backend/book_alignment/api.py"));
        if ((!config.AudioEnabled && !config.PaidAudioEnabled) || (!current && !bookDotnet && !historicalBook)) return;
        var image = await aws.Worker(config.AudioEnabled);
        var contracts = Array(image, "contracts").Select(row => row?.ToString()).ToHashSet(StringComparer.Ordinal);
        if (config.AudioEnabled && bookDotnet && !contracts.Contains("book-worker-dotnet-v1") ||
            current && !contracts.Contains("alignment-worker-dotnet-v1"))
            throw new ControlError("Для выбранной версии нужен образ .NET worker. Соберите его командой alignment-image и укажите digest.");
        Update(id, new JsonObject { ["worker_image"] = image });
    }

    private async Task Deploy(string id, ControlConfig config, JsonObject body)
    {
        var plan = Get(Value(body, "plan_id"));
        ControlDeployment.ValidatePlan(plans, plan, config, body, Now);
        var tag = Value(plan, "tag");
        var sha = Value(plan, "sha");
        var confirmed = await Releases.Verify(tag);
        if (Value(confirmed, "sha") != sha) throw new ControlError("Ревизия тега изменилась.");
        var aws = new ControlAws(root, config);
        var before = await aws.Snapshot();
        ControlAws.RequireDeployable(before);
        if (Digest(before) != Digest(Array(plan, "baseline"))) throw new ControlError("Prod изменился после подготовки. Подготовьте новый план.");
        var area = ControlDeployment.Inside(plans, Value(plan, "id"));
        var source = Path.Combine(area, "source");
        await CheckWorker(id, aws, config, source);
        var infra = Path.Combine(source, "infra/alignment");
        Update(Value(plan, "id"), new JsonObject { ["state"] = "consumed" });
        Update(id, new JsonObject { ["tag"] = tag, ["sha"] = sha, ["plan_id"] = Value(plan, "id"), ["before"] = before });
        // Maintenance mode: pause book admission durably and wait for zero worker tasks before any task definition changes.
        var gate = config.AudioEnabled ? await ControlWorkerGate.Find(aws) : null;
        if (gate is not null)
        {
            await gate.Pause();
            Log(id, "Приём задач обработчика книг поставлен на паузу.");
            await gate.Drain(message => Log(id, message), CancellationToken.None);
            Log(id, "В кластере обработчика нет задач, можно обновлять.");
        }
        try
        {
            await Execute(id, infra, [Path.Combine(infra, "node_modules/.bin/cdk"), "--app", Path.Combine(area, "assembly"), "deploy", "--all", "--profile", config.Profile,
                "--require-approval", "never", "--rollback", "--outputs-file", Path.Combine(operations, $"{id}.outputs.json"),
                "--tags", $"ControlReleaseTag={tag}", "--tags", $"ControlRevision={sha}", "--tags", $"ControlOperation={id}"], EnvironmentFor(config), timeout: 3600);
        }
        finally
        {
            // A failed update rolls back to the previous template, which may restore an always-on worker. Force it back to zero.
            if (gate is not null && await gate.Settle()) Log(id, "Сервис обработчика книг принудительно возвращён к нулю задач.");
        }
        Update(id, new JsonObject { ["deployed"] = true });
        try
        {
            var after = await aws.Snapshot();
            Update(id, new JsonObject { ["after"] = after });
            var report = await ControlHealth.Run(config, after, "smoke", value => Update(id, new JsonObject { ["report"] = value.DeepClone() }));
            var marked = after.OfType<JsonObject>().Where(row => config.ExpectedStacks().Contains(Value(row, "name")))
                .All(row => row["tags"]?["ControlRevision"]?.ToString() == sha && row["tags"]?["ControlReleaseTag"]?.ToString() == tag);
            var good = Value(report, "state") == "passed" && marked;
            if (gate is not null && good && await gate.Tasks() == 0)
            {
                await gate.Resume();
                Log(id, "Приём задач обработчика книг возобновлён.");
            }
            else if (gate is not null) Log(id, "Приём задач обработчика книг остаётся на паузе до ручной проверки.");
            Update(id, new JsonObject { ["state"] = good ? "passed" : "warning", ["warning"] = good ? null : "CDK завершил деплой, но проверки или метки версии требуют внимания." });
        }
        catch (Exception error)
        {
            Update(id, new JsonObject { ["state"] = "warning", ["warning"] = $"CDK завершил деплой. Итоговые проверки недоступны: {ControlAws.Safe(error)}" });
        }
    }

    internal static Dictionary<string, string?> EnvironmentFor(ControlConfig config) => new()
    {
        ["AWS_ACCESS_KEY_ID"] = null, ["AWS_SECRET_ACCESS_KEY"] = null, ["AWS_SESSION_TOKEN"] = null, ["AWS_SECURITY_TOKEN"] = null,
        ["AWS_WEB_IDENTITY_TOKEN_FILE"] = null, ["AWS_ROLE_ARN"] = null, ["AWS_ROLE_SESSION_NAME"] = null, ["AWS_PROFILE"] = config.Profile,
        ["AWS_REGION"] = ControlConfig.Region, ["AWS_DEFAULT_REGION"] = ControlConfig.Region, ["CDK_DEFAULT_ACCOUNT"] = config.Account,
        ["CDK_DEFAULT_REGION"] = ControlConfig.Region, ["CI"] = "true", ["NO_COLOR"] = "1",
    };

    private async Task Execute(string id, string cwd, string[] arguments, Dictionary<string, string?>? environment = null, bool fullOutput = false, int timeout = 1200)
    {
        var start = new ProcessStartInfo(arguments[0]) { WorkingDirectory = cwd, RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false };
        foreach (var argument in arguments.Skip(1)) start.ArgumentList.Add(argument);
        foreach (var (key, value) in environment ?? [])
        {
            if (value is null) start.Environment.Remove(key);
            else start.Environment[key] = value;
        }
        Log(id, $"→ {Path.GetFileName(arguments[0])} {string.Join(' ', arguments.Skip(1).Take(2))}");
        using var process = Process.Start(start) ?? throw new ControlError("Не удалось запустить команду.");
        Update(id, new JsonObject { ["child_pid"] = process.Id });
        var output = Tail(process.StandardOutput);
        var errors = Tail(process.StandardError);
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
        finally { Update(id, new JsonObject { ["child_pid"] = null }); }
        var left = await output;
        var right = await errors;
        var combined = left.Text + "\n" + right.Text;
        Log(id, combined[^Math.Min(combined.Length, OutputLimit)..]);
        if (expired) throw new ControlError("Превышено время операции. Проверьте состояние AWS перед повтором.");
        if (fullOutput && left.Total + right.Total > OutputLimit) throw new ControlError("Изменений слишком много для просмотра. План требует ручной проверки.");
        if (process.ExitCode != 0) throw new ControlError("Команда завершилась с ошибкой. Подробности в журнале.");
    }

    private static async Task<(string Text, long Total)> Tail(StreamReader source)
    {
        var total = 0L;
        var buffer = new char[16384];
        var text = new StringBuilder();
        int read;
        while ((read = await source.ReadAsync(buffer)) > 0)
        {
            total += read;
            text.Append(buffer, 0, read);
            if (text.Length > OutputLimit) text.Remove(0, text.Length - OutputLimit);
        }
        return (text.ToString(), total);
    }

    private void Log(string id, string text)
    {
        lock (disk)
        {
            var old = Get(id);
            var message = Maybe(old, "log") + ControlMonitoring.Redact(text, OutputLimit) + "\n";
            old["log"] = message[^Math.Min(message.Length, JournalLimit)..];
            Write(Path.Combine(operations, $"{id}.json"), old);
        }
    }

    private void Update(string id, JsonObject fields)
    {
        lock (disk)
        {
            var job = Get(id);
            foreach (var (key, value) in fields) job[key] = value?.DeepClone();
            Write(Path.Combine(operations, $"{id}.json"), job);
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
