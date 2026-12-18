using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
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

    internal static JsonArray Changes(JsonObject before, JsonObject after, string stack)
    {
        var old = before["Resources"] as JsonObject ?? new JsonObject();
        var current = after["Resources"] as JsonObject ?? new JsonObject();
        var result = new JsonArray();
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
            result.Add(new JsonObject { ["stack"] = stack, ["logical_id"] = key, ["type"] = type, ["action"] = action, ["changed_fields"] = JsonSerializer.SerializeToNode(fields),
                ["retained"] = action == "remove" && Maybe(left!, "DeletionPolicy") is "Retain" or "RetainExceptOnCreate",
                ["review"] = action == "remove" || type.StartsWith("AWS::IAM::", StringComparison.Ordinal) });
        }
        foreach (var section in new[] { "Outputs", "Parameters", "Conditions", "Mappings" })
        {
            var left = before[section] as JsonObject ?? new JsonObject();
            var right = after[section] as JsonObject ?? new JsonObject();
            foreach (var key in Keys(left, right))
                if (!left.ContainsKey(key) || !right.ContainsKey(key) || !JsonNode.DeepEquals(left[key], right[key]))
                    result.Add(new JsonObject { ["stack"] = stack, ["logical_id"] = $"{section}.{key}", ["type"] = $"CloudFormation::{section}",
                        ["action"] = !left.ContainsKey(key) ? "add" : !right.ContainsKey(key) ? "remove" : "modify",
                        ["changed_fields"] = new JsonArray(section), ["review"] = !right.ContainsKey(key) });
        }
        return result;
    }

    internal static Dictionary<string, JsonObject> Assembly(ControlConfig config, string path)
    {
        var manifest = Read(Inside(path, "manifest.json"));
        var artifacts = manifest["artifacts"]!.AsObject().Where(field => field.Value?["type"]?.ToString() == "aws:cloudformation:stack").ToDictionary(
            field => field.Value!["properties"]?["stackName"]?.ToString() ?? field.Key, field => field.Value!.AsObject(), StringComparer.Ordinal);
        if (!artifacts.Keys.ToHashSet(StringComparer.Ordinal).SetEquals(config.ExpectedStacks()) ||
            artifacts.Values.Any(artifact => Maybe(artifact, "environment") != $"aws://{config.Account}/{ControlConfig.Region}"))
            throw new ControlError("Состав или окружение стеков не совпадает с ожидаемым prod.");
        foreach (var artifact in artifacts.Values)
        {
            var template = Read(Inside(path, Value(artifact["properties"]!.AsObject(), "templateFile")));
            var resources = template["Resources"] as JsonObject ?? new JsonObject();
            foreach (var resource in resources.Select(field => field.Value!.AsObject()).Where(row => Maybe(row, "Type") == "AWS::ApiGatewayV2::Route"))
            {
                var props = resource["Properties"]!.AsObject();
                if (Maybe(props, "AuthorizationType") != "JWT" && !(Maybe(props, "RouteKey") ?? "").StartsWith("POST /v1/webhooks/", StringComparison.Ordinal))
                    throw new ControlError("План содержит незащищённый API-маршрут.");
            }
        }
        return artifacts;
    }

    public static async Task<JsonArray> PreparedChanges(ControlAws aws, string area, Dictionary<string, JsonObject> artifacts, JsonArray baseline)
    {
        var result = new JsonArray();
        foreach (var (name, artifact) in artifacts)
        {
            var relative = Value(artifact["properties"]!.AsObject(), "templateFile");
            var after = Read(Inside(area, relative));
            var previous = baseline.OfType<JsonObject>().FirstOrDefault(row => Value(row, "name") == name && Value(row, "status") != "NOT_DEPLOYED");
            var before = new JsonObject();
            if (previous is not null)
            {
                var stored = await aws.Template(name);
                before = stored as JsonObject ?? JsonNode.Parse(stored.GetValue<string>())!.AsObject();
            }
            foreach (var change in Changes(before, after, name)) result.Add(change!.DeepClone());
        }
        return result;
    }

    internal static void ValidatePlan(string plans, JsonObject plan, ControlConfig config, JsonObject body, long now)
    {
        if (Maybe(plan, "action") != "prepare" || Maybe(plan, "state") != "ready") throw new ControlError("Сначала подготовьте новый план.");
        if (Maybe(body, "confirm") != $"{config.Account}/{Value(plan, "tag")}") throw new ControlError("Подтверждение должно совпадать с номером проекта и выбранным тегом.");
        if (now - (plan["prepared_at"]?.GetValue<double>() ?? 0) > 3600) throw new ControlError("План старше часа. Подготовьте его заново.");
        if (Maybe(plan, "config_hash") != Digest(config.Raw)) throw new ControlError("Настройки изменились. Подготовьте план заново.");
        if (Maybe(plan, "artifact_hash") != TreeDigest(Inside(plans, Value(plan, "id"))))
            throw new ControlError("Файлы подготовленной версии изменились. Подготовьте план заново.");
    }

    public static async Task<JsonObject> Summary(string root, ControlConfig config, JsonObject discovery, JsonArray jobs, JsonArray tags, string? tag)
    {
        var candidates = tags.OfType<JsonObject>().Where(row => !config.IsOperator || row["operator_supported"]?.GetValue<bool>() == true).ToArray();
        var selected = string.IsNullOrEmpty(tag) ? candidates.FirstOrDefault() : candidates.FirstOrDefault(row => Value(row, "tag") == tag);
        if (!string.IsNullOrEmpty(tag) && selected is null) throw new ControlError("Выберите CI-тег из списка доступных версий.");
        var stacks = Objects(discovery, "stacks").Where(row => config.ExpectedStacks().Contains(Value(row, "name"))).ToArray();
        var deployed = new JsonArray(stacks.Select(row => new JsonObject { ["name"] = Value(row, "name"), ["status"] = Value(row, "status"),
            ["tag"] = row["tags"]?["ControlReleaseTag"]?.DeepClone(), ["sha"] = row["tags"]?["ControlRevision"]?.DeepClone() }).ToArray());
        var notes = new JsonArray();
        var changes = new JsonArray();
        var books = false;
        try { config.DeploymentContext(); }
        catch (ControlError error) { notes.Add(error.Message); }
        if (selected is not null)
        {
            var sha = Value(selected, "sha");
            if (!Commit(sha)) throw new ControlError("Некорректная ревизия версии.");
            var git = new Git(root);
            books = (await git.Run("ls-tree", "--name-only", sha, "backend/book_alignment/api.py",
                "backend/dotnet/ForeignLanguageLearner.PrivateCloud/Books/BookWorker.cs")).Length > 0;
            foreach (var row in deployed.OfType<JsonObject>())
            {
                var current = Maybe(row, "sha");
                string[]? files = null;
                if (current is not null && Commit(current))
                {
                    try { files = (await git.Run("diff", "--name-only", current, sha, "--", "backend", "infra", "scripts/build-cloud.py",
                        "tools/deployment", "global.json", "Directory.Build.props", "Directory.Build.targets")).Split('\n', StringSplitOptions.RemoveEmptyEntries); }
                    catch (IOException) { }
                }
                changes.Add(new JsonObject { ["stack"] = Value(row, "name"), ["current_tag"] = row["tag"]?.DeepClone(), ["target_tag"] = Value(selected, "tag"),
                    ["same_revision"] = current == sha, ["changed_files"] = JsonSerializer.SerializeToNode(files) });
            }
            if (!books && config.IsOperator) notes.Add("В выбранном теге ещё нет книжного alignment.");
        }
        else notes.Add("Нет совместимого CI-тега. Получите теги после успешного CI основной ветки.");
        var components = new JsonArray();
        AddComponent("API книжного alignment", "AWS::ApiGatewayV2::Route", id => id.StartsWith("Books", StringComparison.Ordinal));
        AddComponent("Хранилище S3 для книг", "AWS::S3::Bucket", id => id.Contains("BooksArtifacts", StringComparison.Ordinal) || id == "BookAlignmentBucket");
        AddComponent("Запросы и история DynamoDB", "AWS::DynamoDB::Table", id => id.Contains("BooksRequests", StringComparison.Ordinal));
        AddComponent("Очередь SQS", "AWS::SQS::Queue", id => id.Contains("BooksQueue", StringComparison.Ordinal));
        AddComponent("Сервис книжного worker ECS", "AWS::ECS::Service", id => id.Contains("BooksWorkers", StringComparison.Ordinal));
        if (books && components.Any(row => row!["deployed"]!.GetValue<bool>() == false))
            notes.Add("Нужен immutable-образ с книжным worker. Проверьте digest, затем подготовьте план операторских стеков.");
        var plan = jobs.OfType<JsonObject>().FirstOrDefault(row => Maybe(row, "action") == "prepare" && Maybe(row, "state") == "ready" &&
            Maybe(row, "account_id") == config.Account && Maybe(row, "tag") == selected?["tag"]?.ToString());
        JsonObject? projected = null;
        if (plan is not null)
        {
            var invalid = new JsonArray();
            var prepared = plan["prepared_at"]?.GetValue<double>() ?? 0;
            if (DateTimeOffset.UtcNow.ToUnixTimeSeconds() - prepared > 3600) invalid.Add("План старше часа; подготовьте его заново.");
            if (Maybe(plan, "region") != ControlConfig.Region) invalid.Add("Регион плана не совпадает с настройками.");
            if (Maybe(plan, "config_hash") != Digest(config.Raw)) invalid.Add("Настройки изменились после подготовки.");
            var baseline = Objects(plan, "baseline").Where(row => config.ExpectedStacks().Contains(Value(row, "name"))).ToDictionary(row => Value(row, "name"), Digest);
            if (baseline.Count != stacks.Length || stacks.Any(row => baseline.GetValueOrDefault(Value(row, "name")) != Digest(row)))
                invalid.Add("Состояние AWS изменилось после подготовки.");
            projected = new JsonObject { ["id"] = Value(plan, "id"), ["prepared_at"] = prepared, ["valid"] = invalid.Count == 0,
                ["invalid_reasons"] = invalid, ["expires_at"] = prepared + 3600, ["resource_changes"] = plan["resource_changes"]?.DeepClone(), ["tag"] = plan["tag"]?.DeepClone() };
        }
        return new JsonObject { ["selected"] = selected?.DeepClone(), ["deployed"] = deployed, ["comparisons"] = changes, ["book_components"] = components,
            ["notes"] = notes, ["plan"] = projected, ["checked_at"] = Stamp(), ["note"] = "Точные изменения ресурсов доступны после подготовки плана." };

        void AddComponent(string name, string type, Func<string, bool> predicate) => components.Add(new JsonObject
        {
            ["name"] = name, ["deployed"] = ControlMonitoring.Resources(discovery, type).Any(row => predicate(Value(row, "logical_id"))), ["in_selected_release"] = books,
        });
    }

    private static IEnumerable<string> Keys(JsonObject left, JsonObject right) =>
        left.Select(field => field.Key).Union(right.Select(field => field.Key), StringComparer.Ordinal).Order(StringComparer.Ordinal);
    internal static bool Commit(string sha) => Regex.IsMatch(sha, @"\A[a-f0-9]{40}\z");
}
