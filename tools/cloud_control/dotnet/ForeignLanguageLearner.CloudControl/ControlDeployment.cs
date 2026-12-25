using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Release;
using static ForeignLanguageLearner.CloudControl.ControlJson;

namespace ForeignLanguageLearner.CloudControl;

internal static class ControlDeployment
{
    public static string Inside(string root, string relative)
    {
        var target = Path.GetFullPath(Path.Combine(root, relative));
        if (!target.StartsWith(Path.TrimEndingDirectorySeparator(root) + Path.DirectorySeparatorChar, StringComparison.Ordinal))
            throw new ControlError("Файл находится за пределами плана.");
        return target;
    }

    public static string TreeDigest(string root)
    {
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        foreach (var file in Enumerate(root).Order(StringComparer.Ordinal))
        {
            var relative = Path.GetRelativePath(root, file).Replace(Path.DirectorySeparatorChar, '/');
            var info = new FileInfo(file);
            byte[] content;
            if (info.LinkTarget is { } target)
            {
                var resolved = info.ResolveLinkTarget(returnFinalTarget: true);
                if (resolved is null || !resolved.FullName.StartsWith(root + Path.DirectorySeparatorChar, StringComparison.Ordinal))
                    throw new ControlError("Артефакт ссылается за пределы плана.");
                content = Encoding.UTF8.GetBytes(target);
            }
            else
            {
                using var stream = File.OpenRead(file);
                content = SHA256.HashData(stream);
            }
            hash.AppendData(Encoding.UTF8.GetBytes(relative + "\0"));
            hash.AppendData(content);
            hash.AppendData([0]);
        }
        return Convert.ToHexStringLower(hash.GetHashAndReset());
    }

    private static IEnumerable<string> Enumerate(string folder)
    {
        foreach (var path in Directory.EnumerateFileSystemEntries(folder))
        {
            if (new FileInfo(path).LinkTarget is not null || !Directory.Exists(path)) yield return path;
            else foreach (var child in Enumerate(path)) yield return child;
        }
    }

    /// <summary>Resource-level diff of two CloudFormation templates. Templates are arbitrary CloudFormation documents, so they are
    /// compared as open JSON trees; the result rows are typed.</summary>
    internal static List<ResourceChange> Changes(JsonObject before, JsonObject after, string stack)
    {
        var old = before["Resources"] as JsonObject ?? new JsonObject();
        var current = after["Resources"] as JsonObject ?? new JsonObject();
        var result = new List<ResourceChange>();
        foreach (var key in Keys(old, current))
        {
            var left = old[key] as JsonObject;
            var right = current[key] as JsonObject;
            if (JsonNode.DeepEquals(left, right)) continue;
            var action = left is null ? "add" : right is null ? "remove" : "modify";
            var fields = action == "modify"
                ? Keys(left!["Properties"] as JsonObject ?? new JsonObject(), right!["Properties"] as JsonObject ?? new JsonObject())
                    .Where(field => !JsonNode.DeepEquals(left["Properties"]?[field], right["Properties"]?[field]))
                    .Concat(Keys(left, right).Where(field => field != "Properties" && !JsonNode.DeepEquals(left[field], right[field]))).ToArray()
                : [];
            var type = Value((right ?? left)!, "Type");
            result.Add(new ResourceChange(stack, key, type, action, fields, action == "remove" || type.StartsWith("AWS::IAM::", StringComparison.Ordinal))
            {
                Retained = action == "remove" && Maybe(left!, "DeletionPolicy") is "Retain" or "RetainExceptOnCreate",
            });
        }
        foreach (var section in new[] { "Outputs", "Parameters", "Conditions", "Mappings" })
        {
            var left = before[section] as JsonObject ?? new JsonObject();
            var right = after[section] as JsonObject ?? new JsonObject();
            foreach (var key in Keys(left, right))
                if (!left.ContainsKey(key) || !right.ContainsKey(key) || !JsonNode.DeepEquals(left[key], right[key]))
                    result.Add(new ResourceChange(stack, $"{section}.{key}", $"CloudFormation::{section}",
                        !left.ContainsKey(key) ? "add" : !right.ContainsKey(key) ? "remove" : "modify", [section], !right.ContainsKey(key)));
        }
        return result;
    }

    /// <summary>Routes deployed without the JWT authorizer on purpose: the anonymous free-book routes (docs/BOOK_LIBRARY.md) and the
    /// metadata of the catalog for a guest (docs/CATALOG.md).</summary>
    internal static readonly IReadOnlySet<string> PublicRoutes = new HashSet<string>(StringComparer.Ordinal)
    {
        "GET /v1/library/free-books", "GET /v1/library/free-books/{id}/download",
        "GET /v1/catalog/public-books", "GET /v1/catalog/public-books/{id}",
        // Store server notifications: the handler accepts them only with Apple's or Google's signature (OperatorStackParts.PublicRoutes).
        "POST /v1/purchases/apple/notifications", "POST /v1/purchases/google/notifications",
    };

