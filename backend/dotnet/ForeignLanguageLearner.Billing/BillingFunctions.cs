using System.Globalization;
using System.Text;
using System.Text.Json;
using Amazon;
using Amazon.CognitoIdentityProvider;
using Amazon.CognitoIdentityProvider.Model;
using Amazon.DynamoDBv2;
using Amazon.Lambda.Core;
using Amazon.SecretsManager;
using Amazon.SecretsManager.Model;
using Amazon.SQS;
using Amazon.SQS.Model;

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

    public Task<CloudResponse> Account(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var repo = Repository();
        var user = await Authenticate(request, repo, cancellation);
        var service = Service(repo);
        switch (request.Route)
        {
            case "GET /v1/me":
                var account = await repo.BindIdentity(new BillingIdentity(user.UserId, user.Username, user.AppleSubject, user.AuthTime), cancellation);
                return new AccountResponse { UserId = account.UserId, AppAccountToken = account.AppAccountToken, AppleSubject = user.AppleSubject };
            case "GET /v1/me/entitlements":
                return await service.Status(user.UserId, cancellation);
            case "GET /v1/products":
                await service.Account(user.UserId, cancellation);
                var selected = Policy(Required("CLOUD_POLICY"));
                var products = Products().ToHashSet(StringComparer.Ordinal);
                var published = selected.Products.Where(item => item.Value.Translations > 0 && products.Contains(item.Key))
                    .Select(item => new ProductOffer { Id = item.Key, Translations = item.Value.Translations, Alignments = item.Value.Alignments })
                    .ToArray();
                return new ProductsResponse { Products = published, PurchasesEnabled = selected.Enabled && published.Length > 0 };
            default:
                throw new CloudException("NOT_FOUND", 404);
        }
    });

    public Task<CloudResponse> Sync(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var repo = Repository();
        var owner = await Authenticate(request, repo, cancellation);
        var signed = request.SingleStringField("signed_transaction", MaxBodyBytes, 60_000);
        using var gateway = await Gateway(cancellation);
        return await Service(repo, gateway).Sync(owner.UserId, signed, cancellation);
    });

    public Task<CloudResponse> Webhook(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var signed = request.SingleStringField("signedPayload", MaxBodyBytes, 60_000);
        using var gateway = new AppleGateway(AppleApp.Value, Verifier.Value, Products());
        await Service(Repository(), gateway).Webhook(signed, cancellation);
        return new AcceptedResponse();
    });

    public Task<CloudResponse> IdentityWebhook(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var signed = request.SingleStringField("payload", MaxBodyBytes, 60_000);
        var audiences = JsonSerializer.Deserialize<string[]>(Required("APPLE_IDENTITY_AUDIENCES")) ?? [];
        var item = await AppleIdentity.VerifyEvent(signed, audiences, cancellation);
        await Repository().RecordIdentityEvent(item.EventId, item.Subject, BillingStates.Parse<AppleIdentityEventType>(item.Type), item.OccurredAt,
            Clock.GetUtcNow().ToUnixTimeSeconds(), cancellation);
        return new AcceptedResponse();
    });

    public Task<CloudResponse> DeleteAccount(JsonElement source, ILambdaContext context) => Api(source, context, async (request, cancellation) =>
    {
        var repo = Repository();
        var user = await Authenticate(request, repo, cancellation);
        // The body must hold exactly one member, duplicates included, so it is checked as written rather than deserialized.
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
                Required("APPLE_TEAM_ID"), Required("APPLE_SIGNIN_KEY_ID"), SecretField(credentials?.PrivateKey, "private_key"));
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
        return new DeleteAccountResponse { AppleRevocation = revocation };
    });

    public async Task<CloudBatchResponse> EventWorker(JsonElement source, ILambdaContext context)
    {
        using var cancel = Deadline(context);
        var failures = new List<CloudBatchFailure>();
        foreach (var record in (Read<DynamoStreamEvent>(source)?.Records ?? []).Where(row => row?.EventName == "INSERT"))
        {
            var item = record!.Change;
            var id = item?.KeyText("event_id");
            try { await ProcessEvent(Repository(), id ?? throw new InvalidDataException("Missing billing event ID"), cancel.Token); }
            catch (Exception error) when (error is not OperationCanceledException)
            {
                context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "billing_event", id, error = "reconciliation_failed" }));
                failures.Add(new CloudBatchFailure { ItemIdentifier = item?.SequenceNumber });
            }
        }
        return new CloudBatchResponse { BatchItemFailures = failures };
    }

    public async Task<CloudBatchResponse?> Maintenance(JsonElement source, ILambdaContext context)
    {
        using var cancel = Deadline(context);
        var cancellation = cancel.Token;
        var batch = Read<SqsEvent>(source);
        if (batch is not { HasRecords: true })
        {
            await Enqueue(new BillingMaintenanceTask { Kind = "events" }, cancellation);
            await Enqueue(new BillingMaintenanceTask { Kind = "subscriptions" }, cancellation);
            return null;
        }
        var failures = new List<CloudBatchFailure>();
        foreach (var message in batch.Records ?? [])
        {
            try
            {
                var task = CloudJson.ReadObject<BillingMaintenanceTask>(Encoding.UTF8.GetBytes(message?.Body ?? ""));
                var repo = Repository();
                switch (task?.Kind)
                {
                    case "event":
                        await ProcessEvent(repo, task.Id ?? throw new InvalidDataException("Missing billing event ID"), cancellation);
                        break;
                    case "chain":
                        await ReconcileIfDue(repo, task.Id ?? throw new InvalidDataException("Missing subscription chain ID"), cancellation);
                        break;
                    case "events":
                        await SweepEvents(repo, task.Cursor?.EventId?.S, cancellation);
                        break;
                    case "subscriptions":
                        await SweepSubscriptions(repo, task.Cursor?.ChainKey?.S, cancellation);
                        break;
                    default:
                        throw new InvalidDataException("Unknown billing maintenance task");
                }
            }
            catch (Exception error) when (error is not OperationCanceledException)
            {
                var id = message?.MessageId;
                context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "billing_maintenance", id, error = "reconciliation_failed" }));
                failures.Add(new CloudBatchFailure { ItemIdentifier = id });
            }
        }
        return new CloudBatchResponse { BatchItemFailures = failures };
    }

    private static async Task ProcessEvent(DynamoBillingRepository repo, string id, CancellationToken cancellation)
    {
        var item = await repo.Event(id, cancellation);
        if (item is null || item.State == BillingEventState.Processed) return;
        if (item.Kind == BillingEventKind.AppleIdentity || string.IsNullOrEmpty(item.ChainId))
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

    /// <summary>Deletes expired events and queues pending ones, one page after <paramref name="after"/>, then queues the next page.</summary>
    private static async Task SweepEvents(DynamoBillingRepository repo, string? after, CancellationToken cancellation)
    {
        var (items, cursor) = await repo.ScanEvents(after, cancellation);
        var now = Clock.GetUtcNow().ToUnixTimeSeconds();
        foreach (var item in items)
        {
            var id = item.EventId ?? throw new InvalidDataException("Missing billing field event_id");
            var expires = item.DeleteAfter ?? item.ReceivedAt + 90 * 86400;
            if (expires <= now) await repo.DeleteEvent(id, cancellation);
            else if (item.State == BillingEventState.Pending) await Enqueue(new BillingMaintenanceTask { Kind = "event", Id = id }, cancellation);
        }
        if (cursor is not null)
            await Enqueue(new BillingMaintenanceTask { Kind = "events", Cursor = new BillingSweepCursor { EventId = new DynamoStreamValue { S = cursor } } },
                cancellation);
    }

    /// <summary>Queues the chains not verified for 30 minutes, one page after <paramref name="after"/>, then queues the next page.</summary>
    private static async Task SweepSubscriptions(DynamoBillingRepository repo, string? after, CancellationToken cancellation)
    {
        var (items, cursor) = await repo.ScanSubscriptions(after, cancellation);
        var now = Clock.GetUtcNow().ToUnixTimeSeconds();
        foreach (var item in items.Where(item => item.VerifiedAt <= now - 1800))
            await Enqueue(new BillingMaintenanceTask
            {
                Kind = "chain", Id = item.ChainId ?? throw new InvalidDataException("Missing billing field chain_id"),
            }, cancellation);
        if (cursor is not null)
            await Enqueue(new BillingMaintenanceTask
            {
                Kind = "subscriptions", Cursor = new BillingSweepCursor { ChainKey = new DynamoStreamValue { S = cursor } },
            }, cancellation);
    }

    private static Task Enqueue(BillingMaintenanceTask task, CancellationToken cancellation) => Queue.SendMessageAsync(new SendMessageRequest
    {
        QueueUrl = Required("MAINTENANCE_QUEUE_URL"), MessageBody = JsonSerializer.Serialize(task, CloudJsonOptions.Wire),
    }, cancellation);

    /// <summary>Reads a Lambda event; an event whose root is not an object reads as <c>null</c>.</summary>
    private static T? Read<T>(JsonElement source) where T : class =>
        source.ValueKind == JsonValueKind.Object ? source.Deserialize<T>(CloudJsonOptions.Wire) : null;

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
        var credentials = new AppleServerCredentials(SecretField(secret?.PrivateKey, "private_key"), SecretField(secret?.KeyId, "key_id"),
            SecretField(secret?.IssuerId, "issuer_id"));
        return new AppleGateway(AppleApp.Value, Verifier.Value, Products(), credentials);
    }

    /// <summary>Reads an Apple credentials secret; a secret that is not a JSON object has no fields.</summary>
    private static async Task<AppleSecret?> LoadSecret(string variable, CancellationToken cancellation)
    {
        var value = await Secrets.GetSecretValueAsync(new GetSecretValueRequest { SecretId = Required(variable) }, cancellation);
        return CloudJson.ReadObject<AppleSecret>(Encoding.UTF8.GetBytes(value.SecretString));
    }

    private static string[] Products() => JsonSerializer.Deserialize<string[]>(Environment.GetEnvironmentVariable("APPLE_PRODUCTS") ?? "[]") ?? [];
    private static string SecretField(string? value, string name) => value ?? throw new InvalidDataException($"Missing Apple credential field {name}");
    private static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value ? value :
        throw new InvalidOperationException($"Missing {name}");

    private static CancellationTokenSource Deadline(ILambdaContext context) => new(context.RemainingTime > TimeSpan.FromMilliseconds(200)
        ? context.RemainingTime - TimeSpan.FromMilliseconds(200) : TimeSpan.Zero);

    private static async Task<CloudResponse> Api(JsonElement source, ILambdaContext context, Func<CloudRequest, CancellationToken, Task<object>> action)
    {
        using var deadline = Deadline(context);
        var request = new CloudRequest(source);
        try { return CloudResponse.Json(200, await action(request, deadline.Token)); }
        catch (CloudException error) { return Error(error.Code, error.Status); }
        catch (Exception) { return Error("BILLING_TEMPORARILY_UNAVAILABLE", 503); }

        CloudResponse Error(string code, int status)
        {
            if (status >= 500) context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "billing_api", request_id = request.RequestId, error = code }));
            return CloudResponse.Error(status, code);
        }
    }
}
