using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Release;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlAws(string root, ControlConfig config)
{
    private static readonly HttpClient Download = new(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(10) };
    private const int ConfigLimit = 262144;
    /// <summary>Entry points of .NET worker images: the own worker project, and the operator Lambda project in images built before it.</summary>
    private static readonly string[][] WorkerEntrypoints =
        [["/opt/book-worker/ForeignLanguageLearner.BookWorker"], ["/opt/book-worker/ForeignLanguageLearner.PrivateCloud"]];
    private static readonly HashSet<string> ImageTypes = ["application/vnd.oci.image.manifest.v1+json", "application/vnd.docker.distribution.manifest.v2+json"];
    private static readonly HashSet<string> IndexTypes = ["application/vnd.oci.image.index.v1+json", "application/vnd.docker.distribution.manifest.list.v2+json"];
    private static readonly HashSet<string> DeployableStates =
        ["NOT_DEPLOYED", "CREATE_COMPLETE", "UPDATE_COMPLETE", "UPDATE_ROLLBACK_COMPLETE", "IMPORT_COMPLETE"];

    public AwsCommand Cli { get; } = new(root, config.Profile, fast: true);
    public AwsCommand Global { get; } = new(root, config.Profile, "us-east-1", fast: true);

    public async Task<string> Identity()
    {
        await Cli.Project(config.Account);
        return config.Account;
    }

    public async Task<List<StackSnapshot>> Snapshot()
    {
        await Identity();
        var result = new List<StackSnapshot>();
        foreach (var name in ControlConfig.Stacks)
        {
            var stack = await Stack(name);
            if (stack is null)
            {
                result.Add(new StackSnapshot { Name = name, Status = "NOT_DEPLOYED", Tags = new Dictionary<string, string?>(), Outputs = new Dictionary<string, string?>() });
                continue;
            }
            var template = await Template(name);
            result.Add(new StackSnapshot
            {
                Name = name, Id = Required(stack.StackId, "StackId"), Status = Required(stack.StackStatus, "StackStatus"),
                UpdatedAt = Date(stack.LastUpdatedTime ?? Required(stack.CreationTime, "CreationTime")),
                TemplateHash = Digest(template), Tags = Tags(stack), Outputs = Outputs(stack),
            });
        }
        return result;
    }

    public async Task<CloudFormationStack?> Stack(string name)
    {
        try
        {
            var response = await Cli.Json<CloudFormationStacks>("cloudformation", "describe-stacks", "--stack-name", name);
            return response.Items.Single();
        }
        catch (ExternalCommandException error) when (error.Diagnostic.Contains("ValidationError", StringComparison.Ordinal) &&
            error.Diagnostic.Contains("does not exist", StringComparison.Ordinal))
        {
            return null;
        }
    }

    /// <summary>The deployed template: a CloudFormation document of any shape, or a string for templates stored as text.</summary>
    public async Task<JsonNode> Template(string name)
    {
        var response = await Cli.Json<StackTemplate>("cloudformation", "get-template", "--stack-name", name, "--template-stage", "Original");
        return response.TemplateBody ?? throw new ControlError($"Не удалось прочитать шаблон {name}.");
    }

    public async Task<StackStatusReport> Status()
    {
        var snapshot = await Snapshot();
        var selected = config.IsOperator ? config.ExpectedStacks() : ControlConfig.Stacks[..4];
        var alarms = new List<string>();
        foreach (var row in snapshot.Where(row => row.Status != "NOT_DEPLOYED"))
            alarms.AddRange((await Resources(row.Name)).Where(item => item.ResourceType == "AWS::CloudWatch::Alarm")
                .Select(item => item.PhysicalResourceId).OfType<string>());
        var values = new List<AlarmState>();
        foreach (var names in alarms.Distinct(StringComparer.Ordinal).Chunk(100))
        {
            var response = await Cli.Json<MetricAlarms>(["cloudwatch", "describe-alarms", "--alarm-names", .. names]);
            foreach (var alarm in response.Alarms ?? [])
                values.Add(new AlarmState(Required(alarm.AlarmName, "AlarmName"), Required(alarm.StateValue, "StateValue")));
        }
        return new StackStatusReport(config.Account, ControlConfig.Region, config.Mode,
            snapshot.Where(stack => selected.Contains(stack.Name) || stack.Status != "NOT_DEPLOYED").ToArray(), values, Stamp());
    }

    public async Task<ReadinessReport> Readiness()
    {
        var cases = new List<IReadinessCase>();
        await Check("Доступ к проекту AWS", Identity);
        await Check("Параметры выбранного этапа", () => { config.DeploymentContext(); return Task.FromResult("Настройки заполнены"); });
        await Check("Подготовка AWS для CDK", Bootstrap);
        if (config.IsOperator)
        {
            await Check("OpenAI: секрет для серверного API", async () =>
            {
                await Identity();
                var arn = config.Context.GetValueOrDefault("openaiSecretArn") ?? throw new ControlError("Укажите ARN секрета OpenAI.");
                var response = await Cli.Json<SecretDescription>("secretsmanager", "describe-secret", "--secret-id", arn);
                if (response.DeletedDate is not null || !(response.VersionIdsToStages ?? new Dictionary<string, IReadOnlyList<string>?>())
                        .Any(field => field.Value?.Contains("AWSCURRENT") == true))
                    throw new ControlError("У секрета OpenAI нет активной версии AWSCURRENT.");
                return "Версия AWSCURRENT найдена.";
            });
        }
        if (config.AudioEnabled || config.PaidAudioEnabled)
            await Check("Образ обработчика аудио", async () =>
            {
                var image = await Worker(config.AudioEnabled);
                return $"Контракт обработчика подтверждён для ревизии {image.SourceRevision[..12]}.";
            });
        return new ReadinessReport(cases, cases.All(row => row.State == "passed"),
            "Для публикации нужен проверенный CI-тег. Доступность модели и качество проверяются отдельно.");

        async Task Check(string name, Func<Task<string>> run)
        {
            try { cases.Add(new PassedCase(name, await run())); }
            catch (Exception error) { cases.Add(new FailedCase(name, Safe(error))); }
        }
    }

    public async Task<string> Bootstrap() =>
        await Stack("CDKToolkit") is not null ? "CDKToolkit найден" : throw new ControlError("CDKToolkit отсутствует. Подготовьте CDK в eu-north-1 согласно docs/OPERATOR_CLOUD.md.");

    public async Task<IReadOnlyList<StackResource>> Resources(string stack) =>
        (await Cli.Json<StackResources>("cloudformation", "list-stack-resources", "--stack-name", stack)).StackResourceSummaries ?? [];

    public async Task<WorkerImageCheck> Worker(bool book)
    {
        await Identity();
        var repository = Required(config.Context.GetValueOrDefault("workerRepositoryName"), "workerRepositoryName");
        var digest = Required(config.Context.GetValueOrDefault("workerImageDigest"), "workerImageDigest");
        if (!IsDigest(digest)) throw new ControlError("Некорректный digest образа.");
        var manifest = await ImageManifest(digest);
        if (manifest.MediaType is { } media && IndexTypes.Contains(media))
        {
            var images = (manifest.Manifests ?? []).Where(image => image.Platform?.Os == "linux" && image.Platform?.Architecture == "amd64").ToArray();
            if (images.Length != 1) throw new ControlError("Образ должен содержать одну платформу Linux amd64.");
            manifest = await ImageManifest(Required(images[0].Digest, "digest"));
        }
        if (manifest.SchemaVersion != 2 || !ImageTypes.Contains(manifest.MediaType ?? ""))
            throw new ControlError("Неподдерживаемый формат worker image.");
        var descriptor = manifest.Config ?? throw new ControlError("Отсутствует поле config.");
        var configDigest = Required(descriptor.Digest, "digest");
        var size = descriptor.Size ?? 0;
        if (!IsDigest(configDigest) || size is <= 0 or > ConfigLimit) throw new ControlError("Некорректная конфигурация worker image.");
        var link = await Cli.Json<LayerDownload>("ecr", "get-download-url-for-layer", "--registry-id", config.Account, "--repository-name", repository, "--layer-digest", configDigest);
        if (Required(link.LayerDigest, "layerDigest") != configDigest) throw new ControlError("Digest конфигурации образа не совпадает.");
        var uri = ArtifactUrl(Required(link.DownloadUrl, "downloadUrl"), ControlConfig.Region);
        using var response = await Download.GetAsync(uri, HttpCompletionOption.ResponseHeadersRead);
        response.EnsureSuccessStatusCode();
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(10));
        await using var stream = await response.Content.ReadAsStreamAsync(timeout.Token);
        var bytes = new byte[size + 1];
        var read = await stream.ReadAtLeastAsync(bytes, bytes.Length, false, timeout.Token);
        if (read != size || "sha256:" + Convert.ToHexStringLower(SHA256.HashData(bytes.AsSpan(0, read))) != configDigest)
            throw new ControlError("Контрольная сумма конфигурации образа не совпадает.");
        var imageConfig = JsonSerializer.Deserialize<ImageConfiguration>(bytes.AsSpan(0, read))!;
        var settings = imageConfig.Config;
        var labels = settings.Labels ?? new Dictionary<string, string>();
        var contracts = (labels.GetValueOrDefault("io.fll.worker.contracts") ?? "").Split(',');
        var revision = labels.GetValueOrDefault("org.opencontainers.image.revision") ?? "";
        var entrypoint = settings.Entrypoint ?? [];
        var dotnet = contracts.Contains("alignment-worker-dotnet-v1");
        var validEntry = dotnet
            ? WorkerEntrypoints.Any(entrypoint.SequenceEqual) && (settings.Cmd ?? []).SequenceEqual(["worker"])
            : entrypoint.SequenceEqual(["python", "tools/subtitle-aligner/worker/worker.py"]);
        if (imageConfig.Os != "linux" || imageConfig.Architecture != "amd64" || !validEntry ||
            !Regex.IsMatch(revision, @"\A[a-f0-9]{40}\z") || !contracts.Contains("alignment-input-v1") ||
            (book && (!contracts.Contains("book-queue-v1") || !contracts.Contains("catalog-chapters-v1") || (dotnet && !contracts.Contains("book-worker-dotnet-v1")))))
            throw new ControlError("Выбранный образ не подтверждает контракт обработчика. Соберите его командой alignment-image и укажите digest.");
        return new WorkerImageCheck(digest, contracts, revision, "linux/amd64");

        async Task<ImageManifest> ImageManifest(string requested)
        {
            if (!IsDigest(requested)) throw new ControlError("Некорректный digest манифеста.");
            var reply = await Cli.Json<EcrImages>("ecr", "batch-get-image", "--registry-id", config.Account,
                "--repository-name", repository, "--image-ids", $"imageDigest={requested}");
            var image = (reply.Images ?? []).SingleOrDefault();
            if ((reply.Failures?.Count ?? 0) != 0 || image?.ImageId?.ImageDigest != requested)
                throw new ControlError("Не удалось прочитать закреплённый образ в ECR.");
            return JsonSerializer.Deserialize<ImageManifest>(Required(image.ImageManifest, "imageManifest"))!;
        }
    }

    internal static Uri ArtifactUrl(string value, string region)
    {
        if (!Uri.TryCreate(value, UriKind.Absolute, out var url) || url.Scheme != "https" || url.Port != 443 ||
            url.UserInfo.Length != 0 || url.Fragment.Length != 0 ||
            !new[] { $"s3.{region}.amazonaws.com", $"s3-{region}.amazonaws.com" }.Any(suffix =>
                url.Host == suffix || url.Host.EndsWith('.' + suffix, StringComparison.Ordinal)))
            throw new ControlError("ECR вернул неподдерживаемый адрес конфигурации образа.");
        return url;
    }

    public static string Endpoint(IEnumerable<StackSnapshot> snapshot)
    {
        var output = snapshot.Where(row => row.Status != "NOT_DEPLOYED" && row.Name is ControlConfig.Operator or ControlConfig.Foundation)
            .Select(row => row.Outputs.GetValueOrDefault("ApiUrl")).FirstOrDefault(uri => uri is not null);
        if (!Uri.TryCreate(output, UriKind.Absolute, out var url) || url.Scheme != "https" || url.Port != 443 ||
            url.UserInfo.Length != 0 || url.Query.Length != 0 || url.Fragment.Length != 0 || url.AbsolutePath != "/" ||
            !url.Host.EndsWith($".execute-api.{ControlConfig.Region}.amazonaws.com", StringComparison.Ordinal))
            throw new ControlError("В prod-стеке нет ожидаемого HTTPS API Gateway endpoint.");
        return url.GetLeftPart(UriPartial.Authority);
    }

    public static void RequireDeployable(IEnumerable<StackSnapshot> snapshot)
    {
        if (snapshot.Any(row => !DeployableStates.Contains(row.Status)))
            throw new ControlError("Один из стеков занят или требует восстановления в CloudFormation.");
    }

    public static Dictionary<string, string?> Tags(CloudFormationStack stack) =>
        (stack.Tags ?? []).ToDictionary(row => Required(row.Key, "Key"), row => row.Value, StringComparer.Ordinal);

    public static Dictionary<string, string?> Outputs(CloudFormationStack stack) =>
        (stack.Outputs ?? []).ToDictionary(row => Required(row.OutputKey, "OutputKey"), row => row.OutputValue, StringComparer.Ordinal);

    public static string Safe(Exception error) => error is ControlError ? error.Message
        : error is ExternalCommandException command ? Regex.Match(command.Diagnostic, @"\(([A-Za-z0-9]+)\)").Groups[1].Value is { Length: > 0 } code
            ? code : "AWS CLI завершился с ошибкой" : error.GetType().Name;

    internal static string Date(string text) => DateTimeOffset.TryParse(text, CultureInfo.InvariantCulture, out var value)
        ? value.ToString(value.Ticks % TimeSpan.TicksPerSecond == 0 ? "yyyy-MM-dd'T'HH:mm:sszzz" : "yyyy-MM-dd'T'HH:mm:ss.ffffffzzz", CultureInfo.InvariantCulture) : text;

    private static bool IsDigest(string value) => Regex.IsMatch(value, @"\Asha256:[a-f0-9]{64}\z");
}

