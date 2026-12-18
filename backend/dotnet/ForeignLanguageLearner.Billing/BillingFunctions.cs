using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.CognitoIdentityProvider;
using Amazon.CognitoIdentityProvider.Model;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.Lambda.Core;
using Amazon.SecretsManager;
using Amazon.SecretsManager.Model;
using Amazon.SQS;
using Amazon.SQS.Model;
using static ForeignLanguageLearner.Billing.DynamoBillingRepository;

namespace ForeignLanguageLearner.Billing;

public sealed class BillingFunctions
{
    private const int MaxBodyBytes = 65_536;
    private static readonly RegionEndpoint Region = RegionEndpoint.EUNorth1;
    private static readonly TimeProvider Clock = TimeProvider.System;
    private static readonly IAmazonDynamoDB Dynamo = new AmazonDynamoDBClient(Region);
    private static readonly IAmazonCognitoIdentityProvider Cognito = new AmazonCognitoIdentityProviderClient(Region);
    private static readonly IAmazonSecretsManager Secrets = new AmazonSecretsManagerClient(Region);
    private static readonly IAmazonSQS Queue = new AmazonSQSClient(Region);
    private static readonly HttpClient AppleIdentityHttp = CloudHttp.CreateClient();
    private static readonly AppleIdentityTokens AppleIdentity = new(AppleIdentityHttp, Clock);
    private static readonly Lazy<AppleApplication> AppleApp = new(() => new AppleApplication(Required("APPLE_ENVIRONMENT"),
        Required("APPLE_BUNDLE_ID"), long.TryParse(Environment.GetEnvironmentVariable("APPLE_APP_ID"), NumberStyles.None,
            CultureInfo.InvariantCulture, out var appId) ? appId : null));
    private static readonly Lazy<AppleSignedDataVerifier> Verifier = new(() => new AppleSignedDataVerifier(AppleApp.Value,
        AppleTrustRoots.Load(Required("APPLE_ROOTS_PATH"))));

