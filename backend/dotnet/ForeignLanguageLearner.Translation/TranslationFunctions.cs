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
using static ForeignLanguageLearner.Cloud.CloudDynamo;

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

    public async Task<JsonObject> RequestApi(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var cancellation = deadline.Token;
        var request = new CloudRequest(source);
        try
        {
            var repo = Repository();
            var user = await new CognitoIdentity(Cognito, Required("JWT_ISSUER"), Required("JWT_CLIENT_ID"), Required("JWT_SCOPE"),
                Environment.GetEnvironmentVariable("USER_POOL_ID"), async (id, ct) =>
                    (await repo.Account(id, ct))?["valid_after"] is { } time && long.TryParse(time.ToString(), out var value) ? value : null)
                .Authenticate(request, cancellation);
            var route = request.Route;
            if (route is not null && route.Split(' ', 2) is [_, var path] &&
                (path.StartsWith("/v1/exams", StringComparison.Ordinal) || path.StartsWith("/v1/exam-attempts", StringComparison.Ordinal)))
                return Response(200, await ExamHttpApi.Route(Exams(), request, user.UserId, cancellation));
            var service = Service(repo);
            var id = request.Path("id");
            var result = route switch
            {
                "GET /v1/requests/by-key/{key}" => await service.StatusByKey(user.UserId, request.Path("key"), cancellation),
                "GET /v1/requests/{id}" => await service.Status(user.UserId, id, cancellation),
                "POST /v1/requests/{id}/cancel" => await service.Cancel(user.UserId, id, cancellation),
                "POST /v1/context-analyses" => await Submit("context"),
                "POST /v1/word-explanations" => await Submit("word"),
                "POST /v1/exam-assessments" => await Submit("exam_assessment"),
                _ => throw new CloudException("NOT_FOUND", 404),
            };
            return Response(route is "POST /v1/context-analyses" or "POST /v1/word-explanations" or "POST /v1/exam-assessments" ? 202 : 200, result);

            Task<JsonObject> Submit(string kind) => service.Submit(user.UserId, kind, request.Body(16_384), request.Header("Idempotency-Key"), cancellation);
        }
        catch (ExamException error) { return Error(error.Code, error.Status, error.Details); }
        catch (CloudException error) { return Error(error.Code, error.Status); }
        catch (Exception) { return Error("BILLING_TEMPORARILY_UNAVAILABLE", 503); }

        JsonObject Error(string code, int status, JsonObject? details = null)
        {
            if (status >= 500) context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "translation_api", request_id = request.RequestId, error = code }));
            var body = new JsonObject { ["code"] = code };
            if (details is { Count: > 0 }) body["details"] = details.DeepClone();
            return Response(status, new JsonObject { ["error"] = body });
        }
    }

    public async Task<JsonObject> Dispatch(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var failures = new JsonArray();
        foreach (var row in source.Array("Records").Where(row => row.Text("eventName") == "INSERT"))
        {
            var change = row.Child("dynamodb");
            try
            {
                var id = change.Child("Keys").Child("request_id").Text("S") ?? throw new InvalidDataException("Missing request id");
                await EnqueueRequest(id, deadline.Token);
            }
            catch (Exception error) when (error is not OperationCanceledException)
            {
                failures.Add(new JsonObject { ["itemIdentifier"] = change.Text("SequenceNumber") });
            }
        }
        return Failures(failures);
    }

    public async Task<JsonObject> Inference(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var secret = await Secrets.GetSecretValueAsync(new GetSecretValueRequest { SecretId = Required("OPENAI_SECRET_ARN") }, deadline.Token);
        using var json = JsonDocument.Parse(secret.SecretString);
        var apiKey = json.RootElement.Text("api_key") ?? throw new InvalidDataException("Missing inference credential");
        var service = Service(Repository(), new OpenAiResponse(ProviderHttp, apiKey));
        return await RunQueue(source, context, async item => await service.Execute(
            item.Text("id") ?? throw new InvalidDataException("Missing request id"), deadline.Token));
    }

    public async Task<JsonObject?> Maintenance(JsonElement source, ILambdaContext context)
    {
        using var deadline = Deadline(context);
        var cancellation = deadline.Token;
        if (source.Child("Records").ValueKind == JsonValueKind.Undefined)
        {
            await EnqueueMaintenance("requests", null, cancellation);
            await EnqueueMaintenance("contents", null, cancellation);
            return null;
        }
        var repository = Repository();
        var service = Service(repository);
        return await RunQueue(source, context, async task =>
        {
            var kind = task.Text("kind");
            if (kind is not ("contents" or "requests")) throw new InvalidDataException("Invalid translation maintenance task");
            var after = task.Child("cursor").Child("request_id").Text("S");
            var (rows, cursor) = await repository.Scan(kind == "contents", after, cancellation);
            foreach (var item in rows)
            {
                if (kind == "requests") await service.Maintain(item, EnqueueRequest, cancellation);
                else if (item.Number("expires_at") <= Clock.GetUtcNow().ToUnixTimeSeconds())
                    await repository.DeleteContent(item.Text("request_id"), cancellation);
            }
            if (cursor is not null) await EnqueueMaintenance(kind, cursor, cancellation);
        });
    }

    private static async Task<JsonObject> RunQueue(JsonElement source, ILambdaContext context, Func<JsonElement, Task> action)
    {
        var failures = new JsonArray();
        foreach (var message in source.Array("Records"))
        {
            try
            {
                using var item = JsonDocument.Parse(message.Text("body") ?? "");
                await action(item.RootElement);
            }
            catch (Exception error) when (error is not OperationCanceledException)
            {
                var id = message.Text("messageId");
                context.Logger.LogLine(JsonSerializer.Serialize(new { operation = "translation_worker", message_id = id, error = "processing_failed" }));
                failures.Add(new JsonObject { ["itemIdentifier"] = id });
            }
        }
        return Failures(failures);
    }

    private static Task EnqueueRequest(string id, CancellationToken cancellation) =>
        Send("TRANSLATION_QUEUE_URL", new JsonObject { ["id"] = id }, cancellation);

    private static Task EnqueueMaintenance(string kind, string? cursor, CancellationToken cancellation)
    {
        var value = new JsonObject { ["kind"] = kind };
        if (cursor is not null) value["cursor"] = new JsonObject { ["request_id"] = new JsonObject { ["S"] = cursor } };
        return Send("TRANSLATION_MAINTENANCE_URL", value, cancellation);
    }

    private static Task Send(string variable, JsonObject value, CancellationToken cancellation) => Queue.SendMessageAsync(new SendMessageRequest
    {
        QueueUrl = Required(variable), MessageBody = value.ToJsonString(),
    }, cancellation);

    private static JsonObject Failures(JsonArray failures) => new() { ["batchItemFailures"] = failures };
    private static TranslationRepository Repository() => new(Dynamo, new TranslationTables(Required("TRANSLATION_REQUESTS_TABLE"),
        Required("TRANSLATION_CONTENTS_TABLE"), Required("USAGE_TABLE"), Required("ACCOUNTS_TABLE"), Required("SUBSCRIPTIONS_TABLE")), Required("APPLE_ENVIRONMENT"));
    private static ExamApplicationService Exams() => new(new DynamoExamStore(Dynamo, S3, Required("EXAMS_TABLE"), Required("EXAMS_BUCKET")), Clock);

    private static TranslationService Service(TranslationRepository repository, OpenAiResponse? provider = null) => new(repository,
        CloudPolicy.Load(Required("CLOUD_POLICY"), Environment.GetEnvironmentVariable("ACCEPT_TRANSLATIONS") == "true",
            Environment.GetEnvironmentVariable("ACCEPT_ALIGNMENTS") == "true"), new ExamAssessmentAdapter(Exams, "subscription"), Clock,
        provider is null ? null : provider.Generate);

    private static CancellationTokenSource Deadline(ILambdaContext context) => new(context.RemainingTime > TimeSpan.FromMilliseconds(200)
        ? context.RemainingTime - TimeSpan.FromMilliseconds(200) : TimeSpan.Zero);
    private static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value ? value :
        throw new InvalidOperationException($"Missing {name}");
    private static JsonObject Response(int status, JsonObject value) => new()
    {
        ["statusCode"] = status, ["headers"] = new JsonObject { ["content-type"] = "application/json", ["cache-control"] = "no-store" },
        ["body"] = value.ToJsonString(),
    };
}