/// <summary>A row of the deployment snapshot: the state of one expected stack. It is shown in the panel and stored in plans as
/// <c>baseline</c>/<c>before</c>/<c>after</c>; plans compare snapshots by canonical fingerprint. Absent stacks have only name, status,
/// empty tags and outputs.</summary>
internal sealed record StackSnapshot
{
    [JsonPropertyName("name")] public required string Name { get; init; }
    [JsonPropertyName("id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Id { get; init; }
    [JsonPropertyName("status")] public required string Status { get; init; }
    [JsonPropertyName("updated_at"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? UpdatedAt { get; init; }
    [JsonPropertyName("template_hash"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? TemplateHash { get; init; }
    [JsonPropertyName("tags")] public required IReadOnlyDictionary<string, string?> Tags { get; init; }
    [JsonPropertyName("outputs")] public required IReadOnlyDictionary<string, string?> Outputs { get; init; }
}

/// <summary><c>/api/status</c> when AWS is reachable.</summary>
internal sealed record StackStatusReport(
    [property: JsonPropertyName("account_id")] string AccountId,
    [property: JsonPropertyName("region")] string Region,
    [property: JsonPropertyName("deployment_mode")] string DeploymentMode,
    [property: JsonPropertyName("stacks")] IReadOnlyList<StackSnapshot> Stacks,
    [property: JsonPropertyName("alarms")] IReadOnlyList<AlarmState> Alarms,
    [property: JsonPropertyName("checked_at")] string CheckedAt)
{
    [JsonPropertyName("configured"), JsonPropertyOrder(-1)] public bool Configured => true;
}

internal sealed record AlarmState([property: JsonPropertyName("name")] string Name, [property: JsonPropertyName("state")] string State);

/// <summary><c>/api/readiness</c>.</summary>
internal sealed record ReadinessReport(
    [property: JsonPropertyName("cases")] IReadOnlyList<IReadinessCase> Cases,
    [property: JsonPropertyName("ready")] bool Ready,
    [property: JsonPropertyName("note")] string Note);

/// <summary>A readiness check. Passed and failed rows keep their historical field order.</summary>
[JsonDerivedType(typeof(PassedCase)), JsonDerivedType(typeof(FailedCase))]
internal interface IReadinessCase
{
    string State { get; }
}

internal sealed record PassedCase(
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("detail")] string Detail) : IReadinessCase
{
    [JsonPropertyName("state")] public string State => "passed";
}

internal sealed record FailedCase(
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("detail"), JsonPropertyOrder(1)] string Detail) : IReadinessCase
{
    [JsonPropertyName("state")] public string State => "failed";
}

/// <summary>A verified worker image, stored in operations as <c>worker_image</c>.</summary>
internal sealed record WorkerImageCheck(
    [property: JsonPropertyName("digest")] string Digest,
    [property: JsonPropertyName("contracts")] IReadOnlyList<string> Contracts,
    [property: JsonPropertyName("source_revision")] string SourceRevision,
    [property: JsonPropertyName("platform")] string Platform);
