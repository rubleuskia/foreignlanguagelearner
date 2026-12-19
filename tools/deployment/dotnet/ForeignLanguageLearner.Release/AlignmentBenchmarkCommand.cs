using System.Diagnostics;
using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Release;

internal static class AlignmentBenchmarkCommand
{
    private static readonly JsonSerializerOptions Format = new() { WriteIndented = true };
    private const string DefaultStack = "ForeignLanguageLearnerAudioBenchmark";

    public static async Task<int> Local(string root, string[] arguments)
    {
        var (options, allowUntimed) = Options(arguments);
        var image = options.Required("--image");
        var audio = Existing(options.Required("--audio"));
        var text = Existing(options.Required("--text"));
        var output = Path.GetFullPath(options.Required("--output"));
        var runs = int.Parse(options.Optional("--runs") ?? "3", CultureInfo.InvariantCulture);
        options.RequireComplete();
        if (!Regex.IsMatch(image, @"\A[^\s]+@sha256:[a-f0-9]{64}\z")) throw new ArgumentException("Use an immutable image digest");
        if (runs < 3 || Path.GetExtension(audio) != ".wav") throw new ArgumentException("Provide a matching WAV and TXT fixture and run at least three cold measurements");
        var architecture = (await ExternalCommand.Run(root, "docker", ["info", "--format", "{{.Architecture}}"])).Trim();
        NewDirectory(output);
        var report = await Report(audio, text, allowUntimed) with
        {
            Image = image, Environment = "local-docker", HostArchitecture = architecture, Platform = "linux/amd64", Cpus = 2, MemoryLimitMiB = 8192,
            Note = "Listening review and actual cloud billing require separate evidence.",
        };
        for (var number = 1; number <= runs; number++)
        {
            var folder = Path.Combine(output, $"run-{number}");
            Directory.CreateDirectory(folder);
            if (!OperatingSystem.IsWindows()) File.SetUnixFileMode(folder, (UnixFileMode)0x1ff);
            var timer = Stopwatch.StartNew();
            var exitCode = 0;
            try
            {
                await ExternalCommand.Run(root, "docker",
                [
                    "run", "--rm", "--platform", "linux/amd64", "--network", "none", "--cpus", "2", "--memory", "8g", "--memory-swap", "8g",
                    "-e", "OMP_NUM_THREADS=2", "-e", "MKL_NUM_THREADS=2", "-e", $"BENCHMARK_ALLOW_UNTIMED_WORDS={allowUntimed.ToString().ToLowerInvariant()}",
                    "--mount", $"type=bind,src={audio},dst=/fixture/audio.wav,readonly",
                    "--mount", $"type=bind,src={text},dst=/fixture/transcript.txt,readonly",
                    "--mount", $"type=bind,src={folder},dst=/result", image, "benchmark-local",
                ], timeout: TimeSpan.FromMinutes(16));
            }
            catch (ExternalCommandException error)
            {
                exitCode = error.ExitCode;
                await File.AppendAllTextAsync(Path.Combine(folder, "container.log"), error.Diagnostic);
            }
            var row = await Measurement(folder);
            row["exitCode"] = exitCode;
            row["containerWallSeconds"] = timer.Elapsed.TotalSeconds;
            await Checkpoint(output, "local-measurements.json", report, row, number);
            if (exitCode != 0 || !Succeeded(row)) throw new InvalidOperationException("Real alignment failed. Inspect the private measurement logs.");
        }
        return 0;
    }