    public Task<JsonObject> Account(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var repo = Repository();
        var user = await Authenticate(request, repo, cancellation);
        var service = Service(repo);
        switch (request.Route)
        {
            case "GET /v1/me":
                var account = await repo.BindIdentity(new BillingIdentity(user.UserId, user.Username, user.AppleSubject, user.AuthTime), cancellation);
                return new JsonObject
                {
                    ["schema_version"] = 1, ["user_id"] = account.UserId, ["app_account_token"] = account.AppAccountToken,
                    ["apple_subject"] = user.AppleSubject,
                };
            case "GET /v1/me/entitlements":
                return await service.Status(user.UserId, cancellation);
            case "GET /v1/products":
                await service.Account(user.UserId, cancellation);
                var selected = Policy(Required("CLOUD_POLICY"));
                var products = Products().ToHashSet(StringComparer.Ordinal);
                var published = selected.Products.Where(item => item.Value.Translations > 0 && products.Contains(item.Key))
                    .Select(item => (JsonNode)new JsonObject
                    {
                        ["id"] = item.Key, ["translations"] = item.Value.Translations, ["alignments"] = item.Value.Alignments,
                    }).ToArray();
                return new JsonObject { ["schema_version"] = 1, ["products"] = new JsonArray(published), ["purchases_enabled"] = selected.Enabled && published.Length > 0 };
            default:
                throw new CloudException("NOT_FOUND", 404);
        }
    });

    public Task<JsonObject> Sync(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var repo = Repository();
        var owner = await Authenticate(request, repo, cancellation);
        var signed = request.SingleStringField("signed_transaction", MaxBodyBytes, 60_000);
        using var gateway = await Gateway(cancellation);
        return await Service(repo, gateway).Sync(owner.UserId, signed, cancellation);
    });

    public Task<JsonObject> Webhook(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var signed = request.SingleStringField("signedPayload", MaxBodyBytes, 60_000);
        using var gateway = new AppleGateway(AppleApp.Value, Verifier.Value, Products());
        await Service(Repository(), gateway).Webhook(signed, cancellation);
        return new JsonObject { ["accepted"] = true };
    });

    public Task<JsonObject> IdentityWebhook(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var signed = request.SingleStringField("payload", MaxBodyBytes, 60_000);
        var audiences = JsonSerializer.Deserialize<string[]>(Required("APPLE_IDENTITY_AUDIENCES")) ?? [];
        var item = await AppleIdentity.VerifyEvent(signed, audiences, cancellation);
        await Repository().RecordIdentityEvent(item.EventId, item.Subject, item.Type, item.OccurredAt,
            Clock.GetUtcNow().ToUnixTimeSeconds(), cancellation);
        return new JsonObject { ["accepted"] = true };
    });

    public Task<JsonObject> DeleteAccount(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var repo = Repository();
        var user = await Authenticate(request, repo, cancellation);
        var body = request.Body(MaxBodyBytes, "{}");
        if (body.ValueKind != JsonValueKind.Object || body.EnumerateObject().Count() != 1)
            throw new CloudException("INVALID_REQUEST");
        var manual = body.Child("manual_revocation").ValueKind == JsonValueKind.True;
        AppleConsent? consent = null;
        IReadOnlyDictionary<string, string>? prepared = null;
        if (!manual)
        {
            var code = body.Text("authorization_code");
            if (string.IsNullOrEmpty(code) || code.Length > 8192) throw new CloudException("INVALID_REQUEST");
            var credentials = await LoadSecret("APPLE_SIGNIN_SECRET_ARN", cancellation);
            consent = new AppleConsent(AppleIdentityHttp, AppleIdentity, Clock, Required("APPLE_NATIVE_CLIENT_ID"),
                Required("APPLE_TEAM_ID"), Required("APPLE_SIGNIN_KEY_ID"), SecretField(credentials, "private_key"));
            prepared = await consent.Prepare(code, user.AppleSubject, cancellation);
        }
        await repo.Account(user.UserId, cancellation);
        await repo.DisableAccount(user.UserId, cancellation);
        var revocation = "manual_required";
        if (consent is not null && prepared is not null)
        {
            try
            {
                await consent.Revoke(prepared, cancellation);
                revocation = "revoked";
            }
            catch (Exception error) when (error is not OperationCanceledException) { }
        }
        await DeleteIdentity(user.Username, cancellation);
        return new JsonObject
        {
            ["deleted"] = true, ["subscription_cancelled"] = false, ["apple_revocation"] = revocation,
            ["manage_subscription_url"] = "https://apps.apple.com/account/subscriptions",
        };
    });

    public async Task<JsonObject> EventWorker(JsonElement source, ILambdaContext context)
    {
        using var cancel = Deadline(context);
        var failures = new JsonArray();
        foreach (var record in source.Array("Records").Where(row => row.Text("eventName") == "INSERT"))
        {
            var item = record.Child("dynamodb");
            var id = item.Child("Keys").Child("event_id").Text("S");
            try { await ProcessEvent(Repository(), id ?? throw new InvalidDataException("Missing billing event ID"), cancel.Token); }
            catch (Exception error) when (error is not OperationCanceledException)
            {
                context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "billing_event", id, error = "reconciliation_failed" }));
                failures.Add(new JsonObject { ["itemIdentifier"] = item.Text("SequenceNumber") });
            }
        }
        return new JsonObject { ["batchItemFailures"] = failures };
    }

    public async Task<JsonObject?> Maintenance(JsonElement source, ILambdaContext context)
    {
        using var cancel = Deadline(context);
        var cancellation = cancel.Token;
        if (source.Child("Records").ValueKind == JsonValueKind.Undefined)
        {
            await Enqueue("events", cancellation);
            await Enqueue("subscriptions", cancellation);
            return null;
        }
        var failures = new JsonArray();
        foreach (var message in source.Array("Records"))
        {
            try
            {
                using var document = JsonDocument.Parse(message.Text("body") ?? "");
                var task = document.RootElement;
                var repo = Repository();
                switch (task.Text("kind"))
                {
                    case "event":
                        await ProcessEvent(repo, task.Text("id") ?? throw new InvalidDataException("Missing billing event ID"), cancellation);
                        break;
                    case "chain":
                        await ReconcileIfDue(repo, task.Text("id") ?? throw new InvalidDataException("Missing subscription chain ID"), cancellation);
                        break;
                    case "events":
                        await Scan(repo, task, true, cancellation);
                        break;
                    case "subscriptions":
                        await Scan(repo, task, false, cancellation);
                        break;
                    default:
                        throw new InvalidDataException("Unknown billing maintenance task");
                }
            }
            catch (Exception error) when (error is not OperationCanceledException)
            {
                var id = message.Text("messageId");
                context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "billing_maintenance", id, error = "reconciliation_failed" }));
                failures.Add(new JsonObject { ["itemIdentifier"] = id });
            }
        }
        return new JsonObject { ["batchItemFailures"] = failures };
    }

    private static async Task ProcessEvent(DynamoBillingRepository repo, string id, CancellationToken cancellation)
    {
        var item = await repo.Event(id, cancellation);
        if (item is null || item.State == "processed") return;
        if (item.Kind == "apple_identity" || string.IsNullOrEmpty(item.ChainId))
        {
            await Service(repo).ProcessEvent(id, cancellation);
            return;
        }
        using var gateway = await Gateway(cancellation);
        await Service(repo, gateway).ProcessEvent(id, cancellation);
    }

    private static async Task ReconcileIfDue(DynamoBillingRepository repo, string chain, CancellationToken cancellation)
    {
        var existing = await repo.Subscription(chain, cancellation);
        if (existing is null || existing.Value.VerifiedAt > Clock.GetUtcNow().ToUnixTimeSeconds() - 1800) return;
        using var gateway = await Gateway(cancellation);
        await Service(repo, gateway).Reconcile(chain, cancellation);
    }

    private static async Task Scan(DynamoBillingRepository repo, JsonElement task, bool eventTable, CancellationToken cancellation)
    {
        var keyName = eventTable ? "event_id" : "chain_key";
        var after = task.Child("cursor").Child(keyName).Text("S");
        var (items, cursor) = await repo.ScanPage(eventTable, after is null ? null : Key(keyName, after), cancellation);
        var now = Clock.GetUtcNow().ToUnixTimeSeconds();
        foreach (var item in items)
        {
            if (eventTable)
            {
                var id = DynamoBillingRepository.Required(item, "event_id");
                var expires = item.ContainsKey("delete_after") ? ReadLong(item, "delete_after") : ReadLong(item, "received_at") + 90 * 86400;
                if (expires <= now) await repo.DeleteEvent(id, cancellation);
                else if (ReadString(item, "state") == "pending") await Enqueue("event", cancellation, id);
            }
            else if (ReadLong(item, "verified_at") <= now - 1800)
                await Enqueue("chain", cancellation, DynamoBillingRepository.Required(item, "chain_id"));
        }
        if (cursor is { Count: > 0 })
            await Enqueue(eventTable ? "events" : "subscriptions", cancellation, cursor: new JsonObject
            {
                [keyName] = new JsonObject { ["S"] = DynamoBillingRepository.Required(cursor, keyName) },
            });
    }

    private static Task Enqueue(string kind, CancellationToken cancellation, string? id = null, JsonObject? cursor = null)
    {
        var task = new JsonObject { ["kind"] = kind };
        if (id is not null) task["id"] = id;
        if (cursor is not null) task["cursor"] = cursor;
        return Queue.SendMessageAsync(new SendMessageRequest { QueueUrl = Required("MAINTENANCE_QUEUE_URL"), MessageBody = task.ToJsonString() }, cancellation);
    }

    private static DynamoBillingRepository Repository() => new(Dynamo, Required("ACCOUNTS_TABLE"), Required("SUBSCRIPTIONS_TABLE"),
        Environment.GetEnvironmentVariable("BILLING_EVENTS_TABLE") ?? "", Required("APPLE_ENVIRONMENT"), Clock);

    private static async Task<CloudIdentity> Authenticate(CloudRequest request, DynamoBillingRepository repo, CancellationToken cancellation) =>
        await new CognitoIdentity(Cognito, Required("JWT_ISSUER"), Required("JWT_CLIENT_ID"), Required("JWT_SCOPE"),
            Environment.GetEnvironmentVariable("USER_POOL_ID"), async (id, ct) => (await repo.LookupAccount(id, ct))?.ValidAfter)
            .Authenticate(request, cancellation);

    private static async Task DeleteIdentity(string username, CancellationToken cancellation)
    {
        try { await Cognito.AdminDeleteUserAsync(new AdminDeleteUserRequest { UserPoolId = Required("USER_POOL_ID"), Username = username }, cancellation); }
        catch (UserNotFoundException) { }
    }

    private static BillingService Service(DynamoBillingRepository repo, AppleGateway? gateway = null)
    {
        var policy = Environment.GetEnvironmentVariable("CLOUD_POLICY");
        var usage = Environment.GetEnvironmentVariable("USAGE_TABLE");
        var projection = !string.IsNullOrEmpty(policy) && !string.IsNullOrEmpty(usage)
            ? new BillingAllowance(Dynamo, usage, Policy(policy)) : null;
        return new BillingService(repo, gateway, Clock, projection is null ? null : projection.Augment, DeleteIdentity);
    }

    private static CloudPolicy Policy(string raw) => CloudPolicy.Load(raw, Environment.GetEnvironmentVariable("ACCEPT_TRANSLATIONS") == "true",
        Environment.GetEnvironmentVariable("ACCEPT_ALIGNMENTS") == "true");

    private static async Task<AppleGateway> Gateway(CancellationToken cancellation)
    {
        var secret = await LoadSecret("APPLE_API_SECRET_ARN", cancellation);
        var credentials = new AppleServerCredentials(SecretField(secret, "private_key"), SecretField(secret, "key_id"), SecretField(secret, "issuer_id"));
        return new AppleGateway(AppleApp.Value, Verifier.Value, Products(), credentials);
    }

    private static async Task<JsonElement> LoadSecret(string variable, CancellationToken cancellation)
    {
        var value = await Secrets.GetSecretValueAsync(new GetSecretValueRequest { SecretId = Required(variable) }, cancellation);
        using var document = JsonDocument.Parse(value.SecretString);
        return document.RootElement.Clone();
    }

    private static string[] Products() => JsonSerializer.Deserialize<string[]>(Environment.GetEnvironmentVariable("APPLE_PRODUCTS") ?? "[]") ?? [];
    private static string SecretField(JsonElement value, string name) => value.Text(name) ?? throw new InvalidDataException($"Missing Apple credential field {name}");
    private static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value ? value :
        throw new InvalidOperationException($"Missing {name}");

    private static CancellationTokenSource Deadline(ILambdaContext context) => new(context.RemainingTime > TimeSpan.FromMilliseconds(200)
        ? context.RemainingTime - TimeSpan.FromMilliseconds(200) : TimeSpan.Zero);

    private static async Task<JsonObject> Api(JsonElement source, ILambdaContext context, Func<CloudRequest, CancellationToken, Task<JsonObject>> action)
    {
        using var deadline = Deadline(context);
        var request = new CloudRequest(source);
        try { return Response(200, await action(request, deadline.Token)); }
        catch (CloudException error) { return Error(error.Code, error.Status); }
        catch (Exception) { return Error("BILLING_TEMPORARILY_UNAVAILABLE", 503); }

        JsonObject Error(string code, int status)
        {
            if (status >= 500) context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "billing_api", request_id = request.RequestId, error = code }));
            return Response(status, new JsonObject { ["error"] = new JsonObject { ["code"] = code } });
        }
    }

    private static JsonObject Response(int status, JsonObject value) => new()
    {
        ["statusCode"] = status, ["headers"] = new JsonObject { ["content-type"] = "application/json", ["cache-control"] = "no-store" },
        ["body"] = value.ToJsonString(),
    };
}
