using System.Diagnostics;
using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon;
using Amazon.CognitoIdentityProvider;
using Amazon.DynamoDBv2;
using Amazon.Lambda.Core;
using Amazon.S3;
using Amazon.SecretsManager;
using Amazon.SecretsManager.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Aws;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.PrivateCloud;

internal static class OperatorFunctions
{
    private static readonly RegionEndpoint Region = RegionEndpoint.EUNorth1;
    internal static readonly TimeProvider Clock = TimeProvider.System;
    internal static readonly IAmazonDynamoDB Dynamo = new AmazonDynamoDBClient(new AmazonDynamoDBConfig { RegionEndpoint = Region, MaxErrorRetry = 0 });
    private static readonly IAmazonCognitoIdentityProvider Cognito = new AmazonCognitoIdentityProviderClient(new AmazonCognitoIdentityProviderConfig { RegionEndpoint = Region, MaxErrorRetry = 0 });
    private static readonly IAmazonSecretsManager Secrets = new AmazonSecretsManagerClient(new AmazonSecretsManagerConfig { RegionEndpoint = Region, MaxErrorRetry = 0 });
    internal static readonly IAmazonS3 S3 = new AmazonS3Client(Region);
    private static readonly HttpClient Http = CloudHttp.CreateClient();
    private static OpenAiResponse? provider;

