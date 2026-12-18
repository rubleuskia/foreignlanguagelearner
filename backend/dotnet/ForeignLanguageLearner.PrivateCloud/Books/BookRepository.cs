using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.PrivateCloud;

internal sealed partial class BookRepository(IAmazonDynamoDB dynamo, string table, TimeProvider clock)
{
    public const string Owner = "system";
    public const long ArchiveLimit = 100_000_000;
    public const int MaxAttempts = 3;
    private static readonly string[] PublicFields = ["job_id", "title", "language", "status", "progress", "created_at", "updated_at", "error_code", "attempts", "requires_review"];
    public long Now => clock.GetUtcNow().ToUnixTimeSeconds();

    public async Task<JsonObject?> Find(string id, CancellationToken cancellation)
    {
        var response = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key(id) }, cancellation);
        return response.Item is { Count: > 0 } item ? Row(item) : null;
    }

    public async Task<JsonObject> Get(string id, CancellationToken cancellation) =>
        await Find(id, cancellation) ?? throw new CloudException("NOT_FOUND", 404);

    public async Task<JsonObject> Page(string? cursor, CancellationToken cancellation)
    {
        if (cursor is { Length: > 0 } && !Hash().IsMatch(cursor)) throw new CloudException("INVALID_CURSOR");
        var response = await dynamo.QueryAsync(new QueryRequest
        {
            TableName = table, ConsistentRead = true, ScanIndexForward = false, Limit = 50,
            KeyConditionExpression = "#owner=:owner", ExpressionAttributeNames = new() { ["#owner"] = "owner" },
            ExpressionAttributeValues = Attributes(new JsonObject { [":owner"] = Owner }),
            ExclusiveStartKey = cursor is { Length: > 0 } ? Key(cursor) : null,
        }, cancellation);
        return new JsonObject
        {
            ["jobs"] = new JsonArray((response.Items ?? []).Select(item => (JsonNode)Public(Row(item))).ToArray()),
            ["cursor"] = response.LastEvaluatedKey?.GetValueOrDefault("job_id")?.S,
        };
    }

    public async Task<JsonObject> Create(string? key, JsonElement body, CancellationToken cancellation)
    {
        var values = Validate(body);
        if (!Guid.TryParseExact(key, "D", out var guid) || !string.Equals(guid.ToString("D"), key, StringComparison.OrdinalIgnoreCase))
            throw new CloudException("INVALID_IDEMPOTENCY_KEY");
        var id = OperatorRepository.RequestId(Owner, guid.ToString("D"));
        var digest = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(values), spaced: true);
        var candidate = New(id, "awaiting_upload", 0);
        foreach (var (field, value) in values) candidate[field] = value?.DeepClone();
        candidate["fingerprint"] = digest;
        if (await Insert(candidate, cancellation)) return candidate;
        var previous = await Get(id, cancellation);
        if (previous.Text("fingerprint") != digest) throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
        return previous;
    }

    public async Task<JsonObject> AdmitCatalog(string id, JsonObject fields, bool restart, CancellationToken cancellation)
    {
        var candidate = New(id, "queued", 5);
        foreach (var (name, value) in fields) candidate[name] = value?.DeepClone();
        candidate["dispatch_state"] = "active";
        candidate["ready_at"] = 0;
        if (await Insert(candidate, cancellation)) return candidate;
        var previous = await Get(id, cancellation);
        if (!restart || !IsTerminal(previous.Text("status"))) return previous;
        try
        {
            return await Change(previous, "queued", 5, new()
            {
                ["attempts"] = 0, ["error_code"] = "", ["result"] = new JsonObject(), ["lease_until"] = 0,
            }, cancellation);
        }
        catch (CloudException error) when (error.Code == "STATE_CHANGED") { return await Get(id, cancellation); }
    }

    public async Task<JsonObject> Change(JsonObject previous, string status, int progress, JsonObject? fields, CancellationToken cancellation,
        long? leaseMustExpireBy = null)
    {
        var now = Now;
        var previousRevision = previous.Number("revision");
        var next = (JsonObject)previous.DeepClone();
        if (fields is not null)
            foreach (var (name, value) in fields) next[name] = value?.DeepClone();
        next["status"] = status;
        next["progress"] = progress;
        next["updated_at"] = now;
        next["revision"] = previousRevision + 1;
        if (status is "queued" or "downloading" or "preparing" or "aligning" or "validating" or "publishing")
        {
            next["dispatch_state"] = "active";
            next["ready_at"] = next.Copy("lease_until") ?? JsonValue.Create(0);
        }
        else
        {
            next.Remove("dispatch_state");
            next.Remove("ready_at");
        }
        if (previous.Text("status") != status)
        {
            var history = next["history"]!.AsArray();
            history.Add(new JsonObject { ["status"] = status, ["at"] = now });
            while (history.Count > 100) history.RemoveAt(0);
        }
        var condition = "revision=:revision";
        var values = new JsonObject { [":revision"] = previousRevision };
        if (previous["lease_token"]?.ToString() is { Length: > 0 } token)
        {
            condition += " AND lease_token=:lease";
            values[":lease"] = token;
        }
        if (leaseMustExpireBy is { } limit)
        {
            condition += " AND (attribute_not_exists(lease_until) OR lease_until<=:lease_expiry)";
            values[":lease_expiry"] = limit;
        }
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = table, Item = Attributes(next), ConditionExpression = condition, ExpressionAttributeValues = Attributes(values),
            }, cancellation);
            return next;
        }
        catch (ConditionalCheckFailedException) { throw new CloudException("STATE_CHANGED", 409); }
    }

    public async Task<JsonObject?> Claim(JsonObject row, CancellationToken cancellation)
    {
        var status = row.Text("status");
        var now = Now;
        if (status is "awaiting_upload" or "uploaded" || IsTerminal(status) ||
            (row["lease_until"] is not null && row.Number("lease_until") > now) || row.Number("attempts") >= MaxAttempts) return null;
        try
        {
            return await Change(row, "downloading", 10, new JsonObject
            {
                ["lease_token"] = Guid.NewGuid().ToString("D"), ["lease_until"] = now + 180, ["attempts"] = row.Number("attempts") + 1,
            }, cancellation, leaseMustExpireBy: now);
        }
        catch (CloudException error) when (error.Code == "STATE_CHANGED") { return null; }
    }

    public Task Heartbeat(JsonObject job, CancellationToken cancellation) => dynamo.UpdateItemAsync(new UpdateItemRequest
    {
        TableName = table, Key = Key(job.Text("job_id")), UpdateExpression = "SET lease_until=:until, ready_at=:until",
        ConditionExpression = "lease_token=:token AND NOT (#s IN (:success, :review, :failed))",
        ExpressionAttributeNames = new() { ["#s"] = "status" },
        ExpressionAttributeValues = Attributes(new JsonObject
        {
            [":until"] = Now + 180, [":token"] = job.Text("lease_token"),
            [":success"] = "succeeded", [":review"] = "succeeded_with_review", [":failed"] = "failed",
        }),
    }, cancellation);

    /// <summary>Fails a job whose lease expired after its last permitted attempt, so it never needs compute again.</summary>
    public async Task Exhaust(JsonObject row, CancellationToken cancellation)
    {
        try
        {
            await Change(row, "failed", (int)row.Number("progress"), new JsonObject { ["error_code"] = "INFRASTRUCTURE_FAILURE", ["lease_until"] = 0 },
                cancellation, leaseMustExpireBy: Now);
        }
        catch (CloudException error) when (error.Code == "STATE_CHANGED") { }
    }

    /// <summary>Every non-terminal dispatched job, leased or not. Index reads are eventually consistent; callers confirm each row.</summary>
    public IAsyncEnumerable<JsonObject> Active(CancellationToken cancellation) => Recovery("dispatch_state=:active",
        new JsonObject { [":active"] = "active" }, cancellation);

    public IAsyncEnumerable<JsonObject> Ready(CancellationToken cancellation) => Recovery("dispatch_state=:active AND ready_at<=:now",
        new JsonObject { [":active"] = "active", [":now"] = Now }, cancellation);

    private async IAsyncEnumerable<JsonObject> Recovery(string condition, JsonObject values,
        [System.Runtime.CompilerServices.EnumeratorCancellation] CancellationToken cancellation)
    {
        var request = new QueryRequest
        {
            TableName = table, IndexName = "Recovery", Limit = 100, KeyConditionExpression = condition, ExpressionAttributeValues = Attributes(values),
        };
        do
        {
            var page = await dynamo.QueryAsync(request, cancellation);
            foreach (var item in page.Items ?? []) yield return Row(item);
            request.ExclusiveStartKey = page.LastEvaluatedKey;
        } while (request.ExclusiveStartKey is { Count: > 0 });
    }

    public static bool IsTerminal(string status) => status is "succeeded" or "succeeded_with_review" or "failed";
    public static bool IsHash(string id) => Hash().IsMatch(id);
    public static string InputKey(JsonObject record) => $"books/{record.Text("owner")}/{record.Text("job_id")}/input.zip";
    public static JsonObject Public(JsonObject item) => new(PublicFields.Where(item.ContainsKey).Select(field => KeyValuePair.Create(field, item.Copy(field))));

    private async Task<bool> Insert(JsonObject record, CancellationToken cancellation)
    {
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = table, Item = Attributes(record), ConditionExpression = "attribute_not_exists(job_id)",
            }, cancellation);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    private JsonObject New(string id, string status, int progress)
    {
        var now = Now;
        return new JsonObject
        {
            ["owner"] = Owner, ["job_id"] = id, ["status"] = status, ["progress"] = progress, ["revision"] = 0,
            ["created_at"] = now, ["updated_at"] = now, ["attempts"] = 0,
            ["history"] = new JsonArray(new JsonObject { ["status"] = status, ["at"] = now }),
        };
    }

    private static Dictionary<string, AttributeValue> Key(string id) =>
        Attributes(new JsonObject { ["owner"] = Owner, ["job_id"] = id });

    private static JsonObject Validate(JsonElement body)
    {
        if (body.ValueKind != JsonValueKind.Object || body.EnumerateObject().Count() != 4 ||
            new[] { "title", "language", "size_bytes", "sha256" }.Any(name => !body.TryGetProperty(name, out _)))
            throw new CloudException("INVALID_PARAMETER");
        var title = body.Text("title")?.Trim();
        if (string.IsNullOrEmpty(title) || title.EnumerateRunes().Count() > 200) throw new CloudException("INVALID_TITLE");
        var language = body.Text("language");
        if (language is not ("en" or "fr" or "es" or "de" or "it" or "pl")) throw new CloudException("INVALID_LANGUAGE");
        if (body.Integer("size_bytes") is not { } size || size is <= 0 or > ArchiveLimit) throw new CloudException("INPUT_TOO_LARGE", 413);
        var sha = body.Text("sha256");
        if (sha is null || !Hash().IsMatch(sha)) throw new CloudException("INVALID_CHECKSUM");
        return new JsonObject { ["title"] = title, ["language"] = language, ["size_bytes"] = size, ["sha256"] = sha };
    }

    [GeneratedRegex(@"\A[0-9a-f]{64}\z")]
    private static partial Regex Hash();
}
