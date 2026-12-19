using Amazon;
using Amazon.DynamoDBv2;
using Amazon.Runtime;
using Amazon.Runtime.CredentialManagement;
using Amazon.S3;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Admin;
using ForeignLanguageLearner.Exams.Authoring;
using ForeignLanguageLearner.Exams.Aws;
using ForeignLanguageLearner.Exams.Packages;
using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Serialization;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;

if (args.Length == 0 || args.Contains("--help"))
{
    Console.WriteLine("""
        exam admin
        local --storage-root DIR [--owner OWNER] dry-run PACKAGE
        local --storage-root DIR [--owner OWNER] commit --import-id UUID --transaction-id UUID --manifest-digest SHA256
        local --storage-root DIR catalog|import PACKAGE|launch-simulator --device DEVICE --app APP [--port 8774] [--web-url URL]
        local --storage-root DIR serve [--port 8774] [--sources-root EXAM_SOURCES] [--web-root REPO/web]
        local --storage-root DIR admin-index --sources-root EXAM_SOURCES [--output FILE]
        cloud [--region eu-north-1] [--profile PROFILE] [--table TABLE] [--bucket BUCKET] [--owner OWNER] dry-run PACKAGE
        cloud ... commit PACKAGE --transaction-id UUID --manifest-digest SHA256 --report FILE
        cloud ... catalog|set-active EXAM_ID --active|--inactive
        """);
    return 0;
}

using var cancellation = new CancellationTokenSource();
Console.CancelKeyPress += (_, e) => { e.Cancel = true; cancellation.Cancel(); };
try
{
    var cli = new AdminArgs(args);
    var result = cli.Mode switch
    {
        "local" => await Local(cli, cancellation.Token),
        "cloud" => await Cloud(cli, cancellation.Token),
        _ => throw new ArgumentException("Expected local or cloud"),
    };
    if (result is not null) Console.WriteLine(JsonSerializer.Serialize(result, result.GetType(), JsonOptions));
    return 0;
}
catch (ExamException error)
{
    Console.WriteLine(JsonSerializer.Serialize(new CliError(new CliErrorDetail(error.Code, error.Details)), ExamJson.Indented));
    return 1;
}
catch (AmazonServiceException error)
{
    Console.WriteLine(JsonSerializer.Serialize(new CloudError(new CloudErrorDetail("EXAM_CLOUD_OPERATION_FAILED", error.ErrorCode)), ExamJson.Indented));
    return 1;
}
catch (Exception error) when (error is IOException or ArgumentException or JsonException or UnauthorizedAccessException or AmazonClientException)
{
    Console.Error.WriteLine(error is AmazonClientException ? "AWS client configuration failed" : error.Message);
    return 1;
}

static async Task<object?> Local(AdminArgs cli, CancellationToken ct)
{
    var root = cli.Required("--storage-root");
    var owner = cli.Optional("--owner") ?? LocalHost.Owner;
    var port = int.Parse(cli.Optional("--port") ?? "8774", System.Globalization.CultureInfo.InvariantCulture);
    switch (cli.Command)
    {
        case "serve":
            var sources = cli.Optional("--sources-root");
            var web = cli.Optional("--web-root") ?? DefaultWebRoot();
            cli.Complete(0);
            await LocalHost.Serve(root, port, sources, web, ct);
            return null;
        case "admin-index":
            var sourcesRoot = cli.Required("--sources-root");
            var output = cli.Optional("--output") ?? Path.Combine(root, "exam-admin-index.json");
            cli.Complete(0);
            var index = await AdminIndexCommand.Build(root, sourcesRoot, ct);
            var target = Path.GetFullPath(output);
            if (target.StartsWith(PackageFiles.RealPath(sourcesRoot) + Path.DirectorySeparatorChar, StringComparison.Ordinal))
                throw new ArgumentException("The admin index is never written into ExamSources");
            WriteJson(target, Node(index));
            return new AdminIndexReport(target, index.Exams.Count);
        case "launch-simulator":
            var device = cli.Required("--device");
            var application = Path.GetFullPath(cli.Required("--app"));
            var webUrl = cli.Optional("--web-url") ?? $"http://127.0.0.1:{port}";
            cli.Complete(0);
            var token = LocalHost.Token(root, false);
            await Run(["simctl", "bootstatus", device, "-b"], null, ct);
            await Run(["simctl", "install", device, application], null, ct);
            await Run(["simctl", "launch", "--terminate-running-process", device, "com.rubleuskia.foreignlanguagelearner"],
                new Dictionary<string, string>
                {
                    ["SIMCTL_CHILD_EXAM_API_URL"] = $"http://127.0.0.1:{port}", ["SIMCTL_CHILD_EXAM_LOCAL_API_TOKEN"] = token,
                    ["SIMCTL_CHILD_EXAM_WEB_BASE_URL"] = webUrl,
                }, ct);
            return null;
    }
    var store = new LocalExamStore(root);
    switch (cli.Command)
    {
        case "dry-run":
            cli.Complete(1);
            return store.Prepare(owner, cli.Positionals[0]);
        case "commit":
            var import = cli.Required("--import-id");
            var transaction = cli.Required("--transaction-id");
            var digest = cli.Required("--manifest-digest");
            cli.Complete(0);
            return store.Commit(owner, import, transaction, digest);
        case "import":
            cli.Complete(1);
            var prepared = store.Prepare(owner, cli.Positionals[0]);
            return store.Commit(owner, prepared.ImportId!, Guid.NewGuid().ToString(), prepared.ManifestDigest);
        case "catalog":
            cli.Complete(0);
            return await new ExamApplicationService(store, TimeProvider.System).Catalog(ct);
        default: throw new ArgumentException("Unknown local command");
    }
}