    public static async Task<int> Cloud(string root, string[] arguments)
    {
        var (options, allowUntimed) = Options(arguments);
        var project = options.Required("--project");
        var aws = new AwsCommand(root, options.Optional("--profile") ?? "fll-control");
        var stackName = options.Optional("--stack") ?? DefaultStack;
        var audio = Existing(options.Required("--audio"));
        var text = Existing(options.Required("--text"));
        var output = Path.GetFullPath(options.Required("--output"));
        options.RequireComplete();
        var (stack, values) = await Stack(aws, project, stackName);
        var bucket = values["Bucket"];
        var cluster = values["Cluster"];
        await RequireIdle(aws, cluster);
        NewDirectory(output);
        var summary = await Report(audio, text, allowUntimed) with
        {
            WorkerImageDigest = values["ImageDigest"], MaxAudioSeconds = 300, StackId = stack, Project = project, Bucket = bucket,
        };
        await Save(output, "aws-measurements.json", summary);
        foreach (var (file, key) in new[] { (audio, "audio.wav"), (text, "transcript.txt") })
            await aws.Run("s3", "cp", file, $"s3://{bucket}/input/{key}", "--only-show-errors");
        for (var number = 1; number <= 3; number++)
        {
            var run = Guid.NewGuid().ToString();
            var folder = Directory.CreateDirectory(Path.Combine(output, $"run-{number}")).FullName;
            var start = JsonSerializer.Serialize(new
            {
                cluster, taskDefinition = values["TaskDefinition"], launchType = "FARGATE", platformVersion = "1.4.0", count = 1, clientToken = run, startedBy = run,
                networkConfiguration = new
                {
                    awsvpcConfiguration = new { subnets = new[] { values["Subnet"] }, securityGroups = new[] { values["SecurityGroup"] }, assignPublicIp = "ENABLED" },
                },
                overrides = new
                {
                    containerOverrides = new[]
                    {
                        new
                        {
                            name = "Measurement", environment = new[]
                            {
                                new { name = "BENCHMARK_RUN_ID", value = run },
                                new { name = "BENCHMARK_ALLOW_UNTIMED_WORDS", value = allowUntimed.ToString().ToLowerInvariant() },
                                new { name = "BENCHMARK_AUDIO_SHA256", value = summary.AudioSha256 },
                                new { name = "BENCHMARK_TEXT_SHA256", value = summary.TextSha256 },
                            },
                        },
                    },
                },
            });
            var result = await aws.Json<EcsRunTask>("ecs", "run-task", "--cli-input-json", start);
            if ((result.Failures?.Count ?? 0) != 0 || result.Tasks is not [{ } started]) throw new InvalidOperationException("ECS did not start exactly one measurement task");
            var task = started.TaskArn;
            var timer = Stopwatch.StartNew();
            EcsTaskSnapshot snapshot;
            try
            {
                while (true)
                {
                    snapshot = await Describe(aws, cluster, task);
                    await snapshot.Save(folder);
                    if (snapshot.Task.LastStatus == "STOPPED") break;
                    if (timer.Elapsed > TimeSpan.FromMinutes(20)) throw new IOException("Benchmark task exceeded the 20-minute controller limit");
                    await Task.Delay(TimeSpan.FromSeconds(15));
                }
                var prefix = $"results/{run}/";
                var objects = await aws.Json<S3ObjectList>("s3api", "list-objects-v2", "--bucket", bucket, "--prefix", prefix);
                foreach (var item in objects.Contents ?? [])
                {
                    var key = item.Key;
                    var target = Target(folder, prefix, key);
                    Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                    await aws.Run("s3api", "get-object", "--bucket", bucket, "--key", key, target);
                }
                var row = await Measurement(folder);
                if (DateTimeOffset.TryParse(snapshot.Task.PullStartedAt, CultureInfo.InvariantCulture, out var pull) &&
                    DateTimeOffset.TryParse(snapshot.Task.StoppedAt, CultureInfo.InvariantCulture, out var stop))
                    row["taskBilledSeconds"] = Math.Max(60, Math.Ceiling((stop - pull).TotalSeconds));
                await Checkpoint(output, "aws-measurements.json", summary, row, number);
                if (!Succeeded(row) || (snapshot.Task.Containers ?? []).Any(container => container.ExitCode != 0))
                    throw new InvalidOperationException("Real measurement failed. Evidence was retained.");
            }
            finally
            {
                snapshot = await Describe(aws, cluster, task);
                await snapshot.Save(folder);
                if (snapshot.Task.LastStatus != "STOPPED")
                    await aws.Run("ecs", "stop-task", "--cluster", cluster, "--task", task, "--reason", "Measurement controller cleanup");
            }
        }
        return 0;
    }

