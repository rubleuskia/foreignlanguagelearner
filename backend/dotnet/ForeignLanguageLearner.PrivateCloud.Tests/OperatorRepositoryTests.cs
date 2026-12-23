using System.Text.Json;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class OperatorRepositoryTests
{
    private static readonly ModelAdmission Operator = new(1, null);

    [LocalDynamoFact]
    public async Task TrialCountsLifetimeRequestsAndGivesBackFailures()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        const long now = 1793491200;
        var trial = new ModelAdmission(100, new TrialAllowance("person", 2));
        var first = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, trial, default)).Record;
        Assert.Equal("person", first.TrialKey);
        var second = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, trial, default)).Record;
        Assert.Equal(2, await repository.TrialUsed("person", default));
        // A new account of the same person shares the trial, and the operator day counter is untouched.
        var exhausted = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account-b", Guid.NewGuid().ToString(), "f", now, trial, default));
        Assert.Equal(("TRIAL_EXHAUSTED", 403), (exhausted.Code, exhausted.Status));
        await repository.Admit("operator", Guid.NewGuid().ToString(), "f", now, Operator, default);
        await repository.Finish(first, OperatorRequestState.Failed, default);
        await repository.Finish(second, OperatorRequestState.Succeeded, default, JsonSerializer.SerializeToElement(new { ok = true }));
        Assert.Equal(1, await repository.TrialUsed("person", default));
        await repository.Admit("account-b", Guid.NewGuid().ToString(), "f", now, trial, default);
        // The shared trial-user day counter caps all trial users together.
        var day = new ModelAdmission(3, new TrialAllowance("someone-else", 100));
        var full = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account-c", Guid.NewGuid().ToString(), "f", now, day, default));
        Assert.Equal("ADMISSION_UNAVAILABLE", full.Code);
        Assert.Equal(0, await repository.TrialUsed("someone-else", default));
    }

    [LocalDynamoFact]
    public async Task QuestionsDrawOnADailyQuotaBesidesTheTrialAndGiveBackFailures()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        const long now = 1793491200;
        var counter = $"askday:{now / 86400}:person";
        var question = new ModelAdmission(100, new TrialAllowance("person", 100), new QuestionAllowance("person", 2));
        var first = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, question, default)).Record;
        Assert.Equal((counter, "person"), (first.QuestionCounter, first.TrialKey));
        var second = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, question, default)).Record;
        Assert.Equal((2, 2), (await repository.QuestionUsed(counter, default), await repository.TrialUsed("person", default)));
        // The quota is per person and per day: a new account of the same person shares it, a rejected question charges nothing.
        var exhausted = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account-b", Guid.NewGuid().ToString(), "f", now, question, default));
        Assert.Equal(("QUESTION_LIMIT_REACHED", 429), (exhausted.Code, exhausted.Status));
        Assert.Equal((2, 2), (await repository.QuestionUsed(counter, default), await repository.TrialUsed("person", default)));
        var tomorrow = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now + 86400, question, default)).Record;
        Assert.Equal($"askday:{now / 86400 + 1}:person", tomorrow.QuestionCounter);
        // A failed question gives its unit back to the quota and the trial; a successful one keeps both.
        await repository.Finish(first, OperatorRequestState.Failed, default);
        await repository.Finish(second, OperatorRequestState.Succeeded, default, JsonSerializer.SerializeToElement(new { answer = "ok" }));
        Assert.Equal((1, 2), (await repository.QuestionUsed(counter, default), await repository.TrialUsed("person", default)));
        await repository.Admit("account-b", Guid.NewGuid().ToString(), "f", now, question, default);
        // Other kinds leave the question counter alone; a used-up trial still wins over a free quota.
        var translation = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, new ModelAdmission(100, new TrialAllowance("person", 100)), default)).Record;
        Assert.Null(translation.QuestionCounter);
        Assert.Equal(2, await repository.QuestionUsed(counter, default));
        var trialOut = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now,
            new ModelAdmission(100, new TrialAllowance("person", 4), new QuestionAllowance("person", 100)), default));
        Assert.Equal("TRIAL_EXHAUSTED", trialOut.Code);
        // Operators have no trial but the same daily quota.
        var operatorQuestion = (await repository.Admit("operator", Guid.NewGuid().ToString(), "f", now, new ModelAdmission(50, null, new QuestionAllowance("op", 1)), default)).Record;
        Assert.Equal(($"askday:{now / 86400}:op", (string?)null), (operatorQuestion.QuestionCounter, operatorQuestion.TrialKey));
        var operatorOut = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("operator", Guid.NewGuid().ToString(), "f", now, new ModelAdmission(50, null, new QuestionAllowance("op", 1)), default));
        Assert.Equal("QUESTION_LIMIT_REACHED", operatorOut.Code);
        await repository.Finish(operatorQuestion, OperatorRequestState.OutcomeUnknown, default);
        Assert.Equal(0, await repository.QuestionUsed($"askday:{now / 86400}:op", default));
    }

    [LocalDynamoFact]
    public async Task ConcurrentReplayAdmitsOnceAndKeepsTheDailyCapAtomic()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        const long now = 1793491200;
        const string key = "34964dea-8646-463f-abc1-94d3431ebcb0";
        var results = await Task.WhenAll(Enumerable.Range(0, 6).Select(_ => repository.Admit("owner", key, "same", now, Operator, default)));
        var fresh = Assert.Single(results, result => result.Fresh).Record;
        Assert.All(results, result => Assert.Equal(OperatorRepository.RequestId("owner", key), result.Record.RequestId));
        var incompatible = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("owner", key, "different", now, Operator, default));
        Assert.Equal("IDEMPOTENCY_CONFLICT", incompatible.Code);
        var cap = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("owner", Guid.NewGuid().ToString(), "same", now, Operator, default));
        Assert.Equal("ADMISSION_UNAVAILABLE", cap.Code);
        await repository.Finish(fresh, OperatorRequestState.Succeeded, default, JsonSerializer.SerializeToElement(new { result = "value" }), new TokenUsage(3, 5));
        var completed = Assert.IsType<OperatorRequest>(await repository.Get(OperatorRepository.RequestId("owner", key), default));
        Assert.Equal(new StoredTokenUsage { InputTokens = 3, OutputTokens = 5 }, completed.TokenUsage);
        Assert.Equal("value", OperatorRepository.Public(completed, now).Result?.GetProperty("result").GetString());
    }

    [Fact]
    public void UnknownOutcomeAndExpirationPreserveThePublicContract()
    {
        var row = new OperatorRequest
        {
            Id = "id", RequestId = "id", Owner = "owner", Fingerprint = "f", State = OperatorRequestState.Running, CreatedAt = 100, DeleteAfter = 1000,
        };
        Assert.Equal("""{"schema_version":1,"request_id":"id","state":"running"}""", PrivateCloudJson.Serialize(OperatorRepository.Public(row, 129)));
        Assert.Equal(OperatorRequestState.OutcomeUnknown, OperatorRepository.Public(row, 130).State);
        Assert.Equal("RESULT_EXPIRED", Assert.Throws<CloudException>(() => OperatorRepository.Public(row, 1000)).Code);
    }

    [Fact]
    public void BookJobIdsUseTheOperatorRequestIdForm() =>
        Assert.Equal(OperatorRepository.RequestId("owner", "key"), ForeignLanguageLearner.Books.BookRepository.JobId("owner", "key"));
}
