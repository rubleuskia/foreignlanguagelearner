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
using ForeignLanguageLearner.Books;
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
            // Anonymous routes: store notifications, which Apple and Google sign.
            switch (request.Route)
            {
                case "POST /v1/purchases/apple/notifications":
                    await (await PremiumSales.OpenAppStore(Secrets, cancellation)).Notify(request.SingleStringField("signedPayload", 65_536, 60_000), cancellation);
                    return Respond(200, new NotificationAccepted());
                case "POST /v1/purchases/google/notifications":
                    await (await PremiumSales.OpenGooglePlay(Secrets, cancellation)).Notify(request.Header("authorization"), request.Body(65_536), cancellation);
                    return Respond(200, new NotificationAccepted());
            }
            var repository = new OperatorRepository(Dynamo, Required("OPERATOR_TABLE"));
            // Every signed-in user may translate, explain, ask about sentences and practise listening within the free trial or the Premium month; the operator
            // group adds the whole library, exams and sync reports and admits model requests against its own daily limit instead.
            var access = await AuthenticateAccount(request, cancellation);
            var owner = access.UserId;
            return request.Route switch
            {
                "GET /v1/health" => Respond(200, new HealthResponse()),
                "GET /v1/me" => Respond(200, new OperatorProfile
                {
                    UserId = owner, Role = access.IsOperator ? "operator" : "user",
                    Features = new OperatorFeatures(true,
                        access.IsOperator && (Environment.GetEnvironmentVariable("OPERATOR_ALIGNMENT") ?? "true") == "true"),
                    Library = access.IsOperator ? null : await LibraryStatus(),
                }),
                "POST /v1/purchases/apple" => Respond(200, await ActivateApplePurchase()),
                "POST /v1/purchases/google" => Respond(200, await ActivateGooglePurchase()),
                "GET /v1/library/books" => Respond(200, await RequireOperator(Library()).List(cancellation)),
                "GET /v1/library/books/{id}/download" => Respond(200, await RequireOperator(Library()).Download(request.Path("id"), cancellation)),
                "GET /v1/requests/{id}" => Respond(200, await Status(request.Path("id") ?? "")),
                "GET /v1/requests/by-key/{key}" => Respond(200, await Status(OperatorRepository.RequestId(owner, request.Path("key") ?? ""))),
                "POST /v1/context-analyses" => await Submit("context"),
                "POST /v1/precise-translations" => await Submit("precise"),
                "POST /v1/word-explanations" => await Submit("word"),
                "POST /v1/listening-choices" => await Submit("listening"),
                "POST /v1/sentence-questions" => await Submit("question"),
                "POST /v1/page-translations" => await Submit("page"),
                "POST /v1/exam-assessments" => await Submit(RequireOperator("exam_assessment")),
                "POST /v1/sync-reports" => Respond(201, await new SyncReportRepository(Dynamo, Required("SYNC_REPORTS_TABLE"))
                    .Store(RequireOperator(owner), SyncReportValidator.Read(request.Body(SyncReportValidator.MaximumBodyBytes)), Now(), cancellation)),
                // Feedback is for every signed-in user: the answer comes back to the same account.
                "GET /v1/feedback" => Respond(200, await Feedback().List(owner, cancellation)),
                "POST /v1/feedback" => Respond(201, await Feedback()
                    .Store(owner, FeedbackValidator.Read(request.Body(FeedbackValidator.MaximumBodyBytes)), Now(), cancellation)),
                // The exam API (Exams.Storage) builds its own response documents.
                { } route when IsExamRoute(route) => Respond(200, await ExamHttpApi.Route(Exams(), request, RequireOperator(owner), cancellation)),
                _ => throw new CloudException("NOT_FOUND", 404),
            };

            OperatorLibrary Library() => new(S3, Required("BOOK_LIBRARY_BUCKET"), Clock);
            FeedbackRepository Feedback() => new(Dynamo, Required("FEEDBACK_TABLE"));
            T RequireOperator<T>(T value) => access.IsOperator ? value : throw new CloudException("OPERATOR_REQUIRED", 403);

            async Task<LibraryAllowance> LibraryStatus()
            {
                var allowances = Allowances();
                var premiumUntil = await allowances.Premium.ActiveUntil(access.TrialKey, cancellation);
                var books = await allowances.CatalogLibrary(access.TrialKey, cancellation);
                return new LibraryAllowance
                {
                    Premium = premiumUntil is not null, PremiumExpiresAt = premiumUntil, AddedCatalogBooks = books.Added,
                    CatalogBooks = new CatalogBookStatus(allowances.Limits.CatalogBooks, books.Places),
                    CatalogMonth = premiumUntil is null ? null
                        : new CatalogBookStatus(allowances.Limits.PremiumBooksPerMonth, books.ThisMonth) { ResetsAt = allowances.NextMonth },
                    ModelRequests = await repository.Status(ModelRequests(premiumUntil is not null), cancellation),
                    Limits = PlanLimits(),
                    Purchases = PremiumSales.AppStoreOffer(access.TrialKey), GooglePurchases = PremiumSales.GooglePlayOffer(access.TrialKey),
                };
            }

            async Task<PurchaseActivated> ActivateApplePurchase()
            {
                var signed = request.SingleStringField("signed_transaction", 65_536, 60_000);
                var started = await (await PremiumSales.OpenAppStore(Secrets, cancellation)).Sync(access.TrialKey, signed, cancellation);
                return await Activated(EntitlementSource.Apple, started);
            }

            async Task<PurchaseActivated> ActivateGooglePurchase()
            {
                var purchaseToken = request.SingleStringField("purchase_token", 8_192, 4_096);
                var started = await (await PremiumSales.OpenGooglePlay(Secrets, cancellation)).Sync(access.TrialKey, purchaseToken, cancellation);
                return await Activated(EntitlementSource.Google, started);
            }

            async Task<PurchaseActivated> Activated(EntitlementSource store, bool started)
            {
                var library = await LibraryStatus();
                if (started) context.Logger.LogLine(PrivateCloudJson.Serialize(new PremiumStartedLog(store, library.CatalogBooks.Used)));
                return new PurchaseActivated { Library = library };
            }

            ModelAllowance ModelRequests(bool premium) => premium
                ? ModelAllowance.PremiumMonth(access.TrialKey, Limit("PREMIUM_REQUESTS", 5000), Now())
                : ModelAllowance.Trial(access.TrialKey, Limit("TRIAL_REQUESTS", 100));

            async Task<ModelAdmission> Admission(QuestionAllowance? question, int units)
            {
                if (access.IsOperator) return new(Limit("DAILY_MODEL_LIMIT", 50), null, question, Units: units);
                var premium = await Allowances().IsPremium(access.TrialKey, cancellation);
                // Attempts are counted apart from the units, which a failed request gives back: a person whose requests keep failing
                // would otherwise call the model without end.
                var attempts = new AttemptAllowance(access.TrialKey, premium ? Limit("PREMIUM_DAILY_ATTEMPTS", 600) : Limit("TRIAL_DAILY_ATTEMPTS", 150));
                return new(premium ? Limit("PREMIUM_DAILY_LIMIT", 25000) : Limit("TRIAL_DAILY_LIMIT", 3000), ModelRequests(premium), question, attempts, units);
            }

            async Task<OperatorRequestView> Status(string id)
            {
                var previous = id.Length == 0 ? null : await repository.Get(id, cancellation);
                if (previous is null || previous.Owner != owner) throw new CloudException("NOT_FOUND", 404);
                return await Present(previous);
            }

            // The public envelope; a sentence question also carries the person's daily question quota, read after any refund.
            async Task<OperatorRequestView> Present(OperatorRequest row)
            {
                var view = OperatorRepository.Public(row, Now());
                if (row.QuestionCounter is not { } counter) return view;
                var limit = QuestionDailyLimit();
                var used = Math.Min(limit, await repository.QuestionUsed(counter, cancellation));
                return view with { QuestionQuota = new QuestionQuota(limit, used, limit - used) };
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
                // A sentence question is a model request like the others and, on top, draws on the person's daily question quota.
                var question = kind == "question" ? new QuestionAllowance(access.TrialKey, QuestionDailyLimit()) : null;
                var admission = await Admission(question, assessment is null ? TranslationText.Units(kind, payload) : 1);
                var (row, fresh) = await repository.Admit(owner, rawKey, fingerprint, Now(), admission, cancellation);
                if (fresh)
                {
                    // Summed per plan into the alarm on the daily limit of all users together.
                    context.Logger.LogLine(PrivateCloudJson.Serialize(new ModelAdmittedLog
                    {
                        RequestId = row.RequestId, Plan = admission.Allowance is null ? "operator" : admission.Allowance.ResetsAt is null ? "trial" : "premium",
                        Units = admission.Units,
                    }));
                    var started = Stopwatch.GetTimestamp();
                    try
                    {
                        var model = await Provider(context, cancellation);
                        // The server chooses the model of translation kinds; exam assessments keep their contract's settings.
                        // Requests of users, free and Premium, run on the trial model (default the cheapest, gpt-6-luna).
                        // A precise translation is asked for by name and runs on its own model for everyone.
                        var precise = kind == "precise";
                        var chosen = precise ? TranslationText.PreciseModel : access.IsOperator ? TranslationText.DefaultModel : TrialModel();
                        var (id, effort) = assessment is null
                            ? (chosen, TranslationProtocol.DefaultEffort(chosen))
                            : TranslationText.InferenceSettings(payload);
                        object body = assessment is null ? TranslationText.ProviderBody(kind, payload, id, 2048, effort) : assessment.ProviderBody(payload, id, 2048, effort);
                        var (result, tokens) = await model.Generate(body, value =>
                        {
                            if (assessment is not null) return ExamJson.ToElement(assessment.ValidateResult(value, payload));
                            TranslationText.ValidateOutput(kind, value, payload);
                            return value;
                        }, cancellation, keepModel: precise); // Its price is that of its model: the fallback key may not answer with a cheaper one.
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
                var value = await Present(row);
                return Respond(value.State == OperatorRequestState.Succeeded ? 200 : 202, value);
            }
        }
        catch (ExamException error) { return Error(error.Code, error.Status, error.Details); }
        catch (CloudException error) { return Error(error.Code, error.Status); }
        catch (Exception error)
        {
            context.Logger.LogLine(PrivateCloudJson.Serialize(ApiErrorLog.Of("operator_api_error", request.Route, error)));
            return Error("INFRASTRUCTURE_FAILURE", 500);
        }
    }

    private static async Task<InferenceFailover> Provider(ILambdaContext context, CancellationToken cancellation)
    {
        if (provider is not null) return provider;
        var telemetry = new InferenceTelemetry("operator", context.Logger.LogLine, Clock);
        var credentials = await Credentials(telemetry, "primary", cancellation);
        // The fallback is tried only after an immediate refusal (401/403/404/429), so it still has its time within the handler deadline.
        var fallback = credentials.FallbackApiKey is { } key ? new OpenAiResponse(Http, key, TimeSpan.FromSeconds(18)) : null;
        return provider = new InferenceFailover(new OpenAiResponse(Http, credentials.ApiKey, TimeSpan.FromSeconds(18)), fallback,
            credentials.FallbackModel, telemetry);
    }

    private static async Task<InferenceCredentials> Credentials(InferenceTelemetry telemetry, string slot, CancellationToken cancellation)
    {
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
            timeout.CancelAfter(TimeSpan.FromSeconds(3));
            var secret = await Secrets.GetSecretValueAsync(new GetSecretValueRequest { SecretId = Required("OPENAI_SECRET_ARN") }, timeout.Token);
            return InferenceCredentials.Parse(secret.SecretString);
        }
        catch (Exception) when (!cancellation.IsCancellationRequested)
        {
            var failure = new InferenceFailure(reason: InferenceFailureReason.CredentialUnavailable);
            telemetry.Failure(failure, slot, null);
            throw failure;
        }
    }

    /// <summary>The daily check of the configured models and keys (docs/OPERATOR_CLOUD.md, "Daily model check"). The event is not read.</summary>
    public static async Task<ModelCheckResult> ModelCheck(JsonElement source, ILambdaContext context)
    {
        using var deadline = new CancellationTokenSource(context.RemainingTime > TimeSpan.FromMilliseconds(300)
            ? context.RemainingTime - TimeSpan.FromMilliseconds(300) : TimeSpan.Zero);
        var telemetry = new InferenceTelemetry("operator", context.Logger.LogLine, Clock);
        InferenceCredentials credentials;
        // Already logged with its metric; a thrown error would only make Lambda repeat the check.
        try { credentials = await Credentials(telemetry, "check-primary", deadline.Token); }
        catch (InferenceFailure) { return new ModelCheckResult(false); }
        List<ModelCheckTarget> targets =
            [new("check-primary", new OpenAiModels(Http, credentials.ApiKey), [TranslationText.DefaultModel, TrialModel(), TranslationText.PreciseModel])];
        if (credentials.FallbackApiKey is { } key) targets.Add(new("check-fallback", new OpenAiModels(Http, key), [credentials.FallbackModel]));
        return new ModelCheckResult(await new ModelRetirementCheck(telemetry, Clock).Run(targets, deadline.Token));
    }

    private static bool IsExamRoute(string route) => route.Split(' ', 2) is [_, var path] &&
        (path.StartsWith("/v1/exams", StringComparison.Ordinal) || path.StartsWith("/v1/exam-attempts", StringComparison.Ordinal));

    private static ExamApplicationService Exams() => new(new DynamoExamStore(Dynamo, S3, Required("EXAMS_TABLE"), Required("EXAMS_BUCKET")), Clock);
    private static long Now() => Clock.GetUtcNow().ToUnixTimeSeconds();
    internal static BookAllowances Allowances() => new(Dynamo, Required("OPERATOR_TABLE"),
        new BookLimits(CatalogPlan().FreeBooks, Limit("PREMIUM_CATALOG_BOOKS", 15), Limit("DOWNLOAD_DAILY_GIGABYTES", 5) * 1_000_000_000L),
        Clock);

    /// <summary>The free plan of the catalog (<c>freeCatalogBooks</c> and <c>shortWorkMinutes</c> in the CDK context).</summary>
    internal static CatalogPlan CatalogPlan() => new(Limit("FREE_CATALOG_BOOKS", 3), Limit("SHORT_WORK_MINUTES", 10));

    /// <summary>The numbers of the plans as the apps show them, so a change of a limit needs no new version of an app.</summary>
    private static PlanLimits PlanLimits() => new()
    {
        CatalogBooks = CatalogPlan().FreeBooks, PremiumBooksPerMonth = Limit("PREMIUM_CATALOG_BOOKS", 15), ShortWorkMinutes = CatalogPlan().ShortWorkMinutes,
        TrialRequests = Limit("TRIAL_REQUESTS", 100), PremiumRequests = Limit("PREMIUM_REQUESTS", 5000), QuestionsPerDay = QuestionDailyLimit(),
        PageSentencesPerRequest = TranslationText.PageSentencesPerUnit, PreciseTranslationRequests = TranslationText.PreciseUnits,
        AlignmentHours = BookFunctions.AlignmentLimits().PremiumHours,
        AlignmentsPerDay = BookFunctions.AlignmentLimits().DailyRequests, StorageGigabytes = Limit("PREMIUM_STORAGE_GIGABYTES", 10),
        DownloadGigabytesPerDay = Limit("DOWNLOAD_DAILY_GIGABYTES", 5),
    };
    internal static CognitoIdentity Identity() => new(Cognito, Required("JWT_ISSUER"), Required("JWT_CLIENT_ID"), CognitoOperator.Scope);
    internal static Task<AccountAccess> AuthenticateAccount(CloudRequest request, CancellationToken cancellation) =>
        Identity().AuthenticateAccount(request, Required("OPERATOR_GROUP"), cancellation);

    /// <summary>A positive integer setting, <paramref name="fallback"/> when unset.</summary>
    internal static int Limit(string name, int fallback) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } raw
        ? int.TryParse(raw, NumberStyles.None, CultureInfo.InvariantCulture, out var value) && value > 0 ? value
            : throw new InvalidOperationException($"Invalid {name}")
        : fallback;

    /// <summary>Sentence questions each person may ask per UTC day (<c>questionDailyLimit</c> in the CDK context).</summary>
    private static int QuestionDailyLimit() => Limit("QUESTION_DAILY_LIMIT", 30);

    private static string TrialModel() => Environment.GetEnvironmentVariable("TRIAL_MODEL") is { Length: > 0 } model
        ? TranslationProtocol.ModelReasoning.ContainsKey(model) ? model : throw new InvalidOperationException("Invalid TRIAL_MODEL")
        : "gpt-6-luna";

    internal static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
        ? value : throw new InvalidOperationException($"Missing {name}");

    internal static GatewayResponse Respond<T>(int status, T body) => new() { StatusCode = status, Body = PrivateCloudJson.Serialize(body) };

    internal static GatewayResponse Error(string code, int status, ExamErrorDetails? details = null) =>
        Respond(status, new ErrorResponse(new ErrorDetail { Code = code, Details = details }));
}