    public static async Task<JsonObject> Operator(JsonElement source, ILambdaContext context)
    {
        using var deadline = new CancellationTokenSource(context.RemainingTime > TimeSpan.FromMilliseconds(300)
            ? context.RemainingTime - TimeSpan.FromMilliseconds(300) : TimeSpan.Zero);
        var cancellation = deadline.Token;
        var request = new CloudRequest(source);
        try
        {
            var repository = new OperatorRepository(Dynamo, Required("OPERATOR_TABLE"));
            var owner = await Authenticate(request, repository, cancellation);
            return request.Route switch
            {
                "GET /v1/health" => Respond(200, new JsonObject { ["schema_version"] = 1, ["status"] = "ok", ["mode"] = "operator" }),
                "GET /v1/me" => Respond(200, new JsonObject
                {
                    ["schema_version"] = 1, ["user_id"] = owner, ["role"] = "operator",
                    ["features"] = new JsonObject { ["translations"] = true, ["alignment"] = (Environment.GetEnvironmentVariable("OPERATOR_ALIGNMENT") ?? "true") == "true" },
                }),
                "GET /v1/library/books" => Respond(200, await Library(list: true)),
                "GET /v1/library/books/{id}/download" => Respond(200, await Library(list: false)),
                "GET /v1/requests/{id}" => Respond(200, await Status(request.Path("id") ?? "")),
                "GET /v1/requests/by-key/{key}" => Respond(200, await Status(OperatorRepository.RequestId(owner, request.Path("key") ?? ""))),
                "POST /v1/context-analyses" => await Submit("context"),
                "POST /v1/word-explanations" => await Submit("word"),
                "POST /v1/exam-assessments" => await Submit("exam_assessment"),
                { } route when IsExamRoute(route) => Respond(200, await ExamHttpApi.Route(Exams(), request, owner, cancellation)),
                _ => throw new CloudException("NOT_FOUND", 404),
            };

            Task<JsonObject> Library(bool list) => new OperatorLibrary(S3, Required("BOOK_LIBRARY_BUCKET"), Clock)
                .Get(list, request.Path("id"), cancellation);

            async Task<JsonObject> Status(string id)
            {
                var previous = id.Length == 0 ? null : await repository.Get(id, cancellation);
                if (previous is null || previous.Text("owner") != owner) throw new CloudException("NOT_FOUND", 404);
                return OperatorRepository.Public(previous, Now());
            }

            async Task<JsonObject> Submit(string kind)
            {
                var payload = request.Body(16384);
                var assessment = kind == "exam_assessment" ? new ExamAssessmentAdapter(Exams, "operator") : null;
                if (assessment is not null) payload = await assessment.Prepare(owner, payload, cancellation);
                else TranslationText.ValidateInput(kind, payload);
                var rawKey = request.Header("Idempotency-Key");
                if (!Guid.TryParseExact(rawKey, "D", out var key) || key.ToString("D") != rawKey)
                    throw new CloudException("INVALID_IDEMPOTENCY_KEY");
                if (context.RemainingTime < TimeSpan.FromSeconds(22)) throw new CloudException("DEADLINE_TOO_CLOSE", 503);
                var fingerprint = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(new { kind, payload }));
                var (row, fresh) = await repository.Admit(owner, rawKey, fingerprint, Now(),
                    int.Parse(Required("DAILY_MODEL_LIMIT"), CultureInfo.InvariantCulture), cancellation);
                if (fresh)
                {
                    var started = Stopwatch.GetTimestamp();
                    try
                    {
                        var model = await Provider(cancellation);
                        var (id, effort) = TranslationText.InferenceSettings(payload);
                        var body = assessment?.ProviderBody(payload, id, 2048, effort) ?? TranslationText.ProviderBody(kind, payload, id, 2048, effort);
                        var (result, tokens) = await model.Generate(body, value =>
                        {
                            if (assessment is not null) return assessment.ValidateResult(value, payload);
                            TranslationText.ValidateOutput(kind, value, payload);
                            return value;
                        }, cancellation);
                        var parsed = JsonNode.Parse(result.GetRawText())!;
                        if (assessment is not null) await assessment.Store(owner, assessment.Receipt(payload), parsed, cancellation);
                        row = await repository.Finish(row, "succeeded", cancellation, parsed, tokens);
                        context.Logger.LogLine(JsonSerializer.Serialize(new
                        {
                            @event = "model_completed", request_id = row.Text("request_id"),
                            duration_ms = (long)Stopwatch.GetElapsedTime(started).TotalMilliseconds, input_tokens = tokens.InputTokens, output_tokens = tokens.OutputTokens,
                        }));
                    }
                    catch (InferenceFailure error)
                    {
                        var state = error.Uncertain ? "outcome_unknown" : "failed";
                        row = await repository.Finish(row, state, cancellation, tokens: error.Usage);
                        context.Logger.LogLine(JsonSerializer.Serialize(new { @event = "model_failed", state, request_id = row.Text("request_id") }));
                    }
                }
                var value = OperatorRepository.Public(row, Now());
                return Respond(value.Text("state") == "succeeded" ? 200 : 202, value);
            }
        }
        catch (ExamException error) { return Error(error.Code, error.Status, error.Details); }
        catch (CloudException error) { return Error(error.Code, error.Status); }
        catch (Exception)
        {
            context.Logger.LogLine("""{"event":"operator_api_error"}""");
            return Error("INFRASTRUCTURE_FAILURE", 500);
        }
    }

    private static async Task<OpenAiResponse> Provider(CancellationToken cancellation)
    {
        if (provider is not null) return provider;
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
            timeout.CancelAfter(TimeSpan.FromSeconds(3));
            var secret = await Secrets.GetSecretValueAsync(new GetSecretValueRequest { SecretId = Required("OPENAI_SECRET_ARN") }, timeout.Token);
            using var json = JsonDocument.Parse(secret.SecretString);
            var key = json.RootElement.Text("api_key");
            if (string.IsNullOrWhiteSpace(key) || key.Trim() != key) throw new InvalidDataException("Invalid inference credential");
            return provider = new OpenAiResponse(Http, key, TimeSpan.FromSeconds(18));
        }
        catch (Exception) when (!cancellation.IsCancellationRequested) { throw new InferenceFailure(); }
    }

    private static bool IsExamRoute(string route) => route.Split(' ', 2) is [_, var path] &&
        (path.StartsWith("/v1/exams", StringComparison.Ordinal) || path.StartsWith("/v1/exam-attempts", StringComparison.Ordinal));

    private static ExamApplicationService Exams() => new(new DynamoExamStore(Dynamo, S3, Required("EXAMS_TABLE"), Required("EXAMS_BUCKET")), Clock);
    private static long Now() => Clock.GetUtcNow().ToUnixTimeSeconds();
    internal static async Task<string> Authenticate(CloudRequest request, OperatorRepository repository, CancellationToken cancellation)
    {
        var identity = new CognitoIdentity(Cognito, Required("JWT_ISSUER"), Required("JWT_CLIENT_ID"), CognitoOperator.Scope);
        var owner = await identity.AuthenticateOperator(request, Required("OPERATOR_USERNAME"), cancellation);
        await repository.Pin(owner, cancellation);
        return owner;
    }

    internal static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
        ? value : throw new InvalidOperationException($"Missing {name}");

    internal static JsonObject Respond(int status, JsonObject result) => new()
    {
        ["statusCode"] = status, ["headers"] = new JsonObject { ["content-type"] = "application/json", ["cache-control"] = "no-store" },
        ["body"] = result.ToJsonString(),
    };

    internal static JsonObject Error(string code, int status, JsonObject? details = null)
    {
        var error = new JsonObject { ["code"] = code };
        if (details is { Count: > 0 }) error["details"] = details.DeepClone();
        return Respond(status, new JsonObject { ["error"] = error });
    }
}
