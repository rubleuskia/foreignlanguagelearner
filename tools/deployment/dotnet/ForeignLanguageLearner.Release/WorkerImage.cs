using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Amazon;
using Amazon.ECR;
using Amazon.ECR.Model;
using Amazon.Runtime.CredentialManagement;

namespace ForeignLanguageLearner.Release;

internal static partial class WorkerImage
{
    private static readonly string[] Contracts =
        ["alignment-input-v1", "book-queue-v1", "catalog-chapters-v1", "book-worker-dotnet-v1", "alignment-worker-dotnet-v1"];

    public static async Task<int> Run(string root, string[] arguments)
    {
        var (publish, createRepository, values) = ImageArguments(arguments);
        var options = ReleaseArguments.Parse(values);
        var baseImage = options.Required("--base-image");
        var ffmpeg = options.Required("--ffmpeg-version");
        var url = options.Required("--model-url");
        var digest = options.Required("--model-sha256");
        var output = Path.GetFullPath(options.Required("--output"));
        var profile = options.Optional("--profile") ?? "fll-control";
        var repository = options.Optional("--repository") ?? "fll-alignment-worker";
        options.RequireComplete();
        if (!ImageDigest().IsMatch(baseImage)) throw new ArgumentException("Pin the official Python base image by digest");
        if (!Sha256().IsMatch(digest) || url != $"https://openaipublic.azureedge.net/main/whisper/models/{digest}/base.pt")
            throw new ArgumentException("Use the official checksum-addressed multilingual base.pt URL");
        if (!RepositoryName().IsMatch(repository)) throw new ArgumentException("Invalid ECR repository name");
        if (File.Exists(output)) throw new IOException("Choose a new output file");
        if (createRepository && !publish) throw new ArgumentException("--create-repository requires --publish");

        var git = new Git(root);
        var revision = (await git.Run("rev-parse", "HEAD")).Trim();
        var dirty = !string.IsNullOrWhiteSpace(await git.Run("status", "--porcelain"));
        if (publish && dirty) throw new InvalidOperationException("Publish from a clean checkout so the image revision identifies its source");
        var tag = $"build-{Guid.NewGuid():N}";
        var local = $"fll-alignment-worker:{tag}";
        await Docker(root, ["build", "--platform", "linux/amd64", "-f", "tools/subtitle-aligner/worker/Dockerfile",
            "--build-arg", $"PYTHON_BASE_IMAGE={baseImage}", "--build-arg", $"FFMPEG_VERSION={ffmpeg}",
            "--build-arg", $"MODEL_URL={url}", "--build-arg", $"MODEL_SHA256={digest}", "--build-arg", $"SOURCE_REVISION={revision}", "-t", local, "."]);
        var inspect = new List<string> { "run", "--rm", "--network", "none", "--platform", "linux/amd64" };
        foreach (var variable in new[] { "DOTNET_EnableWriteXorExecute", "DOTNET_EnableHWIntrinsic" })
            if (Environment.GetEnvironmentVariable(variable) is not null) inspect.AddRange(["-e", variable]);
        inspect.AddRange([local, "worker-contract"]);
        using var smoke = JsonDocument.Parse(await Docker(root, inspect, capture: true));
        if (smoke.RootElement.GetProperty("schema_version").GetInt32() != 1 ||
            !smoke.RootElement.GetProperty("contracts").EnumerateArray().Select(value => value.GetString()).SequenceEqual(Contracts))
            throw new InvalidDataException("Worker image did not pass the offline contract check");

        var report = new JsonObject
        {
            ["source_revision"] = revision, ["worker_contracts"] = new JsonArray(Contracts.Select(item => (JsonNode?)JsonValue.Create(item)).ToArray()),
            ["dirty_source"] = dirty, ["base_image"] = baseImage, ["ffmpeg_version"] = ffmpeg, ["model_sha256"] = digest,
            ["local_image"] = local, ["region"] = "eu-north-1",
        };
        if (publish)
        {
            report["workerRepositoryName"] = repository;
            report["workerImageDigest"] = await Publish(root, local, profile, repository, tag, createRepository);
        }
        await using var target = new FileStream(output, FileMode.CreateNew);
        await JsonSerializer.SerializeAsync(target, report, new JsonSerializerOptions { WriteIndented = true });
        Console.WriteLine($"Build provenance saved to {output}");
        return 0;
    }

