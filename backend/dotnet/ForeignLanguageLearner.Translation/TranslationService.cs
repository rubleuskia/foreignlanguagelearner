using System.Text.Json;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Aws;

namespace ForeignLanguageLearner.Translation;

/// <summary>Calls the model with a Responses API request body and validates its structured output.</summary>
internal delegate Task<(JsonElement Result, TokenUsage Usage)> TranslationInference(object body, Func<JsonElement, JsonElement> validate,
    CancellationToken cancellation);

/// <summary>
/// Translation and exam assessment requests: admission against the subscription allowance, inference and settlement. A request's
/// input is stored as JSON: for an exam assessment it is the prepared assessment (<see cref="PreparedAssessment"/>), which the Exams
/// adapter (<see cref="IExamAssessment"/>) reads back.
/// </summary>
internal sealed class TranslationService(TranslationRepository repository, CloudPolicy policy, IExamAssessment exams, TimeProvider clock,
    TranslationInference? inference = null)
{
    private static readonly JsonElement Missing = JsonSerializer.SerializeToElement<object?>(null);

    private long Now => clock.GetUtcNow().ToUnixTimeSeconds();

    public async Task<TranslationStatusResponse> Submit(string owner, TranslationKind kind, JsonElement input, string? key, CancellationToken cancellation)
    {
        var account = await RequireActive(owner, cancellation);
        if (kind == TranslationKind.ExamAssessment) input = ExamJson.ToElement(await exams.Prepare(owner, input, cancellation));
        var translation = Validate(kind, input);
        var id = RequestId(owner, key);
        var digest = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(new RequestFingerprint { Kind = kind.Name(), Input = input }));
        var existing = await repository.Request(id, cancellation);
        if (existing is not null) return await Replay(owner, existing, digest, cancellation);
        if (!policy.Enabled) throw new CloudException("NEW_TRANSLATIONS_DISABLED", 503);
        var (model, effort) = translation is null ? TranslationText.InferenceSettings(input, policy.Model) : TranslationText.InferenceSettings(translation, policy.Model);
        var now = Now;
        var (subscription, allowance) = await repository.Access(account, policy, now, "translations", cancellation);
        var (period, reset) = CloudPolicy.Period(now);
        var record = new TranslationRequestRecord
        {
            RequestId = id, UserId = owner, Kind = kind, Feature = "translations", State = TranslationState.Accepted, Revision = 1,
            Fingerprint = digest, CreatedAt = now, Deadline = now + 600, PeriodId = period, ResetAt = reset,
            PolicyVersion = policy.Version, Model = model, ReasoningEffort = effort, OutputTokens = policy.OutputTokens, DeleteAfter = now + 90 * 86400,
        };
        try { await repository.Admit(record, input, subscription, allowance, policy, now, cancellation); }
        catch (CloudException)
        {
            existing = await repository.Request(id, cancellation);
            if (existing is not null) return await Replay(owner, existing, digest, cancellation);
            throw;
        }
        return await Status(owner, id, cancellation);
    }

    private async Task<TranslationStatusResponse> Replay(string owner, TranslationRequestRecord existing, string digest, CancellationToken cancellation)
    {
        if (existing.Fingerprint != digest) throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
        return await Status(owner, existing.RequestId, cancellation);
    }

    public async Task<TranslationStatusResponse> StatusByKey(string owner, string? key, CancellationToken cancellation)
    {
        await RequireActive(owner, cancellation);
        return await Status(owner, RequestId(owner, key), cancellation);
    }

    public async Task<TranslationStatusResponse> Status(string owner, string? id, CancellationToken cancellation)
    {
        await RequireActive(owner, cancellation);
        var record = string.IsNullOrEmpty(id) ? null : await repository.Request(id, cancellation);
        if (record is null || record.UserId != owner) throw new CloudException("NOT_FOUND", 404);
        var now = Now;
        if (record.DeleteAfter <= now) throw new CloudException("REQUEST_EXPIRED", 410);
        var response = new TranslationStatusResponse
        {
            RequestId = record.RequestId, State = record.State, PolicyVersion = record.PolicyVersion, Kind = record.Kind, CreatedAt = record.CreatedAt,
        };
        if (record.State != TranslationState.Succeeded) return response;
        var content = await repository.Content(id!, cancellation);
        if (content is null || content.ExpiresAt <= now) throw new CloudException("RESULT_EXPIRED", 410);
        var result = content.Result is { ValueKind: not JsonValueKind.Null } stored ? stored : throw new InvalidDataException("Missing successful inference result");
        if (record.Kind == TranslationKind.ExamAssessment)
            await exams.Store(owner, AssessmentReceipt(content), AssessmentResultInput.Read(result), cancellation);
        return response with { Result = result, ResultExpiresAt = content.ExpiresAt };
    }

    public async Task<TranslationStatusResponse> Cancel(string owner, string? id, CancellationToken cancellation)
    {
        await Status(owner, id, cancellation);
        var record = await repository.Request(id!, cancellation);
        if (record?.State == TranslationState.Accepted) await repository.Finish(record, TranslationState.Cancelled, Now, cancellation);
        return await Status(owner, id, cancellation);
    }

    public async Task Execute(string id, CancellationToken cancellation)
    {
        // The worker obtains credentials before calling Execute so an outage never claims an inference.
        var provider = inference ?? throw new InvalidOperationException("Translation inference is not configured");
        var record = await repository.Request(id, cancellation);
        if (record is null || record.State != TranslationState.Accepted) return;
        var now = Now;
        var content = await repository.Content(id, cancellation);
        var owner = record.UserId;
        if (record.PolicyVersion != policy.Version || content is null || content.ExpiresAt <= now ||
            record.Deadline <= now || !await IsActive(owner, cancellation))
        {
            await repository.Finish(record, TranslationState.Cancelled, now, cancellation);
            return;
        }
        var kind = record.Kind;
        var assessment = kind == TranslationKind.ExamAssessment;
        var input = content.Input ?? Missing;
        object body;
        AssessmentReceipt? receipt;
        try
        {
            var translation = Validate(kind, input);
            var (model, tokens, effort) = (record.Model, record.OutputTokens, record.ReasoningEffort ?? "minimal");
            body = translation is null ? (object)exams.ProviderBody(input, model, tokens, effort) : TranslationText.ProviderBody(kind.Name(), translation, model, tokens, effort);
            receipt = assessment ? exams.Receipt(input) : null;
        }
        catch (Exception error) when (error is CloudException or JsonException or InvalidDataException)
        {
            await repository.Finish(record, TranslationState.Failed, now, cancellation);
            return;
        }
        var claimed = await repository.Claim(record, now, cancellation);
        if (claimed is null) return;
        JsonElement output;
        TokenUsage usage;
        try
        {
            (output, usage) = await provider(body, value =>
            {
                if (assessment) return ExamJson.ToElement(exams.ValidateResult(value, input));
                TranslationText.ValidateOutput(kind.Name(), value, input);
                return value;
            }, cancellation);
        }
        catch (InferenceFailure error)
        {
            await repository.Finish(claimed, error.Uncertain ? TranslationState.OutcomeUnknown : TranslationState.Failed, Now, cancellation, usage: error.Usage);
            return;
        }
        catch (Exception error) when (error is not OperationCanceledException)
        {
            await repository.Finish(claimed, TranslationState.OutcomeUnknown, Now, cancellation);
            return;
        }
        var receiptElement = receipt is null ? (JsonElement?)null : JsonSerializer.SerializeToElement(receipt);
        var settlement = await repository.Finish(claimed, TranslationState.Succeeded, Now, cancellation, output, usage, receiptElement);
        if (receipt is not null && settlement?.State == TranslationState.Succeeded)
            await exams.Store(owner, receipt, AssessmentResultInput.Read(output), cancellation);
    }

    public async Task Maintain(TranslationRequestRecord record, Func<string, CancellationToken, Task> enqueue, CancellationToken cancellation)
    {
        var now = Now;
        var active = await IsActive(record.UserId, cancellation);
        var id = record.RequestId;
        switch (record.State)
        {
            case TranslationState.Accepted:
                if (record.Deadline <= now || !active) await repository.Finish(record, TranslationState.Cancelled, now, cancellation);
                else await enqueue(id, cancellation);
                break;
            case TranslationState.Running:
                if (record.Deadline <= now) await repository.Finish(record, TranslationState.OutcomeUnknown, now, cancellation);
                break;
            default:
                if (!active || record.ResultExpiresAt is not { } expires || expires <= now) await repository.DeleteContent(id, cancellation);
                break;
        }
    }

    private static string RequestId(string owner, string? key) => Guid.TryParse(key, out var guid)
        ? CloudJson.UrlUuid($"fll:{owner}:{guid:D}").ToString() : throw new CloudException("INVALID_IDEMPOTENCY_KEY");

    private async Task<TranslationAccount> RequireActive(string owner, CancellationToken cancellation) =>
        await repository.Account(owner, cancellation) is { IsActive: true } account ? account : throw new CloudException("ACCOUNT_DISABLED", 403);

    private async Task<bool> IsActive(string owner, CancellationToken cancellation) =>
        (await repository.Account(owner, cancellation))?.IsActive == true;

    /// <summary>Validates an input; returns the typed translation input, or <c>null</c> for a prepared exam assessment.</summary>
    private TranslationInput? Validate(TranslationKind kind, JsonElement input)
    {
        if (kind != TranslationKind.ExamAssessment) return TranslationText.ParseInput(kind.Name(), input);
        exams.ValidatePrepared(input);
        return null;
    }

    private AssessmentReceipt AssessmentReceipt(TranslationContentRecord content)
    {
        if (content.AssessmentReceipt is { ValueKind: JsonValueKind.Object } receipt) return ExamJson.Read<AssessmentReceipt>(receipt);
        // A successful request can outlive a deployment while its attempt still needs the grade.
        if (content.Input is not { ValueKind: JsonValueKind.Object } input) throw new InvalidDataException("Missing assessment provenance");
        exams.ValidatePrepared(input);
        return exams.Receipt(input);
    }
}