    internal static bool IsPublicRoute(string routeKey) => PublicRoutes.Contains(routeKey);

    internal static Dictionary<string, CdkArtifact> Assembly(ControlConfig config, string path)
    {
        var manifest = Read<CdkManifest>(Inside(path, "manifest.json"));
        var artifacts = (manifest.Artifacts ?? new Dictionary<string, CdkArtifact>()).Where(field => field.Value.Type == "aws:cloudformation:stack").ToDictionary(
            field => field.Value.Properties?.StackName.Value ?? field.Key, field => field.Value, StringComparer.Ordinal);
        if (!artifacts.Keys.ToHashSet(StringComparer.Ordinal).SetEquals(config.ExpectedStacks()) ||
            artifacts.Values.Any(artifact => artifact.Environment.Value != $"aws://{config.Account}/{ControlConfig.Region}"))
            throw new ControlError("Состав или окружение стеков не совпадает с ожидаемым prod.");
        foreach (var artifact in artifacts.Values)
        {
            var template = Read<RouteTemplate>(Inside(path, artifact.TemplateFile));
            foreach (var resource in (template.Resources.Value ?? []).Values.Where(row => row.Type.Value == "AWS::ApiGatewayV2::Route"))
            {
                var props = resource.Properties.Value ?? throw new ControlError("Отсутствует поле Properties.");
                if (props.AuthorizationType.Value != "JWT" && !IsPublicRoute(props.RouteKey.Value ?? ""))
                    throw new ControlError($"План содержит незащищённый API-маршрут {props.RouteKey.Value}.");
            }
        }
        return artifacts;
    }

    public static async Task<List<ResourceChange>> PreparedChanges(ControlAws aws, string area, Dictionary<string, CdkArtifact> artifacts, IReadOnlyList<StackSnapshot> baseline)
    {
        var result = new List<ResourceChange>();
        foreach (var (name, artifact) in artifacts)
        {
            var after = ReadTemplate(Inside(area, artifact.TemplateFile));
            var previous = baseline.FirstOrDefault(row => row.Name == name && row.Status != "NOT_DEPLOYED");
            var before = new JsonObject();
            if (previous is not null)
            {
                var stored = await aws.Template(name);
                before = stored as JsonObject ?? JsonNode.Parse(stored.GetValue<string>())!.AsObject();
            }
            result.AddRange(Changes(before, after, name));
        }
        return result;
    }

    // A synthesized template is an open CloudFormation document; see Changes.
    private static JsonObject ReadTemplate(string path) => JsonNode.Parse(File.ReadAllText(path))?.AsObject() ?? throw new ControlError("Ожидался JSON-объект.");

    private static T Read<T>(string path)
    {
        try { return JsonSerializer.Deserialize<T>(File.ReadAllText(path)) ?? throw new ControlError("Ожидался JSON-объект."); }
        catch (JsonException) { throw new ControlError("Ожидался JSON-объект."); }
    }

    internal static void ValidatePlan(string plans, PreparedPlan plan, ControlConfig config, OperationRequest body, long now)
    {
        if (plan.Action != "prepare" || plan.State != "ready") throw new ControlError("Сначала подготовьте новый план.");
        if (body.Confirm.Value != $"{config.Account}/{Required(plan.Tag, "tag")}") throw new ControlError("Подтверждение должно совпадать с номером проекта и выбранным тегом.");
        if (now - (plan.PreparedAt ?? 0) > 3600) throw new ControlError("План старше часа. Подготовьте его заново.");
        if (plan.ConfigHash != Digest(config.Raw)) throw new ControlError("Настройки изменились. Подготовьте план заново.");
        if (plan.ArtifactHash != TreeDigest(Inside(plans, Required(plan.Id, "id"))))
            throw new ControlError("Файлы подготовленной версии изменились. Подготовьте план заново.");
    }

