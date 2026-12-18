using System.Diagnostics;
using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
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
        var report = await Report(audio, text, allowUntimed);
        report["image"] = image;
        report["environment"] = "local-docker";
        report["hostArchitecture"] = architecture;
        report["platform"] = "linux/amd64";
        report["cpus"] = 2;
        report["memoryLimitMiB"] = 8192;
        report["note"] = "Listening review and actual cloud billing require separate evidence.";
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
        var summary = await Report(audio, text, allowUntimed);
        summary["workerImageDigest"] = values["ImageDigest"];
        summary["maxAudioSeconds"] = 300;
        summary["stackId"] = stack;
        summary["project"] = project;
        summary["bucket"] = bucket;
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
                                new { name = "BENCHMARK_AUDIO_SHA256", value = summary["audioSha256"]!.ToString() },
                                new { name = "BENCHMARK_TEXT_SHA256", value = summary["textSha256"]!.ToString() },
                            },
                        },
                    },
                },
            });
            var result = await aws.Json("ecs", "run-task", "--cli-input-json", start);
            var tasks = Array(result, "tasks");
            if (Array(result, "failures").Count != 0 || tasks.Count != 1) throw new InvalidOperationException("ECS did not start exactly one measurement task");
            var task = tasks[0]!["taskArn"]!.ToString();
            var timer = Stopwatch.StartNew();
            JsonObject snapshot;
            try
            {
                while (true)
                {
                    snapshot = await Describe(aws, cluster, task);
                    await Save(folder, "task.json", snapshot);
                    if (snapshot["lastStatus"]?.ToString() == "STOPPED") break;
                    if (timer.Elapsed > TimeSpan.FromMinutes(20)) throw new IOException("Benchmark task exceeded the 20-minute controller limit");
                    await Task.Delay(TimeSpan.FromSeconds(15));
                }
                var prefix = $"results/{run}/";
                var objects = await aws.Json("s3api", "list-objects-v2", "--bucket", bucket, "--prefix", prefix);
                foreach (var item in Array(objects, "Contents"))
                {
                    var key = item!["Key"]!.ToString();
                    var target = Target(folder, prefix, key);
                    Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                    await aws.Run("s3api", "get-object", "--bucket", bucket, "--key", key, target);
                }
                var row = await Measurement(folder);
                if (DateTimeOffset.TryParse(snapshot["pullStartedAt"]?.ToString(), CultureInfo.InvariantCulture, out var pull) &&
                    DateTimeOffset.TryParse(snapshot["stoppedAt"]?.ToString(), CultureInfo.InvariantCulture, out var stop))
                    row["taskBilledSeconds"] = Math.Max(60, Math.Ceiling((stop - pull).TotalSeconds));
                await Checkpoint(output, "aws-measurements.json", summary, row, number);
                if (!Succeeded(row) || Array(snapshot, "containers").Any(container => container?["exitCode"]?.GetValue<int>() != 0))
                    throw new InvalidOperationException("Real measurement failed. Evidence was retained.");
            }
            finally
            {
                snapshot = await Describe(aws, cluster, task);
                await Save(folder, "task.json", snapshot);
                if (snapshot["lastStatus"]?.ToString() != "STOPPED")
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
        var report = JsonNode.Parse(await File.ReadAllTextAsync(Path.Combine(evidence, "aws-measurements.json")))!.AsObject();
        if (report["project"]?.ToString() != project) throw new InvalidOperationException("Wrong project");
        var (stack, values) = await Stack(aws, project, stackName);
        var bucket = values["Bucket"];
        if (report["stackId"]?.ToString() != stack || report["bucket"]?.ToString() != bucket)
            throw new InvalidOperationException("Stack is not the disposable benchmark associated with these local results");
        await RequireIdle(aws, values["Cluster"]);
        while (true)
        {
            var page = await aws.Json("s3api", "list-object-versions", "--bucket", bucket, "--no-paginate", "--max-keys", "1000");
            var objects = Array(page, "Versions").Concat(Array(page, "DeleteMarkers")).Select(row => new
            {
                Key = row!["Key"]!.ToString(), VersionId = row["VersionId"]!.ToString(),
            }).ToArray();
            if (objects.Length == 0) break;
            var response = await aws.Json("s3api", "delete-objects", "--bucket", bucket, "--delete", JsonSerializer.Serialize(new { Objects = objects, Quiet = true }));
            if (Array(response, "Errors").Count != 0) throw new InvalidOperationException("Could not clear the temporary benchmark objects");
        }
        await aws.Run("cloudformation", "delete-stack", "--stack-name", stack);
        Console.WriteLine("Temporary benchmark stack deletion requested. Local evidence and the existing ECR repository were retained.");
        return 0;
    }

    private static async Task<(string Stack, Dictionary<string, string> Outputs)> Stack(AwsCommand aws, string project, string name)
    {
        if (!Regex.IsMatch(project, @"\A[0-9]{12}\z")) throw new ArgumentException("Supply the 12-digit AWS project ID");
        await aws.Project(project);
        var response = await aws.Json("cloudformation", "describe-stacks", "--stack-name", name);
        var stack = Array(response, "Stacks").Single()!.AsObject();
        if (!Array(stack, "Tags").Any(tag => tag?["Key"]?.ToString() == "Purpose" && tag["Value"]?.ToString() == "fll-audio-benchmark"))
            throw new InvalidOperationException("Stack is not the disposable benchmark");
        var output = Array(stack, "Outputs").ToDictionary(row => row!["OutputKey"]!.ToString(), row => row!["OutputValue"]!.ToString());
        if (!output["Cluster"].StartsWith($"arn:aws:ecs:{AwsCommand.Region}:{project}:cluster/", StringComparison.Ordinal))
            throw new InvalidOperationException("Benchmark cluster belongs to another project or Region");
        return (stack["StackId"]!.ToString(), output);
    }

    private static async Task RequireIdle(AwsCommand aws, string cluster)
    {
        foreach (var state in new[] { "RUNNING", "PENDING" })
        {
            var response = await aws.Json("ecs", "list-tasks", "--cluster", cluster, "--desired-status", state);
            if (Array(response, "taskArns").Count != 0) throw new InvalidOperationException("Another benchmark is active");
        }
    }

    private static async Task<JsonObject> Describe(AwsCommand aws, string cluster, string task) =>
        Array(await aws.Json("ecs", "describe-tasks", "--cluster", cluster, "--tasks", task), "tasks").Single()!.AsObject();

    private static JsonArray Array(JsonObject obj, string name) => obj[name] as JsonArray ?? [];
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

    private static async Task<JsonObject> Report(string audio, string text, bool allowUntimed) => new()
    {
        ["scope"] = "operator-pl-300-v1", ["allowUntimedWords"] = allowUntimed, ["qualityAccepted"] = false, ["costUsd"] = null, ["runs"] = new JsonArray(),
        ["audioSha256"] = await Digest(audio), ["textSha256"] = await Digest(text),
    };

    private static async Task<string> Digest(string file)
    {
        await using var stream = File.OpenRead(file);
        return Convert.ToHexStringLower(await SHA256.HashDataAsync(stream));
    }

    private static Task Save(string folder, string file, JsonObject result) =>
        File.WriteAllTextAsync(Path.Combine(folder, file), result.ToJsonString(Format));

    private static async Task<JsonObject> Measurement(string folder)
    {
        var path = Path.Combine(folder, "measurement.json");
        return File.Exists(path) ? JsonNode.Parse(await File.ReadAllTextAsync(path))!.AsObject()
            : new JsonObject { ["success"] = false, ["error"] = "No measurement was produced. Inspect retained logs." };
    }

    private static async Task Checkpoint(string folder, string file, JsonObject report, JsonObject row, int number)
    {
        report["runs"]!.AsArray().Add(row);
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
