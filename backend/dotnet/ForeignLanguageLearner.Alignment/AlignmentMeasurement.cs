using System.Diagnostics;
using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.S3;
using Amazon.S3.Model;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Alignment;

public static class AlignmentMeasurement
{
    private const int MiB = 1024 * 1024;
    private static bool AllowUntimed => Environment.GetEnvironmentVariable("BENCHMARK_ALLOW_UNTIMED_WORDS") == "true";

    public static async Task<int> RunLocal() => await Measure("/fixture", "/result");

    public static async Task<int> RunCloud()
    {
        var bucket = Required("BENCHMARK_BUCKET");
        var run = Required("BENCHMARK_RUN_ID");
        if (!Guid.TryParseExact(run, "D", out _)) throw new InvalidOperationException("Invalid measurement ID");
        using var s3 = new AmazonS3Client(new AmazonS3Config
        {
            RegionEndpoint = RegionEndpoint.EUNorth1, Timeout = TimeSpan.FromSeconds(30), MaxErrorRetry = 1,
        });
        var temp = Directory.CreateTempSubdirectory("fll-measurement-");
        var fixture = temp.CreateSubdirectory("fixture").FullName;
        var output = temp.CreateSubdirectory("result").FullName;
        try
        {
            foreach (var (key, name) in new[] { ("audio.wav", "AUDIO"), ("transcript.txt", "TEXT") })
            {
                var digest = Required($"BENCHMARK_{name}_SHA256");
                var local = Path.Combine(fixture, key);
                using var item = await s3.GetObjectAsync(bucket, $"input/{key}");
                await using var target = new FileStream(local, FileMode.CreateNew, FileAccess.ReadWrite);
                await item.ResponseStream.CopyToAsync(target);
                target.Position = 0;
                if (Convert.ToHexStringLower(await SHA256.HashDataAsync(target)) != digest)
                    throw new InvalidDataException("Benchmark fixture checksum mismatch");
            }
            var status = await Measure(fixture, output);
            foreach (var file in Directory.EnumerateFiles(output, "*", SearchOption.AllDirectories))
                await s3.PutObjectAsync(new PutObjectRequest
                {
                    BucketName = bucket, Key = $"results/{run}/{Path.GetRelativePath(output, file)}", FilePath = file,
                });
            return status;
        }
        finally { temp.Delete(recursive: true); }
    }

    private static async Task<int> Measure(string fixture, string root)
    {
        var timer = Stopwatch.StartNew();
        using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(15));
        var row = new JsonObject { ["qualityAccepted"] = false, ["costUsd"] = null, ["allowUntimedWords"] = AllowUntimed };
        var privateLog = Path.Combine(root, "private.log");
        long rss = 0;
        long disk = 0;
        try
        {
            var audio = Path.Combine(fixture, "audio.wav");
            var duration = await AlignmentAttempt.Probe(audio, 300, timeout.Token);
            if (duration != 300) throw new InvalidDataException("Use an exactly 300-second fixture");
            row["audioSeconds"] = duration;
            var output = Path.Combine(root, "alignment");
            await using var log = File.Create(privateLog);
            var result = await AlignmentPipeline.Run(Path.Combine(fixture, "transcript.txt"), audio, output,
                new AlignmentSettings("pl", "base", ModelDirectory: Required("MODEL_DIR"), Guided: true, AllowUntimed: AllowUntimed),
                timeout.Token, log: log, memory: peak =>
                {
                    rss = Math.Max(rss, peak);
                    var drive = new DriveInfo(Path.GetPathRoot(root)!);
                    disk = Math.Max(disk, drive.TotalSize - drive.TotalFreeSpace);
                });
            row["words"] = result["alignment"]!["segments"]!.AsArray().Sum(segment => segment!["words"]!.AsArray().Count);
            row["untimedWords"] = result["untimed_words"]?.AsArray().Count ?? 0;
            row["requiresReview"] = result.Copy("requires_review");
            row["success"] = true;
        }
        catch (Exception error)
        {
            row["success"] = false;
            row["errorType"] = error.GetType().Name;
            row["error"] = timeout.IsCancellationRequested ? "Benchmark inference exceeded 15 minutes" : "Measurement failed";
            await File.AppendAllTextAsync(privateLog, $"{error}\n");
        }
        finally
        {
            row["runtimeSeconds"] = timer.Elapsed.TotalSeconds;
            row["peakMemoryMiB"] = MemoryPeak();
            row["processPeakRssMiB"] = rss == 0 ? null : (double)rss / MiB;
            row["peakDiskUsedMiB"] = disk == 0 ? null : (double)disk / MiB;
            await File.WriteAllTextAsync(Path.Combine(root, "measurement.json"), row.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
        }
        return row["success"]!.GetValue<bool>() ? 0 : 1;
    }

    private static double? MemoryPeak()
    {
        foreach (var value in new[] { "/sys/fs/cgroup/memory.peak", "/sys/fs/cgroup/memory/memory.max_usage_in_bytes" })
            if (File.Exists(value) && long.TryParse(File.ReadAllText(value), CultureInfo.InvariantCulture, out var size)) return (double)size / MiB;
        return null;
    }

    private static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
        ? value : throw new InvalidOperationException($"Missing {name}");
}