static async Task<object> Cloud(AdminArgs cli, CancellationToken ct)
{
    var region = cli.Optional("--region") ?? Environment.GetEnvironmentVariable("AWS_REGION") ?? "eu-north-1";
    if (region != "eu-north-1") throw new ArgumentException("This project uses the selected Region eu-north-1");
    var profile = cli.Optional("--profile");
    var table = cli.Optional("--table") ?? Environment.GetEnvironmentVariable("EXAMS_TABLE");
    var bucket = cli.Optional("--bucket") ?? Environment.GetEnvironmentVariable("EXAMS_BUCKET");
    var owner = cli.Optional("--owner") ?? "operator";
    if (cli.Command == "dry-run")
    {
        cli.Complete(1);
        return ImportPackage.Load(cli.Positionals[0]).Preview("validate_only");
    }
    if (string.IsNullOrWhiteSpace(table) || string.IsNullOrWhiteSpace(bucket))
        throw new ArgumentException("Supply --table and --bucket for cloud operations");
    ImportPackage? package = null;
    string? transaction = null, digest = null, report = null;
    bool active = false;
    switch (cli.Command)
    {
        case "commit":
            transaction = LocalExamStore.Uuid(cli.Required("--transaction-id"));
            digest = cli.Required("--manifest-digest");
            report = Path.GetFullPath(cli.Required("--report"));
            cli.Complete(1);
            package = ImportPackage.Load(cli.Positionals[0]);
            if (package.ManifestDigest != digest) throw new ExamException("EXAM_IMPORT_DIGEST_CONFLICT", 409);
            if (File.Exists(report) && Read<CloudReportIdentity>(report).TransactionId != transaction)
                throw new ExamException("EXAM_IMPORT_REPORT_CONFLICT", 409);
            break;
        case "catalog":
            cli.Complete(0);
            break;
        case "set-active":
            active = cli.Flag("--active");
            if (active == cli.Flag("--inactive")) throw new ArgumentException("Supply exactly one of --active and --inactive");
            cli.Complete(1);
            break;
        default: throw new ArgumentException("Unknown cloud command");
    }
    var endpoint = RegionEndpoint.EUNorth1;
    AWSCredentials? credentials = null;
    if (profile is not null && !new CredentialProfileStoreChain().TryGetAWSCredentials(profile, out credentials))
        throw new ArgumentException("AWS profile not found");
    using var dynamo = credentials is null ? new AmazonDynamoDBClient(endpoint) : new AmazonDynamoDBClient(credentials, endpoint);
    using var s3 = credentials is null ? new AmazonS3Client(endpoint) : new AmazonS3Client(credentials, endpoint);
    var publication = new CloudPublication(dynamo, s3, table, bucket);
    if (cli.Command == "catalog") return await new ExamApplicationService(new DynamoExamStore(dynamo, s3, table, bucket), TimeProvider.System).Catalog(ct);
    if (cli.Command == "set-active") return await publication.SetActive(cli.Positionals[0], active, ct);
    var result = await publication.Publish(owner, package!, transaction!, digest!, ct, VariantOrder.VariantName(package!.ExamId, Path.GetFileName(package.Root)));
    WriteJson(report!, Node(new CloudReport(transaction!, result)));
    return result;
}