    public static async Task<DeploymentSummary> Summary(string root, ControlConfig config, Discovery discovery, JsonArray jobs, IReadOnlyList<ReleaseTag> tags, string? tag)
    {
        var candidates = tags.Where(row => row.OperatorSupported).ToArray();
        var selected = string.IsNullOrEmpty(tag) ? candidates.FirstOrDefault() : candidates.FirstOrDefault(row => row.Tag == tag);
        if (!string.IsNullOrEmpty(tag) && selected is null) throw new ControlError("Выберите CI-тег из списка доступных версий.");
        var stacks = discovery.Stacks.Where(row => config.ExpectedStacks().Contains(row.Name)).ToArray();
        var deployed = stacks.Select(row => new DeployedStack(row.Name, row.Status, row.Tags.GetValueOrDefault("ControlReleaseTag"),
            row.Tags.GetValueOrDefault("ControlRevision"))).ToArray();
        var notes = new List<string>();
        var changes = new List<StackComparison>();
        var books = false;
        try { config.DeploymentContext(); }
        catch (ControlError error) { notes.Add(error.Message); }
        if (selected is not null)
        {
            var sha = selected.Sha;
            if (!Commit(sha)) throw new ControlError("Некорректная ревизия версии.");
            var git = new Git(root);
            books = (await git.Run("ls-tree", "--name-only", sha, "backend/book_alignment/api.py",
                "backend/dotnet/ForeignLanguageLearner.Books/BookWorker.cs",
                "backend/dotnet/ForeignLanguageLearner.PrivateCloud/Books/BookWorker.cs")).Length > 0;
            foreach (var row in deployed)
            {
                var current = row.Sha;
                string[]? files = null;
                if (current is not null && Commit(current))
                {
                    try { files = (await git.Run("diff", "--name-only", current, sha, "--", "backend", "infra", "scripts/build-cloud.py",
                        "tools/deployment", "global.json", "Directory.Build.props", "Directory.Build.targets")).Split('\n', StringSplitOptions.RemoveEmptyEntries); }
                    catch (IOException) { }
                }
                changes.Add(new StackComparison(row.Name, row.Tag, selected.Tag, current == sha, files));
            }
            if (!books) notes.Add("В выбранном теге ещё нет книжного alignment.");
        }
        else notes.Add("Нет совместимого CI-тега. Получите теги после успешного CI основной ветки.");
        var components = new List<BookComponent>();
        AddComponent("API книжного alignment", "AWS::ApiGatewayV2::Route", id => id.StartsWith("Books", StringComparison.Ordinal));
        AddComponent("Хранилище S3 для книг", "AWS::S3::Bucket", id => id.Contains("BooksArtifacts", StringComparison.Ordinal) || id == "BookAlignmentBucket");
        AddComponent("Запросы и история DynamoDB", "AWS::DynamoDB::Table", id => id.Contains("BooksRequests", StringComparison.Ordinal));
        AddComponent("Очередь SQS", "AWS::SQS::Queue", id => id.Contains("BooksQueue", StringComparison.Ordinal));
        AddComponent("Сервис книжного worker ECS", "AWS::ECS::Service", id => id.Contains("BooksWorkers", StringComparison.Ordinal));
        if (books && components.Any(row => !row.Deployed))
            notes.Add("Нужен immutable-образ с книжным worker. Проверьте digest, затем подготовьте план операторских стеков.");
        var ready = jobs.OfType<JsonObject>().FirstOrDefault(row => OperationHeader.Of(row) is { Action: "prepare", State: "ready" } header &&
            header.AccountId == config.Account && header.Tag == selected?.Tag);
        PlanProjection? projected = null;
        if (ready is not null)
        {
            var plan = PreparedPlan.Of(ready);
            var invalid = new List<string>();
            var prepared = plan.PreparedAt ?? 0;
            if (DateTimeOffset.UtcNow.ToUnixTimeSeconds() - prepared > 3600) invalid.Add("План старше часа; подготовьте его заново.");
            if (plan.Region != ControlConfig.Region) invalid.Add("Регион плана не совпадает с настройками.");
            if (plan.ConfigHash != Digest(config.Raw)) invalid.Add("Настройки изменились после подготовки.");
            var baseline = (plan.Baseline ?? []).Where(row => config.ExpectedStacks().Contains(row.Name)).ToDictionary(row => row.Name, Digest);
            if (baseline.Count != stacks.Length || stacks.Any(row => baseline.GetValueOrDefault(row.Name) != Digest(row)))
                invalid.Add("Состояние AWS изменилось после подготовки.");
            projected = new PlanProjection(Required(plan.Id, "id"), prepared, invalid.Count == 0, invalid, prepared + 3600, plan.ResourceChanges, plan.Tag);
        }
        return new DeploymentSummary(selected, deployed, changes, components, notes, projected, Stamp());

        void AddComponent(string name, string type, Func<string, bool> predicate) => components.Add(new BookComponent(
            name, ControlMonitoring.Resources(discovery, type).Any(row => predicate(row.LogicalId)), books));
    }

    private static IEnumerable<string> Keys(JsonObject left, JsonObject right) =>
        left.Select(field => field.Key).Union(right.Select(field => field.Key), StringComparer.Ordinal).Order(StringComparer.Ordinal);
    internal static bool Commit(string sha) => Regex.IsMatch(sha, @"\A[a-f0-9]{40}\z");
}