    public static async Task<int> Cleanup(string root, string[] arguments)
    {
        var options = ReleaseArguments.Parse(arguments);
        var project = options.Required("--project");
        var aws = new AwsCommand(root, options.Optional("--profile") ?? "fll-control");
        var stackName = options.Optional("--stack") ?? DefaultStack;
        var evidence = options.Required("--evidence");
        options.RequireComplete();
        var report = JsonSerializer.Deserialize<BenchmarkEvidence>(await File.ReadAllTextAsync(Path.Combine(evidence, "aws-measurements.json")))
            ?? throw new JsonException("Benchmark evidence is empty");
        if (report.Project != project) throw new InvalidOperationException("Wrong project");
        var (stack, values) = await Stack(aws, project, stackName);
        var bucket = values["Bucket"];
        if (report.StackId != stack || report.Bucket != bucket)
            throw new InvalidOperationException("Stack is not the disposable benchmark associated with these local results");
        await RequireIdle(aws, values["Cluster"]);
        while (true)
        {
            var page = await aws.Json<S3ObjectVersions>("s3api", "list-object-versions", "--bucket", bucket, "--no-paginate", "--max-keys", "1000");
            var objects = (page.Versions ?? []).Concat(page.DeleteMarkers ?? []).ToArray();
            if (objects.Length == 0) break;
            var response = await aws.Json<S3DeleteResult>("s3api", "delete-objects", "--bucket", bucket, "--delete", JsonSerializer.Serialize(new S3DeleteRequest(objects, true)));
            if ((response.Errors?.Count ?? 0) != 0) throw new InvalidOperationException("Could not clear the temporary benchmark objects");
        }
        await aws.Run("cloudformation", "delete-stack", "--stack-name", stack);
        Console.WriteLine("Temporary benchmark stack deletion requested. Local evidence and the existing ECR repository were retained.");
        return 0;
    }

    private static async Task<(string Stack, Dictionary<string, string> Outputs)> Stack(AwsCommand aws, string project, string name)
    {
        if (!Regex.IsMatch(project, @"\A[0-9]{12}\z")) throw new ArgumentException("Supply the 12-digit AWS project ID");
        await aws.Project(project);
        var response = await aws.Json<CloudFormationStacks>("cloudformation", "describe-stacks", "--stack-name", name);
        var stack = response.Items.Single();
        if (!(stack.Tags ?? []).Any(tag => tag.Key == "Purpose" && tag.Value == "fll-audio-benchmark"))
            throw new InvalidOperationException("Stack is not the disposable benchmark");
        var output = (stack.Outputs ?? []).ToDictionary(row => row.OutputKey!, row => row.OutputValue!);
        if (!output["Cluster"].StartsWith($"arn:aws:ecs:{AwsCommand.Region}:{project}:cluster/", StringComparison.Ordinal))
            throw new InvalidOperationException("Benchmark cluster belongs to another project or Region");
        return (stack.StackId!, output);
    }

    private static async Task RequireIdle(AwsCommand aws, string cluster)
    {
        foreach (var state in new[] { "RUNNING", "PENDING" })
        {
            var response = await aws.Json<EcsTaskList>("ecs", "list-tasks", "--cluster", cluster, "--desired-status", state);
            if ((response.TaskArns?.Count ?? 0) != 0) throw new InvalidOperationException("Another benchmark is active");
        }
    }

