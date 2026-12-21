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
    private static InferenceFailover? provider;

    public static async Task<GatewayResponse> Operator(JsonElement source, ILambdaContext context)
    {
        using var deadline = new CancellationTokenSource(context.RemainingTime > TimeSpan.FromMilliseconds(300)
            ? context.RemainingTime - TimeSpan.FromMilliseconds(300) : TimeSpan.Zero);
        var cancellation = deadline.Token;
        var request = new CloudRequest(source);
        try
        {
            // Whitelisted free books are the only anonymous routes: first-run users open them before any sign-in.
            switch (request.Route)
            {
                case "GET /v1/library/free-books":
                    return Respond(200, await Library().List(cancellation, FreeBooks()));
                case "GET /v1/library/free-books/{id}/download":
                    return Respond(200, await Library().Download(request.Path("id"), cancellation, FreeBooks()));
            }
            var repository = new OperatorRepository(Dynamo, Required("OPERATOR_TABLE"));
            var owner = await Authenticate(request, repository, cancellation);
            return request.Route switch
            {
                "GET /v1/health" => Respond(200, new HealthResponse()),
                "GET /v1/me" => Respond(200, new OperatorProfile
                {
                    UserId = owner,
                    Features = new OperatorFeatures(true, (Environment.GetEnvironmentVariable("OPERATOR_ALIGNMENT") ?? "true") == "true"),
                }),
                "GET /v1/library/books" => Respond(200, await Library().List(cancellation)),
                "GET /v1/library/books/{id}/download" => Respond(200, await Library().Download(request.Path("id"), cancellation)),
                "GET /v1/requests/{id}" => Respond(200, await Status(request.Path("id") ?? "")),
                "GET /v1/requests/by-key/{key}" => Respond(200, await Status(OperatorRepository.RequestId(owner, request.Path("key") ?? ""))),
                "POST /v1/context-analyses" => await Submit("context"),
                "POST /v1/word-explanations" => await Submit("word"),
                "POST /v1/listening-choices" => await Submit("listening"),
                "POST /v1/exam-assessments" => await Submit("exam_assessment"),
                "POST /v1/sync-reports" => Respond(201, await new SyncReportRepository(Dynamo, Required("SYNC_REPORTS_TABLE"))
                    .Store(owner, SyncReportValidator.Read(request.Body(SyncReportValidator.MaximumBodyBytes)), Now(), cancellation)),
                // The exam API (Exams.Storage) builds its own response documents.
                { } route when IsExamRoute(route) => Respond(200, await ExamHttpApi.Route(Exams(), request, owner, cancellation)),
                _ => throw new CloudException("NOT_FOUND", 404),
            };

            OperatorLibrary Library() => new(S3, Required("BOOK_LIBRARY_BUCKET"), Clock);
            static IReadOnlySet<string> FreeBooks() => OperatorLibrary.FreeBooks(Environment.GetEnvironmentVariable("FREE_LIBRARY_BOOKS"));

            async Task<OperatorRequestView> Status(string id)
            {
                var previous = id.Length == 0 ? null : await repository.Get(id, cancellation);
                if (previous is null || previous.Owner != owner) throw new CloudException("NOT_FOUND", 404);
                return OperatorRepository.Public(previous, Now());
            }

            async Task<GatewayResponse> Submit(string kind)
            {
                var payload = request.Body(16384);
                var assessment = kind == "exam_assessment" ? new ExamAssessmentAdapter(Exams, "operator") : null;
                if (assessment is not null) payload = ExamJson.ToElement(await assessment.Prepare(owner, payload, cancellation));
                else TranslationText.ValidateInput(kind, payload);
                var rawKey = request.Header("Idempotency-Key");
                if (!Guid.TryParseExact(rawKey, "D", out var key) || key.ToString("D") != rawKey)
                    throw new CloudException("INVALID_IDEMPOTENCY_KEY");
                if (context.RemainingTime < TimeSpan.FromSeconds(22)) throw new CloudException("DEADLINE_TOO_CLOSE", 503);
                var fingerprint = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(new OperatorSubmission(kind, payload)));
                var (row, fresh) = await repository.Admit(owner, rawKey, fingerprint, Now(),
                    int.Parse(Required("DAILY_MODEL_LIMIT"), CultureInfo.InvariantCulture), cancellation);
                if (fresh)
                {
                    var started = Stopwatch.GetTimestamp();
                    try
                    {
                        var model = await Provider(context, cancellation);
                        // The server chooses the model of translation kinds; exam assessments keep their contract's settings.
                        var (id, effort) = assessment is null
                            ? (TranslationText.DefaultModel, TranslationProtocol.DefaultEffort(TranslationText.DefaultModel))
                            : TranslationText.InferenceSettings(payload);
                        object body = assessment is null ? TranslationText.ProviderBody(kind, payload, id, 2048, effort) : assessment.ProviderBody(payload, id, 2048, effort);
                        var (result, tokens) = await model.Generate(body, value =>
                        {
                            if (assessment is not null) return ExamJson.ToElement(assessment.ValidateResult(value, payload));
                            TranslationText.ValidateOutput(kind, value, payload);
                            return value;
                        }, cancellation);
                        if (assessment is not null) await assessment.Store(owner, assessment.Receipt(payload), AssessmentResultInput.Read(result), cancellation);
                        row = await repository.Finish(row, OperatorRequestState.Succeeded, cancellation, result, tokens);
                        context.Logger.LogLine(PrivateCloudJson.Serialize(new ModelCompletedLog
                        {
                            RequestId = row.RequestId, DurationMs = (long)Stopwatch.GetElapsedTime(started).TotalMilliseconds,
                            InputTokens = tokens.InputTokens, OutputTokens = tokens.OutputTokens,
                        }));
                    }
                    catch (InferenceFailure error)
                    {
                        // A rotated or revoked key is read again on the next request instead of staying cached in a warm container.
                        if (error.Reason is InferenceFailureReason.Unauthorized or InferenceFailureReason.CredentialUnavailable) provider = null;
                        var state = error.Uncertain ? OperatorRequestState.OutcomeUnknown : OperatorRequestState.Failed;
                        row = await repository.Finish(row, state, cancellation, tokens: error.Usage);
                        context.Logger.LogLine(PrivateCloudJson.Serialize(new ModelFailedLog { State = state, RequestId = row.RequestId }));
                    }
                }
                var value = OperatorRepository.Public(row, Now());
                return Respond(value.State == OperatorRequestState.Succeeded ? 200 : 202, value);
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

    private static async Task<InferenceFailover> Provider(ILambdaContext context, CancellationToken cancellation)
    {
        if (provider is not null) return provider;
        var telemetry = new InferenceTelemetry("operator", context.Logger.LogLine, Clock);
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
            timeout.CancelAfter(TimeSpan.FromSeconds(3));
            var secret = await Secrets.GetSecretValueAsync(new GetSecretValueRequest { SecretId = Required("OPENAI_SECRET_ARN") }, timeout.Token);
            var credentials = InferenceCredentials.Parse(secret.SecretString);
            // The fallback is tried only after an immediate refusal (401/403/404/429), so it still has its time within the handler deadline.
            var fallback = credentials.FallbackApiKey is { } key ? new OpenAiResponse(Http, key, TimeSpan.FromSeconds(18)) : null;
            return provider = new InferenceFailover(new OpenAiResponse(Http, credentials.ApiKey, TimeSpan.FromSeconds(18)), fallback,
                credentials.FallbackModel, telemetry);
        }
        catch (Exception) when (!cancellation.IsCancellationRequested)
        {
            var failure = new InferenceFailure(reason: InferenceFailureReason.CredentialUnavailable);
            telemetry.Failure(failure, "primary", null);
            throw failure;
        }
    }

    private static bool IsExamRoute(string route) => route.Split(' ', 2) is [_, var path] &&
        (path.StartsWith("/v1/exams", StringComparison.Ordinal) || path.StartsWith("/v1/exam-attempts", StringComparison.Ordinal));

    private static ExamApplicationService Exams() => new(new DynamoExamStore(Dynamo, S3, Required("EXAMS_TABLE"), Required("EXAMS_BUCKET")), Clock);
    private static long Now() => Clock.GetUtcNow().ToUnixTimeSeconds();
    internal static async Task<string> Authenticate(CloudRequest request, OperatorRepository repository, CancellationToken cancellation)
    {
        var identity = new CognitoIdentity(Cognito, Required("JWT_ISSUER"), Required("JWT_CLIENT_ID"), CognitoOperator.Scope);
        return await identity.AuthenticateOperator(request, Required("OPERATOR_GROUP"), cancellation);
    }

    internal static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
        ? value : throw new InvalidOperationException($"Missing {name}");

    internal static GatewayResponse Respond<T>(int status, T body) => new() { StatusCode = status, Body = PrivateCloudJson.Serialize(body) };

    internal static GatewayResponse Error(string code, int status, ExamErrorDetails? details = null) =>
        Respond(status, new ErrorResponse(new ErrorDetail { Code = code, Details = details }));
}