/// <summary>A row of a prepared plan's <c>resource_changes</c> (also saved as <c>resource-changes.json</c>); <c>retained</c> is written
/// for resource rows only.</summary>
internal sealed record ResourceChange(
    [property: JsonPropertyName("stack")] string Stack,
    [property: JsonPropertyName("logical_id")] string LogicalId,
    [property: JsonPropertyName("type")] string Type,
    [property: JsonPropertyName("action")] string Action,
    [property: JsonPropertyName("changed_fields")] IReadOnlyList<string> ChangedFields,
    [property: JsonPropertyName("review"), JsonPropertyOrder(1)] bool Review)
{
    [JsonPropertyName("retained"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public bool? Retained { get; init; }
}

/// <summary>The CDK cloud assembly <c>manifest.json</c>.</summary>
internal sealed record CdkManifest([property: JsonPropertyName("artifacts")] IReadOnlyDictionary<string, CdkArtifact>? Artifacts);

internal sealed record CdkArtifact
{
    [JsonPropertyName("type")] public string? Type { get; init; }
    [JsonPropertyName("environment")] public Lenient<string> Environment { get; init; }
    [JsonPropertyName("properties")] public CdkStackProperties? Properties { get; init; }

    public string TemplateFile => Properties?.TemplateFile.Value ?? throw new ControlError("Отсутствует поле templateFile.");
}

internal sealed record CdkStackProperties
{
    [JsonPropertyName("stackName")] public Lenient<string> StackName { get; init; }
    [JsonPropertyName("templateFile")] public Lenient<string> TemplateFile { get; init; }
}

/// <summary>The part of a synthesized template that the route check reads. Template values may be intrinsic functions, so every
/// field is lenient: a non-string value reads as absent.</summary>
internal sealed record RouteTemplate([property: JsonPropertyName("Resources")] Lenient<Dictionary<string, RouteResource>> Resources);

internal sealed record RouteResource(
    [property: JsonPropertyName("Type")] Lenient<string> Type,
    [property: JsonPropertyName("Properties")] Lenient<RouteProperties> Properties);

internal sealed record RouteProperties(
    [property: JsonPropertyName("AuthorizationType")] Lenient<string> AuthorizationType,
    [property: JsonPropertyName("RouteKey")] Lenient<string> RouteKey);

/// <summary><c>/api/deployment-summary</c>.</summary>
internal sealed record DeploymentSummary(
    [property: JsonPropertyName("selected")] ReleaseTag? Selected,
    [property: JsonPropertyName("deployed")] IReadOnlyList<DeployedStack> Deployed,
    [property: JsonPropertyName("comparisons")] IReadOnlyList<StackComparison> Comparisons,
    [property: JsonPropertyName("book_components")] IReadOnlyList<BookComponent> BookComponents,
    [property: JsonPropertyName("notes")] IReadOnlyList<string> Notes,
    [property: JsonPropertyName("plan")] PlanProjection? Plan,
    [property: JsonPropertyName("checked_at")] string CheckedAt) : IPanelSection
{
    [JsonPropertyName("note")] public string Note => "Точные изменения ресурсов доступны после подготовки плана.";
    [JsonPropertyName("available")] public bool Available => true;
}

internal sealed record DeployedStack(
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("status")] string Status,
    [property: JsonPropertyName("tag")] string? Tag,
    [property: JsonPropertyName("sha")] string? Sha);

internal sealed record StackComparison(
    [property: JsonPropertyName("stack")] string Stack,
    [property: JsonPropertyName("current_tag")] string? CurrentTag,
    [property: JsonPropertyName("target_tag")] string TargetTag,
    [property: JsonPropertyName("same_revision")] bool SameRevision,
    [property: JsonPropertyName("changed_files")] IReadOnlyList<string>? ChangedFiles);

internal sealed record BookComponent(
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("deployed")] bool Deployed,
    [property: JsonPropertyName("in_selected_release")] bool InSelectedRelease);

/// <summary>The newest ready plan for the selected tag, with its <c>resource_changes</c> and <c>tag</c> as stored in the plan.</summary>
internal sealed record PlanProjection(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("prepared_at")] double PreparedAt,
    [property: JsonPropertyName("valid")] bool Valid,
    [property: JsonPropertyName("invalid_reasons")] IReadOnlyList<string> InvalidReasons,
    [property: JsonPropertyName("expires_at")] double ExpiresAt,
    [property: JsonPropertyName("resource_changes")] IReadOnlyList<ResourceChange>? ResourceChanges,
    [property: JsonPropertyName("tag")] string? Tag);
