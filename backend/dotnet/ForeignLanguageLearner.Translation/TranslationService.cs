using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams.Aws;
using static ForeignLanguageLearner.Cloud.CloudDynamo;

namespace ForeignLanguageLearner.Translation;

internal sealed class TranslationService(TranslationRepository repository, CloudPolicy policy, IExamAssessment exams, TimeProvider clock,
    Func<JsonObject, Func<JsonElement, JsonElement>, CancellationToken, Task<(JsonElement Result, TokenUsage Usage)>>? inference = null)
{
    private long Now => clock.GetUtcNow().ToUnixTimeSeconds();

    public async Task<JsonObject> Submit(string owner, string kind, JsonElement input, string? key, CancellationToken cancellation)
    {
        var account = await RequireActive(owner, cancellation);
        var assessment = kind == "exam_assessment";
        if (assessment) input = await exams.Prepare(owner, input, cancellation);
        Validate(kind, input);
        var id = RequestId(owner, key);
        var digest = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(new { kind, input }));
        var existing = await repository.Request(id, cancellation);
        if (existing is not null) return await Replay(owner, existing, digest, cancellation);
        if (!policy.Enabled) throw new CloudException("NEW_TRANSLATIONS_DISABLED", 503);
        var (model, effort) = TranslationText.InferenceSettings(input, policy.Model);
        var now = Now;
        var (subscription, allowance) = await repository.Access(account, policy, now, "translations", cancellation);
        var (period, reset) = CloudPolicy.Period(now);
        var record = new JsonObject
        {
            ["request_id"] = id, ["user_id"] = owner, ["kind"] = kind, ["feature"] = "translations", ["state"] = "accepted", ["revision"] = 1,
            ["fingerprint"] = digest, ["created_at"] = now, ["deadline"] = now + 600, ["period_id"] = period, ["reset_at"] = reset,
            ["policy_version"] = policy.Version, ["model"] = model, ["reasoning_effort"] = effort, ["output_tokens"] = policy.OutputTokens,
            ["delete_after"] = now + 90 * 86400,
        };
        try { await repository.Admit(record, JsonNode.Parse(input.GetRawText())!, subscription, allowance, policy, now, cancellation); }
        catch (CloudException)
        {
            existing = await repository.Request(id, cancellation);
            if (existing is not null) return await Replay(owner, existing, digest, cancellation);
            throw;
        }
        return await Status(owner, id, cancellation);
    }

    private async Task<JsonObject> Replay(string owner, JsonObject existing, string digest, CancellationToken cancellation)
    {
        if (existing.Text("fingerprint") != digest) throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
        return await Status(owner, existing.Text("request_id"), cancellation);
    }

    public async Task<JsonObject> StatusByKey(string owner, string? key, CancellationToken cancellation)
    {
        await RequireActive(owner, cancellation);
        return await Status(owner, RequestId(owner, key), cancellation);
    }

    public async Task<JsonObject> Status(string owner, string? id, CancellationToken cancellation)
    {
        await RequireActive(owner, cancellation);
        var record = string.IsNullOrEmpty(id) ? null : await repository.Request(id, cancellation);
        if (record is null || record.Text("user_id") != owner) throw new CloudException("NOT_FOUND", 404);
        var now = Now;
        if (record.Number("delete_after") <= now) throw new CloudException("REQUEST_EXPIRED", 410);
        var response = new JsonObject { ["schema_version"] = 1 };
        foreach (var field in new[] { "request_id", "state", "policy_version", "kind", "created_at" }) response[field] = record.Copy(field);
        if (record.Text("state") == "succeeded")
        {
            var content = await repository.Content(id!, cancellation);
            if (content is null || content.Number("expires_at") <= now) throw new CloudException("RESULT_EXPIRED", 410);
            var result = content["result"] ?? throw new InvalidDataException("Missing successful inference result");
            if (record.Text("kind") == "exam_assessment")
            {
                var receipt = AssessmentReceipt(content);
                await exams.Store(owner, receipt, result, cancellation);
            }
            response["result"] = result.DeepClone();
            response["result_expires_at"] = content.Number("expires_at");
        }
        return response;
    }

    public async Task<JsonObject> Cancel(string owner, string? id, CancellationToken cancellation)
    {
        await Status(owner, id, cancellation);
        var record = await repository.Request(id!, cancellation);
        if (record?["state"]?.ToString() == "accepted") await repository.Finish(record, "cancelled", Now, cancellation);
        return await Status(owner, id, cancellation);
    }

    public async Task Execute(string id, CancellationToken cancellation)
    {
        // The worker obtains credentials before calling Execute so an outage never claims an inference.
        var provider = inference ?? throw new InvalidOperationException("Translation inference is not configured");
        var record = await repository.Request(id, cancellation);
        if (record is null || record.Text("state") != "accepted") return;
        var now = Now;
        var content = await repository.Content(id, cancellation);
        var owner = record.Text("user_id");
        if (record.Text("policy_version") != policy.Version || content is null || content.Number("expires_at") <= now ||
            record.Number("deadline") <= now || !await IsActive(owner, cancellation))
        {
            await repository.Finish(record, "cancelled", now, cancellation);
            return;
        }
        var kind = record.Text("kind");
        var assessment = kind == "exam_assessment";
        var input = JsonSerializer.SerializeToElement(content["input"]);
        JsonObject body;
        JsonObject? receipt;
        try
        {
            Validate(kind, input);
            var (model, tokens, effort) = (record.Text("model"), (int)record.Number("output_tokens"), record["reasoning_effort"]?.ToString() ?? "minimal");
            body = assessment ? exams.ProviderBody(input, model, tokens, effort) : TranslationText.ProviderBody(kind, input, model, tokens, effort);
            receipt = assessment ? exams.Receipt(input) : null;
        }
        catch (Exception error) when (error is CloudException or JsonException or InvalidDataException)
        {
            await repository.Finish(record, "failed", now, cancellation);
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
                if (assessment) return exams.ValidateResult(value, input);
                TranslationText.ValidateOutput(kind, value, input);
                return value;
            }, cancellation);
        }
        catch (InferenceFailure error)
        {
            await repository.Finish(claimed, error.Uncertain ? "outcome_unknown" : "failed", Now, cancellation, usage: error.Usage);
            return;
        }
        catch (Exception error) when (error is not OperationCanceledException)
        {
            await repository.Finish(claimed, "outcome_unknown", Now, cancellation);
            return;
        }
        var result = JsonNode.Parse(output.GetRawText())!;
        var settlement = await repository.Finish(claimed, "succeeded", Now, cancellation, result, usage, receipt);
        if (receipt is not null && settlement?["state"]?.ToString() == "succeeded") await exams.Store(owner, receipt, result, cancellation);
    }

    public async Task Maintain(JsonObject record, Func<string, CancellationToken, Task> enqueue, CancellationToken cancellation)
    {
        var now = Now;
        var active = await IsActive(record.Text("user_id"), cancellation);
        var state = record.Text("state");
        var id = record.Text("request_id");
        if (state == "accepted")
        {
            if (record.Number("deadline") <= now || !active) await repository.Finish(record, "cancelled", now, cancellation);
            else await enqueue(id, cancellation);
        }
        else if (state == "running" && record.Number("deadline") <= now)
            await repository.Finish(record, "outcome_unknown", now, cancellation);
        else if (state is not ("accepted" or "running") && (!active || record["result_expires_at"] is null || record.Number("result_expires_at") <= now))
            await repository.DeleteContent(id, cancellation);
    }

    private static string RequestId(string owner, string? key) => Guid.TryParse(key, out var guid)
        ? CloudJson.UrlUuid($"fll:{owner}:{guid:D}").ToString() : throw new CloudException("INVALID_IDEMPOTENCY_KEY");

    private async Task<JsonObject> RequireActive(string owner, CancellationToken cancellation) =>
        await repository.Account(owner, cancellation) is { } account && account["state"]?.ToString() == "active"
            ? account : throw new CloudException("ACCOUNT_DISABLED", 403);

    private async Task<bool> IsActive(string owner, CancellationToken cancellation) =>
        (await repository.Account(owner, cancellation))?["state"]?.ToString() == "active";

    private void Validate(string kind, JsonElement input)
    {
        if (kind == "exam_assessment") exams.ValidatePrepared(input);
        else TranslationText.ValidateInput(kind, input);
    }

    private JsonObject AssessmentReceipt(JsonObject content)
    {
        if (content["assessment_receipt"] is JsonObject receipt) return receipt;
        // A successful request can outlive a deployment while its attempt still needs the grade.
        if (content["input"] is not JsonObject previous) throw new InvalidDataException("Missing assessment provenance");
        var input = JsonSerializer.SerializeToElement(previous);
        exams.ValidatePrepared(input);
        return exams.Receipt(input);
    }
}
