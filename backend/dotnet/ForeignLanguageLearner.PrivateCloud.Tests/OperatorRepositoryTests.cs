using System.Text.Json;
using Amazon;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.Runtime;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class OperatorRepositoryTests
{
    private static readonly ModelAdmission Operator = new(1, null);

    private static async Task<int> Used(OperatorRepository repository, string person) =>
        (await repository.Status(ModelAllowance.Trial(person, 1000), default)).Used;

    [LocalDynamoFact]
    public async Task PremiumCountsACalendarMonthApartFromTheTrial()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        var now = new DateTimeOffset(2026, 12, 31, 23, 59, 0, TimeSpan.Zero).ToUnixTimeSeconds();
        var january = new DateTimeOffset(2027, 1, 1, 0, 0, 0, TimeSpan.Zero).ToUnixTimeSeconds();
        ModelAllowance Month(long at) => ModelAllowance.PremiumMonth("person", 2, at);
        async Task<OperatorRequest> Ask(ModelAllowance allowance, long at, int daily = 100) =>
            (await repository.Admit("account", Guid.NewGuid().ToString(), "f", at, new ModelAdmission(daily, allowance), default)).Record;

        // A used-up trial does not stop Premium, and Premium requests leave the trial as it was.
        await Ask(ModelAllowance.Trial("person", 1), now);
        var first = await Ask(Month(now), now);
        await Ask(Month(now), now);
        Assert.Equal(1, await Used(repository, "person"));
        Assert.Equal(new ModelRequestStatus(2, 2, 0) { ResetsAt = january }, await repository.Status(Month(now), default));
        var full = await Assert.ThrowsAsync<CloudException>(() => Ask(Month(now), now));
        Assert.Equal(("MONTHLY_LIMIT_REACHED", 429), (full.Code, full.Status));

        // A new month starts from zero; a December failure is given back to December.
        await Ask(Month(january), january);
        await repository.Finish(first, OperatorRequestState.Failed, default);
        Assert.Equal((1, 1), ((await repository.Status(Month(now), default)).Used, (await repository.Status(Month(january), default)).Used));

        // After Premium ends the used-up trial applies again, and free users cannot fill the Premium day.
        Assert.Equal("TRIAL_EXHAUSTED", (await Assert.ThrowsAsync<CloudException>(() => Ask(ModelAllowance.Trial("person", 1), january))).Code);
        await Ask(ModelAllowance.Trial("other", 5), january);
        Assert.Equal("ADMISSION_UNAVAILABLE", (await Assert.ThrowsAsync<CloudException>(() => Ask(ModelAllowance.Trial("other", 5), january, daily: 1))).Code);
        await Ask(Month(january), january, daily: 2);
    }

    [LocalDynamoFact]
    public async Task TrialCountsLifetimeRequestsAndGivesBackFailures()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        const long now = 1793491200;
        var trial = new ModelAdmission(100, ModelAllowance.Trial("person", 2));
        var first = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, trial, default)).Record;
        Assert.Equal("trial:person", first.AllowanceCounter);
        var second = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, trial, default)).Record;
        Assert.Equal(2, await Used(repository, "person"));
        // A new account of the same person shares the trial, and the operator day counter is untouched.
        var exhausted = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account-b", Guid.NewGuid().ToString(), "f", now, trial, default));
        Assert.Equal(("TRIAL_EXHAUSTED", 403), (exhausted.Code, exhausted.Status));
        await repository.Admit("operator", Guid.NewGuid().ToString(), "f", now, Operator, default);
        await repository.Finish(first, OperatorRequestState.Failed, default);
        await repository.Finish(second, OperatorRequestState.Succeeded, default, JsonSerializer.SerializeToElement(new { ok = true }));
        Assert.Equal(1, await Used(repository, "person"));
        await repository.Admit("account-b", Guid.NewGuid().ToString(), "f", now, trial, default);
        // The shared trial-user day counter caps all trial users together.
        var day = new ModelAdmission(3, ModelAllowance.Trial("someone-else", 100));
        var full = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account-c", Guid.NewGuid().ToString(), "f", now, day, default));
        Assert.Equal("ADMISSION_UNAVAILABLE", full.Code);
        Assert.Equal(0, await Used(repository, "someone-else"));
    }

    [LocalDynamoFact]
    public async Task QuestionsDrawOnADailyQuotaBesidesTheTrialAndGiveBackFailures()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        const long now = 1793491200;
        var counter = $"askday:{now / 86400}:person";
        var question = new ModelAdmission(100, ModelAllowance.Trial("person", 100), new QuestionAllowance("person", 2));
        var first = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, question, default)).Record;
        Assert.Equal((counter, "trial:person"), (first.QuestionCounter, first.AllowanceCounter));
        var second = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, question, default)).Record;
        Assert.Equal((2, 2), (await repository.QuestionUsed(counter, default), await Used(repository, "person")));
        // The quota is per person and per day: a new account of the same person shares it, a rejected question charges nothing.
        var exhausted = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account-b", Guid.NewGuid().ToString(), "f", now, question, default));
        Assert.Equal(("QUESTION_LIMIT_REACHED", 429), (exhausted.Code, exhausted.Status));
        Assert.Equal((2, 2), (await repository.QuestionUsed(counter, default), await Used(repository, "person")));
        var tomorrow = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now + 86400, question, default)).Record;
        Assert.Equal($"askday:{now / 86400 + 1}:person", tomorrow.QuestionCounter);
        // A failed question gives its unit back to the quota and the trial; a successful one keeps both.
        await repository.Finish(first, OperatorRequestState.Failed, default);
        await repository.Finish(second, OperatorRequestState.Succeeded, default, JsonSerializer.SerializeToElement(new { answer = "ok" }));
        Assert.Equal((1, 2), (await repository.QuestionUsed(counter, default), await Used(repository, "person")));
        await repository.Admit("account-b", Guid.NewGuid().ToString(), "f", now, question, default);
        // Other kinds leave the question counter alone; a used-up trial still wins over a free quota.
        var translation = (await repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now, new ModelAdmission(100, ModelAllowance.Trial("person", 100)), default)).Record;
        Assert.Null(translation.QuestionCounter);
        Assert.Equal(2, await repository.QuestionUsed(counter, default));
        var trialOut = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now,
            new ModelAdmission(100, ModelAllowance.Trial("person", 4), new QuestionAllowance("person", 100)), default));
        Assert.Equal("TRIAL_EXHAUSTED", trialOut.Code);
        // With both used up the trial is the answer: tomorrow's questions would not help.
        var bothOut = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account-a", Guid.NewGuid().ToString(), "f", now,
            new ModelAdmission(100, ModelAllowance.Trial("person", 4), new QuestionAllowance("person", 2)), default));
        Assert.Equal("TRIAL_EXHAUSTED", bothOut.Code);
        // Operators have no trial but the same daily quota.
        var operatorQuestion = (await repository.Admit("operator", Guid.NewGuid().ToString(), "f", now, new ModelAdmission(50, null, new QuestionAllowance("op", 1)), default)).Record;
        Assert.Equal(($"askday:{now / 86400}:op", (string?)null), (operatorQuestion.QuestionCounter, operatorQuestion.AllowanceCounter));
        var operatorOut = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("operator", Guid.NewGuid().ToString(), "f", now, new ModelAdmission(50, null, new QuestionAllowance("op", 1)), default));
        Assert.Equal("QUESTION_LIMIT_REACHED", operatorOut.Code);
        await repository.Finish(operatorQuestion, OperatorRequestState.OutcomeUnknown, default);
        Assert.Equal(0, await repository.QuestionUsed($"askday:{now / 86400}:op", default));
    }

    [LocalDynamoFact]
    public async Task ARequestOfSeveralUnitsIsAdmittedOnlyWholeAndGivesAllOfThemBack()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        const long now = 1793491200;
        var month = ModelAllowance.PremiumMonth("person", 10, now);
        ModelAdmission Page(int units, int daily = 100, ModelAllowance? allowance = null) => new(daily, allowance ?? month, Units: units);
        async Task<OperatorRequest> Ask(ModelAdmission admission) =>
            (await repository.Admit("account", Guid.NewGuid().ToString(), "f", now, admission, default)).Record;
        async Task<int> Used() => (await repository.Status(month, default)).Used;

        var first = await Ask(Page(4));
        var second = await Ask(Page(4));
        Assert.Equal((4, (int?)null, 8), (first.Units, (await Ask(new ModelAdmission(100, ModelAllowance.Trial("other", 5)))).Units, await Used()));
        // Three units do not fit the two that are left, and nothing of them is charged; two do.
        var full = await Assert.ThrowsAsync<CloudException>(() => Ask(Page(3)));
        Assert.Equal(("MONTHLY_LIMIT_REACHED", 429, 8), (full.Code, full.Status, await Used()));
        var third = await Ask(Page(2));
        Assert.Equal(10, await Used());
        Assert.Equal("MONTHLY_LIMIT_REACHED", (await Assert.ThrowsAsync<CloudException>(() => Ask(Page(1)))).Code);
        // A failed page gives back every unit it took; a successful one keeps them.
        await repository.Finish(first, OperatorRequestState.Failed, default);
        await repository.Finish(second, OperatorRequestState.Succeeded, default, JsonSerializer.SerializeToElement(new { translations = new[] { "a" } }));
        await repository.Finish(third, OperatorRequestState.OutcomeUnknown, default);
        Assert.Equal(4, await Used());
        // A request larger than the whole allowance is refused even while nothing is used.
        var trial = ModelAllowance.Trial("newcomer", 2);
        Assert.Equal("TRIAL_EXHAUSTED", (await Assert.ThrowsAsync<CloudException>(() => Ask(Page(3, allowance: trial)))).Code);
        Assert.Equal(0, (await repository.Status(trial, default)).Used);
        await Ask(Page(2, allowance: trial));
        // The daily limit of all users together is counted in units too: 4 + 4 + 2 + 2 are in, with the other user's one.
        var other = ModelAllowance.PremiumMonth("someone-else", 100, now);
        await Ask(Page(4, daily: 11, allowance: other));
        Assert.Equal("ADMISSION_UNAVAILABLE", (await Assert.ThrowsAsync<CloudException>(() => Ask(Page(1, daily: 11, allowance: other)))).Code);
    }

    [LocalDynamoFact]
    public async Task AttemptsOfADayAreCappedForEachPersonAndNeverGivenBack()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        const long now = 1793491200;
        ModelAdmission Admission(string person, int attempts = 3) =>
            new(100, ModelAllowance.PremiumMonth(person, 100, now), Attempts: new AttemptAllowance(person, attempts));
        async Task<OperatorRequest> Ask(string person, long at = now, string? key = null) =>
            (await repository.Admit("account-" + person, key ?? Guid.NewGuid().ToString(), "f", at, Admission(person), default)).Record;

        const string key = "34964dea-8646-463f-abc1-94d3431ebcb0";
        var first = await Ask("person", key: key);
        // Requests that fail give their units back, but not the attempts.
        await repository.Finish(first, OperatorRequestState.Failed, default);
        await repository.Finish(await Ask("person"), OperatorRequestState.Failed, default);
        // A repeated request with the same key is the same attempt.
        Assert.Equal(first.RequestId, (await Ask("person", key: key)).RequestId);
        await repository.Finish(await Ask("person"), OperatorRequestState.OutcomeUnknown, default);
        Assert.Equal(0, (await repository.Status(ModelAllowance.PremiumMonth("person", 100, now), default)).Used);
        var refused = await Assert.ThrowsAsync<CloudException>(() => Ask("person"));
        Assert.Equal(("DAILY_ATTEMPTS_REACHED", 429), (refused.Code, refused.Status));
        // The cap is one person's and one day's; the operator has none.
        await Ask("someone-else");
        await Ask("person", now + 86400);
        for (var request = 0; request < 5; request++) await repository.Admit("operator", Guid.NewGuid().ToString(), "f", now, new ModelAdmission(50, null), default);
        // A used-up month is the answer before the attempts: waiting for tomorrow would not help.
        var monthOut = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("account", Guid.NewGuid().ToString(), "f", now,
            new ModelAdmission(100, ModelAllowance.PremiumMonth("person", 0, now), Attempts: new AttemptAllowance("person", 3)), default));
        Assert.Equal("MONTHLY_LIMIT_REACHED", monthOut.Code);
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
    public async Task AWriteThatCollidesOnTheCommonCounterIsTriedAgain()
    {
        const long now = 1793491200;
        var trial = new ModelAdmission(100, ModelAllowance.Trial("person", 100));
        Task<(OperatorRequest Record, bool Fresh)> Ask(CollidingDynamo dynamo) =>
            new OperatorRepository(dynamo, "operator").Admit("account", Guid.NewGuid().ToString(), "f", now, trial, default);

        using var busy = new CollidingDynamo(2, "None", "TransactionConflict", "None");
        var admitted = await Ask(busy);
        Assert.Equal((true, 3), (admitted.Fresh, busy.Writes));

        // A failed request gives its unit back through the same write.
        using var refund = new CollidingDynamo(1, "None", "TransactionConflict");
        await new OperatorRepository(refund, "operator").Finish(admitted.Record, OperatorRequestState.Failed, default);
        Assert.Equal(2, refund.Writes);

        // A failed condition is the answer even next to a collision.
        using var usedUp = new CollidingDynamo(1, "None", "TransactionConflict", "ConditionalCheckFailed");
        Assert.Equal("TRIAL_EXHAUSTED", (await Assert.ThrowsAsync<CloudException>(() => Ask(usedUp))).Code);
        Assert.Equal(1, usedUp.Writes);

        using var stuck = new CollidingDynamo(int.MaxValue, "None", "TransactionConflict", "None");
        Assert.Equal("ADMISSION_UNAVAILABLE", (await Assert.ThrowsAsync<CloudException>(() => Ask(stuck))).Code);
        Assert.Equal(OperatorRepository.WriteAttempts, stuck.Writes);
    }

    /// <summary>Cancels the first writes for the given reasons, one per item, and accepts the rest.</summary>
    private sealed class CollidingDynamo(int cancelled, params string[] reasons)
        : AmazonDynamoDBClient(new AnonymousAWSCredentials(), RegionEndpoint.EUNorth1)
    {
        public int Writes { get; private set; }

        public override Task<TransactWriteItemsResponse> TransactWriteItemsAsync(TransactWriteItemsRequest request, CancellationToken cancellationToken = default)
        {
            if (++Writes > cancelled) return Task.FromResult(new TransactWriteItemsResponse());
            Assert.Equal(reasons.Length, request.TransactItems.Count);
            throw new TransactionCanceledException("cancelled") { CancellationReasons = [.. reasons.Select(code => new CancellationReason { Code = code })] };
        }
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
