using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Release;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal sealed class ControlAws(string root, ControlConfig config)
{
    private static readonly HttpClient Download = new(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(10) };
    private const int ConfigLimit = 262144;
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

    public async Task<JsonArray> Snapshot()
    {
        await Identity();
        var result = new JsonArray();
        foreach (var name in ControlConfig.Stacks)
        {
            var stack = await Stack(name);
            if (stack is null)
            {
                result.Add(new JsonObject { ["name"] = name, ["status"] = "NOT_DEPLOYED", ["tags"] = new JsonObject(), ["outputs"] = new JsonObject() });
                continue;
            }
            var template = await Template(name);
            result.Add(new JsonObject
            {
                ["name"] = name, ["id"] = Value(stack, "StackId"), ["status"] = Value(stack, "StackStatus"),
                ["updated_at"] = Date(Maybe(stack, "LastUpdatedTime") ?? Value(stack, "CreationTime")),
                ["template_hash"] = Digest(template), ["tags"] = Map(stack, "Tags", "Key", "Value"),
                ["outputs"] = Map(stack, "Outputs", "OutputKey", "OutputValue"),
            });
        }
        return result;
    }

    public async Task<JsonObject?> Stack(string name)
    {
        try
        {
            var response = await Cli.Json("cloudformation", "describe-stacks", "--stack-name", name);
            return Objects(response, "Stacks").Single();
        }
        catch (ExternalCommandException error) when (error.Diagnostic.Contains("ValidationError", StringComparison.Ordinal) &&
            error.Diagnostic.Contains("does not exist", StringComparison.Ordinal))
        {
            return null;
        }
    }

    public async Task<JsonNode> Template(string name)
    {
        var response = await Cli.Json("cloudformation", "get-template", "--stack-name", name, "--template-stage", "Original");
        return response["TemplateBody"]?.DeepClone() ?? throw new ControlError($"Не удалось прочитать шаблон {name}.");
    }

    public async Task<JsonObject> Status()
    {
        var snapshot = await Snapshot();
        var selected = config.IsOperator ? config.ExpectedStacks() : ControlConfig.Stacks[..4];
        var alarms = new List<string>();
        foreach (var row in snapshot.OfType<JsonObject>().Where(row => Value(row, "status") != "NOT_DEPLOYED"))
            alarms.AddRange((await Resources(Value(row, "name"))).Where(item => Maybe(item, "ResourceType") == "AWS::CloudWatch::Alarm")
                .Select(item => Maybe(item, "PhysicalResourceId")).OfType<string>());
        var values = new JsonArray();
        foreach (var names in alarms.Distinct(StringComparer.Ordinal).Chunk(100))
        {
            var response = await Cli.Json(["cloudwatch", "describe-alarms", "--alarm-names", .. names]);
            foreach (var alarm in Objects(response, "MetricAlarms"))
                values.Add(new JsonObject { ["name"] = Value(alarm, "AlarmName"), ["state"] = Value(alarm, "StateValue") });
        }
        return new JsonObject
        {
            ["configured"] = true, ["account_id"] = config.Account, ["region"] = ControlConfig.Region, ["deployment_mode"] = config.Mode,
            ["stacks"] = new JsonArray(snapshot.OfType<JsonObject>().Where(stack => selected.Contains(Value(stack, "name")) ||
                Value(stack, "status") != "NOT_DEPLOYED").Select(stack => stack.DeepClone()).ToArray()),
            ["alarms"] = values, ["checked_at"] = Stamp(),
        };
    }

    public async Task<JsonObject> Readiness()
    {
        var cases = new JsonArray();
        await Check("Доступ к проекту AWS", Identity);
        await Check("Параметры выбранного этапа", () => { config.DeploymentContext(); return Task.FromResult("Настройки заполнены"); });
        await Check("Подготовка AWS для CDK", Bootstrap);
        if (config.IsOperator)
        {
            await Check("OpenAI: секрет для серверного API", async () =>
            {
                await Identity();
                var arn = Maybe(config.Context, "openaiSecretArn") ?? throw new ControlError("Укажите ARN секрета OpenAI.");
                var response = await Cli.Json("secretsmanager", "describe-secret", "--secret-id", arn);
                var current = response["VersionIdsToStages"] as JsonObject ?? new JsonObject();
                if (response["DeletedDate"] is not null || !current.Any(field => field.Value is JsonArray stages && stages.Any(item => item?.ToString() == "AWSCURRENT")))
                    throw new ControlError("У секрета OpenAI нет активной версии AWSCURRENT.");
                return "Версия AWSCURRENT найдена.";
            });
        }
        if (config.AudioEnabled || config.PaidAudioEnabled)
            await Check("Образ обработчика аудио", async () =>
            {
                var image = await Worker(config.AudioEnabled);
                return $"Контракт обработчика подтверждён для ревизии {Value(image, "source_revision")[..12]}.";
            });
        return new JsonObject
        {
            ["cases"] = cases, ["ready"] = cases.OfType<JsonObject>().All(row => Value(row, "state") == "passed"),
            ["note"] = "Для публикации нужен проверенный CI-тег. Доступность модели и качество проверяются отдельно.",
        };

        async Task Check(string name, Func<Task<string>> run)
        {
            var row = new JsonObject { ["name"] = name };
            try { row["detail"] = await run(); row["state"] = "passed"; }
            catch (Exception error) { row["state"] = "failed"; row["detail"] = Safe(error); }
            cases.Add(row);
        }
    }

    public async Task<string> Bootstrap() =>
        await Stack("CDKToolkit") is not null ? "CDKToolkit найден" : throw new ControlError("CDKToolkit отсутствует. Подготовьте CDK в eu-north-1 согласно docs/OPERATOR_CLOUD.md.");

    public async Task<JsonObject[]> Resources(string stack) =>
        Objects(await Cli.Json("cloudformation", "list-stack-resources", "--stack-name", stack), "StackResourceSummaries").ToArray();

    public async Task<JsonObject> Worker(bool book)
    {
        await Identity();
        var repository = Value(config.Context, "workerRepositoryName");
        var digest = Value(config.Context, "workerImageDigest");
        if (!IsDigest(digest)) throw new ControlError("Некорректный digest образа.");
        var manifest = await ImageManifest(digest);
        if (Maybe(manifest, "mediaType") is { } media && IndexTypes.Contains(media))
        {
            var images = Objects(manifest, "manifests").Where(image => image["platform"]?["os"]?.ToString() == "linux" &&
                image["platform"]?["architecture"]?.ToString() == "amd64").ToArray();
            if (images.Length != 1) throw new ControlError("Образ должен содержать одну платформу Linux amd64.");
            manifest = await ImageManifest(Value(images[0], "digest"));
        }
        if (manifest["schemaVersion"]?.GetValue<int>() != 2 || !ImageTypes.Contains(Maybe(manifest, "mediaType") ?? ""))
            throw new ControlError("Неподдерживаемый формат worker image.");
        var descriptor = manifest["config"]!.AsObject();
        var configDigest = Value(descriptor, "digest");
        var size = descriptor["size"]!.GetValue<int>();
        if (!IsDigest(configDigest) || size is <= 0 or > ConfigLimit) throw new ControlError("Некорректная конфигурация worker image.");
        var link = await Cli.Json("ecr", "get-download-url-for-layer", "--registry-id", config.Account, "--repository-name", repository, "--layer-digest", configDigest);
        if (Value(link, "layerDigest") != configDigest) throw new ControlError("Digest конфигурации образа не совпадает.");
        var uri = ArtifactUrl(Value(link, "downloadUrl"), ControlConfig.Region);
        using var response = await Download.GetAsync(uri, HttpCompletionOption.ResponseHeadersRead);
        response.EnsureSuccessStatusCode();
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(10));
        await using var stream = await response.Content.ReadAsStreamAsync(timeout.Token);
        var bytes = new byte[size + 1];
        var read = await stream.ReadAtLeastAsync(bytes, bytes.Length, false, timeout.Token);
        if (read != size || "sha256:" + Convert.ToHexStringLower(SHA256.HashData(bytes.AsSpan(0, read))) != configDigest)
            throw new ControlError("Контрольная сумма конфигурации образа не совпадает.");
        var imageConfig = JsonNode.Parse(bytes.AsSpan(0, read))!.AsObject();
        var settings = imageConfig["config"]!.AsObject();
        var labels = settings["Labels"]?.AsObject() ?? new JsonObject();
        var contracts = (Maybe(labels, "io.fll.worker.contracts") ?? "").Split(',');
        var revision = Maybe(labels, "org.opencontainers.image.revision") ?? "";
        var entrypoint = Array(settings, "Entrypoint").Select(entry => entry?.ToString());
        var dotnet = contracts.Contains("alignment-worker-dotnet-v1");
        var validEntry = dotnet
            ? entrypoint.SequenceEqual(["/opt/book-worker/ForeignLanguageLearner.PrivateCloud"]) && Array(settings, "Cmd").Select(entry => entry?.ToString()).SequenceEqual(["worker"])
            : entrypoint.SequenceEqual(["python", "tools/subtitle-aligner/worker/worker.py"]);
        if (Maybe(imageConfig, "os") != "linux" || Maybe(imageConfig, "architecture") != "amd64" || !validEntry ||
            !Regex.IsMatch(revision, @"\A[a-f0-9]{40}\z") || !contracts.Contains("alignment-input-v1") ||
            (book && (!contracts.Contains("book-queue-v1") || !contracts.Contains("catalog-chapters-v1") || (dotnet && !contracts.Contains("book-worker-dotnet-v1")))))
            throw new ControlError("Выбранный образ не подтверждает контракт обработчика. Соберите его командой alignment-image и укажите digest.");
        return new JsonObject
        {
            ["digest"] = digest, ["contracts"] = JsonSerializer.SerializeToNode(contracts), ["source_revision"] = revision, ["platform"] = "linux/amd64",
        };

        async Task<JsonObject> ImageManifest(string requested)
        {
            if (!IsDigest(requested)) throw new ControlError("Некорректный digest манифеста.");
            var reply = await Cli.Json("ecr", "batch-get-image", "--registry-id", config.Account,
                "--repository-name", repository, "--image-ids", $"imageDigest={requested}");
            var image = Objects(reply, "images").SingleOrDefault();
            if (Array(reply, "failures").Count != 0 || image?["imageId"]?["imageDigest"]?.ToString() != requested)
                throw new ControlError("Не удалось прочитать закреплённый образ в ECR.");
            return JsonNode.Parse(Value(image, "imageManifest"))!.AsObject();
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

    public static string Endpoint(JsonArray snapshot)
    {
        var output = snapshot.OfType<JsonObject>().Where(row => Maybe(row, "status") != "NOT_DEPLOYED" &&
            Maybe(row, "name") is ControlConfig.Operator or ControlConfig.Foundation).Select(row => row["outputs"]?["ApiUrl"]?.ToString())
            .FirstOrDefault(uri => uri is not null);
        if (!Uri.TryCreate(output, UriKind.Absolute, out var url) || url.Scheme != "https" || url.Port != 443 ||
            url.UserInfo.Length != 0 || url.Query.Length != 0 || url.Fragment.Length != 0 || url.AbsolutePath != "/" ||
            !url.Host.EndsWith($".execute-api.{ControlConfig.Region}.amazonaws.com", StringComparison.Ordinal))
            throw new ControlError("В prod-стеке нет ожидаемого HTTPS API Gateway endpoint.");
        return url.GetLeftPart(UriPartial.Authority);
    }

    public static void RequireDeployable(JsonArray snapshot)
    {
        if (snapshot.OfType<JsonObject>().Any(row => !DeployableStates.Contains(Value(row, "status"))))
            throw new ControlError("Один из стеков занят или требует восстановления в CloudFormation.");
    }

    public static JsonObject Map(JsonObject obj, string field, string key, string value) =>
        new(Objects(obj, field).Select(row => KeyValuePair.Create<string, JsonNode?>(Value(row, key), row[value]?.DeepClone())));

    public static string Safe(Exception error) => error is ControlError ? error.Message
        : error is ExternalCommandException command ? Regex.Match(command.Diagnostic, @"\(([A-Za-z0-9]+)\)").Groups[1].Value is { Length: > 0 } code
            ? code : "AWS CLI завершился с ошибкой" : error.GetType().Name;

    internal static string Date(string text) => DateTimeOffset.TryParse(text, CultureInfo.InvariantCulture, out var value)
        ? value.ToString(value.Ticks % TimeSpan.TicksPerSecond == 0 ? "yyyy-MM-dd'T'HH:mm:sszzz" : "yyyy-MM-dd'T'HH:mm:ss.ffffffzzz", CultureInfo.InvariantCulture) : text;

    private static bool IsDigest(string value) => Regex.IsMatch(value, @"\Asha256:[a-f0-9]{64}\z");
}
