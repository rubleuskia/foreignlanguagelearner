using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.CognitoIdentityProvider;
using Amazon.DynamoDBv2;
using Amazon.Lambda.Core;
using Amazon.S3;
using Amazon.SecretsManager;
using Amazon.SecretsManager.Model;
using Amazon.SQS;
using Amazon.SQS.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Aws;

namespace ForeignLanguageLearner.Translation;

public sealed class TranslationFunctions
{
    private static readonly RegionEndpoint Region = RegionEndpoint.EUNorth1;
    private static readonly TimeProvider Clock = TimeProvider.System;
    private static readonly IAmazonDynamoDB Dynamo = new AmazonDynamoDBClient(Region);
    private static readonly IAmazonS3 S3 = new AmazonS3Client(Region);
    private static readonly IAmazonCognitoIdentityProvider Cognito = new AmazonCognitoIdentityProviderClient(Region);
    private static readonly IAmazonSecretsManager Secrets = new AmazonSecretsManagerClient(Region);
    private static readonly IAmazonSQS Queue = new AmazonSQSClient(Region);
    private static readonly HttpClient ProviderHttp = CloudHttp.CreateClient();

    public async Task<CloudResponse> RequestApi(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var cancellation = deadline.Token;
        var request = new CloudRequest(source);
        try
        {
            var repo = Repository();
            var user = await new CognitoIdentity(Cognito, Required("JWT_ISSUER"), Required("JWT_CLIENT_ID"), Required("JWT_SCOPE"),
                Environment.GetEnvironmentVariable("USER_POOL_ID"), async (id, ct) =>
                    (await repo.Account(id, ct))?.ValidAfter)
                .Authenticate(request, cancellation);
            var route = request.Route;
            if (route is not null && route.Split(' ', 2) is [_, var path] &&
                (path.StartsWith("/v1/exams", StringComparison.Ordinal) || path.StartsWith("/v1/exam-attempts", StringComparison.Ordinal)))
                return CloudResponse.Json(200, await ExamHttpApi.Route(Exams(), request, user.UserId, cancellation));
            var service = Service(repo);
            var id = request.Path("id");
            var result = route switch
            {
                "GET /v1/requests/by-key/{key}" => await service.StatusByKey(user.UserId, request.Path("key"), cancellation),
                "GET /v1/requests/{id}" => await service.Status(user.UserId, id, cancellation),
                "POST /v1/requests/{id}/cancel" => await service.Cancel(user.UserId, id, cancellation),
                "POST /v1/context-analyses" => await Submit(TranslationKind.Context),
                "POST /v1/word-explanations" => await Submit(TranslationKind.Word),
                "POST /v1/exam-assessments" => await Submit(TranslationKind.ExamAssessment),
                _ => throw new CloudException("NOT_FOUND", 404),
            };
            return CloudResponse.Json(route is "POST /v1/context-analyses" or "POST /v1/word-explanations" or "POST /v1/exam-assessments" ? 202 : 200, result);

            Task<TranslationStatusResponse> Submit(TranslationKind kind) => service.Submit(user.UserId, kind, request.Body(16_384), request.Header("Idempotency-Key"), cancellation);
        }
        catch (ExamException error)
        {
            Log(error.Code, error.Status);
            return CloudResponse.Json(error.Status, ExamErrorBody.From(error.Code, error.Details));
        }
        catch (CloudException error) { return Error(error.Code, error.Status); }
        catch (Exception) { return Error("BILLING_TEMPORARILY_UNAVAILABLE", 503); }

        CloudResponse Error(string code, int status)
        {
            Log(code, status);
            return CloudResponse.Error(status, code);
        }

        void Log(string code, int status)
        {
            if (status >= 500) context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "translation_api", request_id = request.RequestId, error = code }));
        }
    }

    public async Task<CloudBatchResponse> Dispatch(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var failures = new List<CloudBatchFailure>();
        var stream = Read<DynamoStreamEvent>(source);
        foreach (var row in (stream?.Records ?? []).Where(row => row?.EventName == "INSERT"))
        {
            var change = row!.Change;
            try
            {
                var id = change?.KeyText("request_id") ?? throw new InvalidDataException("Missing request id");
                await EnqueueRequest(id, deadline.Token);
            }
            catch (Exception error) when (error is not OperationCanceledException)
            {
                failures.Add(new CloudBatchFailure { ItemIdentifier = change?.SequenceNumber });
            }
        }
        return new CloudBatchResponse { BatchItemFailures = failures };
    }

    public async Task<CloudBatchResponse> Inference(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var secret = await Secrets.GetSecretValueAsync(new GetSecretValueRequest { SecretId = Required("OPENAI_SECRET_ARN") }, deadline.Token);
        var credentials = InferenceCredentials.Parse(secret.SecretString);
        var fallback = credentials.FallbackApiKey is { } key ? new OpenAiResponse(ProviderHttp, key) : null;
        var failover = new InferenceFailover(new OpenAiResponse(ProviderHttp, credentials.ApiKey), fallback, credentials.FallbackModel,
            new InferenceTelemetry("translation", context.Logger.LogLine, Clock));
        var service = Service(Repository(), failover);
        return await RunQueue<InferenceMessage>(source, context, async item => await service.Execute(
            item?.Id ?? throw new InvalidDataException("Missing request id"), deadline.Token));
    }

    public async Task<CloudBatchResponse?> Maintenance(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var cancellation = deadline.Token;
        if (Read<SqsEvent>(source) is not { HasRecords: true })
        {
            await EnqueueMaintenance("requests", null, cancellation);
            await EnqueueMaintenance("contents", null, cancellation);
            return null;
        }
        var repository = Repository();
        var service = Service(repository);
        return await RunQueue<MaintenanceTask>(source, context, async task =>
        {
            var kind = task?.Kind;
            if (kind is not ("contents" or "requests")) throw new InvalidDataException("Invalid translation maintenance task");
            var after = task!.Cursor?.RequestId?.S;
            if (kind == "requests")
            {
                var (rows, cursor) = await repository.ScanRequests(after, cancellation);
                foreach (var item in rows) await service.Maintain(item, EnqueueRequest, cancellation);
                if (cursor is not null) await EnqueueMaintenance(kind, cursor, cancellation);
            }
            else
            {
                var (rows, cursor) = await repository.ScanContents(after, cancellation);
                foreach (var item in rows)
                {
                    var expires = item.ExpiresAt ?? throw new InvalidDataException("Missing content expiry");
                    if (expires <= Clock.GetUtcNow().ToUnixTimeSeconds())
                        await repository.DeleteContent(item.RequestId ?? throw new InvalidDataException("Missing request id"), cancellation);
                }
                if (cursor is not null) await EnqueueMaintenance(kind, cursor, cancellation);
            }
        });
    }

    /// <summary>Runs <paramref name="action"/> for each message body of an SQS batch; a body that is not a JSON object reads as
    /// <c>null</c>, and malformed JSON fails the message.</summary>
    private static async Task<CloudBatchResponse> RunQueue<T>(JsonElement source, ILambdaContext context, Func<T?, Task> action) where T : class
    {
        var failures = new List<CloudBatchFailure>();
        foreach (var message in Read<SqsEvent>(source)?.Records ?? [])
        {
            try
            {
                var body = message?.Body ?? "";
                await action(CloudJson.ReadObject<T>(Encoding.UTF8.GetBytes(body)));
            }
            catch (Exception error) when (error is not OperationCanceledException)
            {
                var id = message?.MessageId;
                context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "translation_worker", message_id = id, error = "processing_failed" }));
                failures.Add(new CloudBatchFailure { ItemIdentifier = id });
            }
        }
        return new CloudBatchResponse { BatchItemFailures = failures };
    }

    private static Task EnqueueRequest(string id, CancellationToken cancellation) =>
        Send("TRANSLATION_QUEUE_URL", new InferenceMessage { Id = id }, cancellation);

    private static Task EnqueueMaintenance(string kind, string? cursor, CancellationToken cancellation) => Send("TRANSLATION_MAINTENANCE_URL",
        new MaintenanceTask { Kind = kind, Cursor = cursor is null ? null : new MaintenanceCursor { RequestId = new DynamoStreamValue { S = cursor } } },
        cancellation);

    private static Task Send<T>(string variable, T value, CancellationToken cancellation) => Queue.SendMessageAsync(new SendMessageRequest
    {
        QueueUrl = Required(variable), MessageBody = JsonSerializer.Serialize(value, CloudJsonOptions.Wire),
    }, cancellation);

    /// <summary>Reads a Lambda event; an event whose root is not an object reads as <c>null</c>.</summary>
    private static T? Read<T>(JsonElement source) where T : class =>
        source.ValueKind == JsonValueKind.Object ? source.Deserialize<T>(CloudJsonOptions.Wire) : null;
    private static TranslationRepository Repository() => new(Dynamo, new TranslationTables(Required("TRANSLATION_REQUESTS_TABLE"),
        Required("TRANSLATION_CONTENTS_TABLE"), Required("USAGE_TABLE"), Required("ACCOUNTS_TABLE"), Required("SUBSCRIPTIONS_TABLE")), Required("APPLE_ENVIRONMENT"));
    private static ExamApplicationService Exams() => new(new DynamoExamStore(Dynamo, S3, Required("EXAMS_TABLE"), Required("EXAMS_BUCKET")), Clock);

    private static TranslationService Service(TranslationRepository repository, InferenceFailover? provider = null) => new(repository,
        CloudPolicy.Load(Required("CLOUD_POLICY"), Environment.GetEnvironmentVariable("ACCEPT_TRANSLATIONS") == "true",
            Environment.GetEnvironmentVariable("ACCEPT_ALIGNMENTS") == "true"), new ExamAssessmentAdapter(Exams, "subscription"), Clock,
        provider is null ? null : provider.Generate<object>);

    private static CancellationTokenSource Deadline(ILambdaContext context) => new(context.RemainingTime > TimeSpan.FromMilliseconds(200)
        ? context.RemainingTime - TimeSpan.FromMilliseconds(200) : TimeSpan.Zero);
    private static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value ? value :
        throw new InvalidOperationException($"Missing {name}");
}