    private static async Task<string> Publish(string root, string local, string profile, string name, string tag, bool create)
    {
        if (!new CredentialProfileStoreChain().TryGetAWSCredentials(profile, out var credentials))
            throw new InvalidOperationException($"AWS profile {profile} is unavailable");
        using var ecr = new AmazonECRClient(credentials, new AmazonECRConfig { RegionEndpoint = RegionEndpoint.EUNorth1, Timeout = TimeSpan.FromSeconds(30) });
        Repository repository;
        try { repository = (await ecr.DescribeRepositoriesAsync(new DescribeRepositoriesRequest { RepositoryNames = [name] })).Repositories.Single(); }
        catch (RepositoryNotFoundException) when (create)
        {
            repository = (await ecr.CreateRepositoryAsync(new CreateRepositoryRequest
            {
                RepositoryName = name, ImageTagMutability = ImageTagMutability.IMMUTABLE,
                ImageScanningConfiguration = new ImageScanningConfiguration { ScanOnPush = true },
                EncryptionConfiguration = new EncryptionConfiguration { EncryptionType = EncryptionType.AES256 },
            })).Repository;
        }
        var registry = new Uri($"https://{repository.RepositoryUri}").Host;
        if (registry != $"{repository.RegistryId}.dkr.ecr.eu-north-1.amazonaws.com")
            throw new InvalidOperationException("Expected a private ECR repository in eu-north-1");
        var target = $"{repository.RepositoryUri}:{tag}";
        await Docker(root, ["tag", local, target]);
        var auth = (await ecr.GetAuthorizationTokenAsync(new GetAuthorizationTokenRequest())).AuthorizationData.Single();
        if (new Uri(auth.ProxyEndpoint).Host != registry) throw new InvalidOperationException("ECR authentication returned another registry");
        var token = Encoding.UTF8.GetString(Convert.FromBase64String(auth.AuthorizationToken)).Split(':', 2);
        if (token.Length != 2 || token[0] != "AWS") throw new InvalidOperationException("ECR sent an invalid authorization token");
        var host = (await Docker(root, ["context", "inspect", "--format", "{{.Endpoints.docker.Host}}"], capture: true)).Trim();
        var config = Directory.CreateTempSubdirectory("fll-docker-auth-");
        try
        {
            await Docker(root, ["--config", config.FullName, "login", "--username", token[0], "--password-stdin", auth.ProxyEndpoint],
                capture: true, input: token[1], host: host);
            await Docker(root, ["--config", config.FullName, "push", target], host: host);
        }
        finally { config.Delete(recursive: true); }
        return (await ecr.DescribeImagesAsync(new DescribeImagesRequest
        {
            RepositoryName = name, ImageIds = [new ImageIdentifier { ImageTag = tag }],
        })).ImageDetails.Single().ImageDigest;
    }

    private static (bool Publish, bool Create, string[] Values) ImageArguments(string[] arguments)
    {
        var publish = false;
        var create = false;
        var values = new List<string>();
        foreach (var arg in arguments)
            switch (arg)
            {
                case "--publish" when !publish: publish = true; break;
                case "--create-repository" when !create: create = true; break;
                default: values.Add(arg); break;
            }
        return (publish, create, values.ToArray());
    }

    private static async Task<string> Docker(string root, IEnumerable<string> arguments, bool capture = false, string? input = null, string? host = null)
    {
        var start = new ProcessStartInfo("docker")
        {
            WorkingDirectory = root, RedirectStandardOutput = capture, RedirectStandardError = capture,
            RedirectStandardInput = input is not null, UseShellExecute = false,
        };
        if (host is not null)
        {
            start.Environment.Remove("DOCKER_CONTEXT");
            start.Environment["DOCKER_HOST"] = host;
        }
        foreach (var arg in arguments) start.ArgumentList.Add(arg);
        using var process = Process.Start(start) ?? throw new IOException("Could not start Docker");
        var output = capture ? process.StandardOutput.ReadToEndAsync() : Task.FromResult("");
        var errors = capture ? process.StandardError.ReadToEndAsync() : Task.FromResult("");
        if (input is not null)
        {
            await process.StandardInput.WriteLineAsync(input);
            process.StandardInput.Close();
        }
        await process.WaitForExitAsync();
        if (process.ExitCode != 0)
            throw new IOException(input is null ? $"Docker failed with exit code {process.ExitCode}: {(await errors).Trim()}" : "Docker registry login failed");
        return await output;
    }

    [GeneratedRegex(@"\Apython@sha256:[a-f0-9]{64}\z", RegexOptions.CultureInvariant)]
    private static partial Regex ImageDigest();

    [GeneratedRegex(@"\A[a-f0-9]{64}\z", RegexOptions.CultureInvariant)]
    private static partial Regex Sha256();

    [GeneratedRegex(@"\A[a-z0-9][a-z0-9._/-]{1,254}\z", RegexOptions.CultureInvariant)]
    private static partial Regex RepositoryName();
}