static string? DefaultWebRoot()
{
    for (var directory = new DirectoryInfo(Directory.GetCurrentDirectory()); directory is not null; directory = directory.Parent)
        if (File.Exists(Path.Combine(directory.FullName, "ForeignLanguageLearner.sln")) && Directory.Exists(Path.Combine(directory.FullName, "web", "admin")))
            return Path.Combine(directory.FullName, "web");
    return null;
}

static async Task Run(string[] arguments, Dictionary<string, string>? environment, CancellationToken ct)
{
    var start = new ProcessStartInfo("xcrun");
    foreach (var argument in arguments) start.ArgumentList.Add(argument);
    if (environment is not null)
        foreach (var (key, value) in environment) start.Environment[key] = value;
    using var process = Process.Start(start) ?? throw new IOException("Unable to start simulator command");
    await process.WaitForExitAsync(ct);
    if (process.ExitCode != 0) throw new IOException("Simulator command failed");
}

internal sealed class AdminArgs
{
    private readonly Dictionary<string, string?> options = new(StringComparer.Ordinal);
    private static readonly HashSet<string> Commands = ["dry-run", "commit", "catalog", "set-active", "import", "serve", "launch-simulator", "admin-index"];
    public string Mode { get; }
    public string Command { get; }
    public List<string> Positionals { get; } = [];

    public AdminArgs(string[] args)
    {
        Mode = args[0];
        string? command = null;
        for (var index = 1; index < args.Length; index++)
        {
            var argument = args[index];
            if (argument.StartsWith("--", StringComparison.Ordinal))
            {
                string? value = null;
                if (argument is not ("--active" or "--inactive"))
                    value = ++index < args.Length && !args[index].StartsWith("--", StringComparison.Ordinal) ? args[index] : throw new ArgumentException($"Missing value for {argument}");
                if (!options.TryAdd(argument, value)) throw new ArgumentException($"Repeated option {argument}");
            }
            else if (command is null && Commands.Contains(argument)) command = argument;
            else Positionals.Add(argument);
        }
        Command = command ?? throw new ArgumentException("Missing command");
    }
    public string? Optional(string name) => options.Remove(name, out var value) ? value : null;
    public string Required(string name) => Optional(name) ?? throw new ArgumentException($"Supply {name}");
    public bool Flag(string name) => options.Remove(name);
    public void Complete(int count)
    {
        if (options.Count != 0) throw new ArgumentException($"Unknown option {options.Keys.First()}");
        if (Positionals.Count != count) throw new ArgumentException($"Expected {count} positional argument(s)");
    }
}

/// <summary>CLI error output; <c>details</c> is written even when there are none.</summary>
internal sealed record CliError([property: JsonPropertyName("error")] CliErrorDetail Error);
internal sealed record CliErrorDetail([property: JsonPropertyName("code")] string Code, [property: JsonPropertyName("details")] ExamErrorDetails? Details);
internal sealed record CloudError([property: JsonPropertyName("error")] CloudErrorDetail Error);
internal sealed record CloudErrorDetail([property: JsonPropertyName("code")] string Code, [property: JsonPropertyName("aws_code")] string? AwsCode);

/// <summary>The <c>--report</c> file of a cloud commit.</summary>
internal sealed record CloudReport(
    [property: JsonPropertyName("transaction_id")] string TransactionId,
    [property: JsonPropertyName("result")] ImportResult Result);

/// <summary>Output of <c>admin-index</c>: where the index was written and how many exams it lists.</summary>
internal sealed record AdminIndexReport(
    [property: JsonPropertyName("output")] string Output,
    [property: JsonPropertyName("exams")] int Exams);

/// <summary>The part of an existing report that identifies its transaction.</summary>
internal sealed record CloudReportIdentity([property: JsonPropertyName("transaction_id")] string? TransactionId);