    private static async Task<EcsTaskSnapshot> Describe(AwsCommand aws, string cluster, string task) =>
        EcsTaskSnapshot.From((await aws.Json<EcsDescribeTasks>("ecs", "describe-tasks", "--cluster", cluster, "--tasks", task)).Tasks.Single());
    private static string Existing(string path) => File.Exists(path) ? Path.GetFullPath(path) : throw new IOException($"Missing fixture {path}");
    private static bool Succeeded(JsonObject row) => row["success"]?.GetValue<bool>() == true;

    private static void NewDirectory(string path)
    {
        if (Directory.Exists(path) || File.Exists(path)) throw new IOException("Choose a new evidence directory");
        if (OperatingSystem.IsWindows()) Directory.CreateDirectory(path);
        else Directory.CreateDirectory(path, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
    }

    private static (ReleaseArguments Options, bool AllowUntimed) Options(string[] arguments) =>
        (ReleaseArguments.Parse(arguments.Where(argument => argument != "--allow-untimed-words").ToArray()), arguments.Contains("--allow-untimed-words"));

    private static async Task<BenchmarkReport> Report(string audio, string text, bool allowUntimed) => new()
    {
        Scope = "operator-pl-300-v1", AllowUntimedWords = allowUntimed, AudioSha256 = await Digest(audio), TextSha256 = await Digest(text),
    };

    private static async Task<string> Digest(string file)
    {
        await using var stream = File.OpenRead(file);
        return Convert.ToHexStringLower(await SHA256.HashDataAsync(stream));
    }

    private static Task Save(string folder, string file, BenchmarkReport report) =>
        File.WriteAllTextAsync(Path.Combine(folder, file), JsonSerializer.Serialize(report, Format));

    // measurement.json is written by the worker image under test, which may be any historical revision; the controller copies it
    // into the evidence unchanged (plus its own timing fields), so it stays an open JSON object instead of a typed model.
    private static async Task<JsonObject> Measurement(string folder)
    {
        var path = Path.Combine(folder, "measurement.json");
        return File.Exists(path) ? JsonNode.Parse(await File.ReadAllTextAsync(path))!.AsObject()
            : new JsonObject { ["success"] = false, ["error"] = "No measurement was produced. Inspect retained logs." };
    }

    private static async Task Checkpoint(string folder, string file, BenchmarkReport report, JsonObject row, int number)
    {
        report.Runs.Add(row);
        await Save(folder, file, report);
        var info = row.DeepClone().AsObject();
        info["run"] = number;
        Console.WriteLine(info.ToJsonString());
    }

    private static string Target(string folder, string prefix, string key)
    {
        if (!key.StartsWith(prefix, StringComparison.Ordinal)) throw new IOException("Invalid result prefix");
        var target = Path.GetFullPath(Path.Combine(folder, key[prefix.Length..]));
        if (!target.StartsWith(folder + Path.DirectorySeparatorChar, StringComparison.Ordinal)) throw new IOException("Invalid result path");
        return target;
    }
}

/// <summary>Evidence summary written to <c>local-measurements.json</c> / <c>aws-measurements.json</c>. Property order is the file
/// format; the local-only and AWS-only fields are omitted in the other mode, <c>costUsd</c> is always written.</summary>
internal sealed record BenchmarkReport
{
    [JsonPropertyName("scope")] public required string Scope { get; init; }
    [JsonPropertyName("allowUntimedWords")] public required bool AllowUntimedWords { get; init; }
    [JsonPropertyName("qualityAccepted")] public bool QualityAccepted { get; init; }
    [JsonPropertyName("costUsd")] public double? CostUsd { get; init; }
    /// <summary>Measurement rows copied from the worker's <c>measurement.json</c>; see <c>AlignmentBenchmarkCommand.Measurement</c>.</summary>
    [JsonPropertyName("runs")] public List<JsonObject> Runs { get; init; } = [];
    [JsonPropertyName("audioSha256")] public required string AudioSha256 { get; init; }
    [JsonPropertyName("textSha256")] public required string TextSha256 { get; init; }

