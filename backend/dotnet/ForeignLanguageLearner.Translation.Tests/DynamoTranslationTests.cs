using System.Text.Json;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams.Aws;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.Translation.Tests;

public sealed class DynamoTranslationTests
{
    [LocalDynamoFact]
    public async Task ReplaysAndDuplicateDispatchesChargeAndInferOnce()
    {
        await using var local = new LocalDynamo();
        var scenario = await Scenario.Create(local);
        const string key = "34964dea-8646-463f-abc1-94d3431ebcb0";
        const string id = "6e91aad1-7e66-541e-b26d-4ae93af43659";
        var first = await scenario.Submit(key);
        Assert.Equal(id, first.RequestId);
        var row = Assert.IsType<TranslationRequestRecord>(await scenario.Repository.Request(id, default));
        Assert.Equal("929f73a5c0d79487f9aa398d9245dfd090086fd1b7adf7027aca5dbb3dd33743", row.Fingerprint);
        Assert.Equal(first, await scenario.Submit(key));
        await Task.WhenAll(scenario.Service.Execute(id, default), scenario.Service.Execute(id, default));

        var final = await scenario.Service.StatusByKey("alice", key, default);
        Assert.Equal(TranslationState.Succeeded, final.State);
        Assert.Equal(1, scenario.ProviderCalls);
        Assert.Equal(1, await scenario.Counter(row.QuotaKey!));
        Assert.Equal(0, await scenario.Counter("active:global"));
        Assert.Null((await scenario.Repository.Content(id, default))!.Input);
        Assert.Null((await scenario.Repository.Request(id, default))!.Legacy);
    }

    [LocalDynamoFact]
    public async Task ConcurrentAdmissionCannotOverdrawAllowanceAndCancellationReturnsTheReservation()
    {
        await using var local = new LocalDynamo();
        var scenario = await Scenario.Create(local);
        var attempts = await Task.WhenAll(Enumerable.Range(0, 12).Select(async _ =>
        {
            try { return await scenario.Submit(Guid.NewGuid().ToString()); }
            catch (CloudException error) when (error.Code == "ADMISSION_LIMIT") { return null; }
        }));
        var accepted = attempts.OfType<TranslationStatusResponse>().ToArray();
        Assert.InRange(accepted.Length, 1, 3);
        Assert.Equal(accepted.Length, await scenario.Counter("quota:alice:translations:2026-11"));
        var first = accepted[0].RequestId;
        var cancelled = await scenario.Service.Cancel("alice", first, default);
        Assert.Equal(TranslationState.Cancelled, cancelled.State);
        await scenario.Service.Execute(first, default);
        Assert.Equal(0, scenario.ProviderCalls);
        Assert.Equal(accepted.Length - 1, await scenario.Counter("quota:alice:translations:2026-11"));
        Assert.Null(await scenario.Repository.Content(first, default));
    }

    private sealed class Scenario
    {
        private readonly LocalDynamo local;
        private readonly TranslationTables tables;
        private int providerCalls;
        private static readonly JsonElement Input = JsonSerializer.SerializeToElement(new
        {
            schema_version = 1, selected_text = "cat cat", context = "cat cat", selection_location_utf16 = 0,
            selection_length_utf16 = 7, source_language = "en", target_language = "ru", words_to_explain = new[] { "cat", "cat" },
        });

        private Scenario(LocalDynamo local, TranslationTables tables, DateTimeOffset now)
        {
            this.local = local;
            this.tables = tables;
            Repository = new TranslationRepository(local.Client, tables, "Sandbox");
            var policy = new CloudPolicy("cloud-v1", new Dictionary<string, ProductAllowance> { ["monthly"] = new(3, 0) },
                100, 10, 5, 100, "gpt-5-mini", 2048, true, false);
            Service = new TranslationService(Repository, policy,
                new ExamAssessmentAdapter(() => throw new InvalidOperationException("Unexpected assessment"), "subscription"),
                new FixedTime(now), (_, validate, _) =>
                {
                    Interlocked.Increment(ref providerCalls);
                    var explanation = new { source_word = "cat", lemma = "cat", meaning = "кот" };
                    var result = JsonSerializer.SerializeToElement(new { phrase_translation = "кот кот", word_explanations = new[] { explanation, explanation } });
                    return Task.FromResult((validate(result), new TokenUsage(20, 30)));
                });
        }

        public TranslationRepository Repository { get; }
        public TranslationService Service { get; }
        public int ProviderCalls => providerCalls;

        public static async Task<Scenario> Create(LocalDynamo local)
        {
            var tables = new TranslationTables(await local.Create("requests", "request_id"), await local.Create("contents", "request_id"),
                await local.Create("usage", "counter_id"), await local.Create("accounts", "user_id"), await local.Create("subscriptions", "chain_key"));
            const long now = 1793491200;
            await local.Client.PutItemAsync(tables.Accounts, new Dictionary<string, AttributeValue>
            {
                ["user_id"] = new() { S = "alice" }, ["state"] = new() { S = "active" }, ["chain_ids"] = new() { SS = ["chain"] },
            });
            await local.Client.PutItemAsync(tables.Subscriptions, new Dictionary<string, AttributeValue>
            {
                ["chain_key"] = new() { S = "Sandbox#chain" }, ["user_id"] = new() { S = "alice" }, ["product_id"] = new() { S = "monthly" },
                ["status"] = new() { S = "subscribed" }, ["access_expires_at"] = new() { N = $"{now + 3600}" }, ["verified_at"] = new() { N = $"{now}" },
                ["revision"] = new() { N = "1" },
            });
            return new Scenario(local, tables, DateTimeOffset.FromUnixTimeSeconds(now));
        }

        public Task<TranslationStatusResponse> Submit(string key) => Service.Submit("alice", TranslationKind.Context, Input, key, default);

        public async Task<long> Counter(string key)
        {
            var response = await local.Client.GetItemAsync(new GetItemRequest
            {
                TableName = tables.Usage, Key = new() { ["counter_id"] = new() { S = key } }, ConsistentRead = true,
            });
            return long.Parse(response.Item["value"].N, System.Globalization.CultureInfo.InvariantCulture);
        }
    }

    private sealed class FixedTime(DateTimeOffset now) : TimeProvider
    {
        public override DateTimeOffset GetUtcNow() => now;
    }
}