    [JsonPropertyName("image"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Image { get; init; }
    [JsonPropertyName("environment"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Environment { get; init; }
    [JsonPropertyName("hostArchitecture"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? HostArchitecture { get; init; }
    [JsonPropertyName("platform"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Platform { get; init; }
    [JsonPropertyName("cpus"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? Cpus { get; init; }
    [JsonPropertyName("memoryLimitMiB"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MemoryLimitMiB { get; init; }
    [JsonPropertyName("note"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Note { get; init; }

    [JsonPropertyName("workerImageDigest"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? WorkerImageDigest { get; init; }
    [JsonPropertyName("maxAudioSeconds"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MaxAudioSeconds { get; init; }
    [JsonPropertyName("stackId"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? StackId { get; init; }
    [JsonPropertyName("project"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Project { get; init; }
    [JsonPropertyName("bucket"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Bucket { get; init; }
}

/// <summary>The fields of a saved <c>aws-measurements.json</c> that cleanup checks before deleting the benchmark stack.</summary>
internal sealed record BenchmarkEvidence(
    [property: JsonPropertyName("project")] string? Project,
    [property: JsonPropertyName("stackId")] string? StackId,
    [property: JsonPropertyName("bucket")] string? Bucket);

internal sealed record EcsRunTask(
    [property: JsonPropertyName("tasks")] IReadOnlyList<EcsStartedTask>? Tasks,
    [property: JsonPropertyName("failures")] IReadOnlyList<JsonElement>? Failures);

internal sealed record EcsStartedTask([property: JsonPropertyName("taskArn")] string TaskArn);

/// <summary><c>ecs describe-tasks</c> output. Each task is kept verbatim because it is saved as <c>task.json</c> evidence.</summary>
internal sealed record EcsDescribeTasks([property: JsonPropertyName("tasks")] IReadOnlyList<JsonObject> Tasks);

internal sealed record EcsTask
{
    [JsonPropertyName("lastStatus")] public string? LastStatus { get; init; }
    [JsonPropertyName("pullStartedAt")] public string? PullStartedAt { get; init; }
    [JsonPropertyName("stoppedAt")] public string? StoppedAt { get; init; }
    [JsonPropertyName("containers")] public IReadOnlyList<EcsContainer>? Containers { get; init; }
}

internal sealed record EcsContainer([property: JsonPropertyName("exitCode")] int? ExitCode);

/// <summary>A described ECS task: the raw AWS document, saved unchanged as evidence, and the typed fields the controller reads.</summary>
internal sealed record EcsTaskSnapshot(JsonObject Raw, EcsTask Task)
{
    private static readonly JsonSerializerOptions Format = new() { WriteIndented = true };

    public static EcsTaskSnapshot From(JsonObject raw) => new(raw, raw.Deserialize<EcsTask>() ?? throw new JsonException("Empty ECS task"));

    public Task Save(string folder) => File.WriteAllTextAsync(Path.Combine(folder, "task.json"), Raw.ToJsonString(Format));
}

internal sealed record S3ObjectVersions(
    [property: JsonPropertyName("Versions")] IReadOnlyList<S3ObjectVersion>? Versions,
    [property: JsonPropertyName("DeleteMarkers")] IReadOnlyList<S3ObjectVersion>? DeleteMarkers);

internal sealed record S3ObjectVersion(
    [property: JsonPropertyName("Key")] string Key,
    [property: JsonPropertyName("VersionId")] string VersionId);

internal sealed record S3DeleteRequest(
    [property: JsonPropertyName("Objects")] IReadOnlyList<S3ObjectVersion> Objects,
    [property: JsonPropertyName("Quiet")] bool Quiet);

internal sealed record S3DeleteResult([property: JsonPropertyName("Errors")] IReadOnlyList<JsonElement>? Errors);
