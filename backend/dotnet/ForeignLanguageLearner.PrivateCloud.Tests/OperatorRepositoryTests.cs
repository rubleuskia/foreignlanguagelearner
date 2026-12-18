using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class OperatorRepositoryTests
{
    [LocalDynamoFact]
    public async Task RecreatedOperatorCannotTakeOwnershipOfExistingRequests()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        await repository.Pin("original-sub", default);
        await repository.Pin("original-sub", default);
        var error = await Assert.ThrowsAsync<CloudException>(() => repository.Pin("recreated-sub", default));
        Assert.Equal("OPERATOR_SUBJECT_CHANGED", error.Code);
        Assert.Equal("original-sub", (await repository.Get("operator", default))!["subject"]!.ToString());
    }

    [LocalDynamoFact]
    public async Task ConcurrentReplayAdmitsOnceAndKeepsTheDailyCapAtomic()
    {
        await using var local = new LocalDynamo();
        var repository = new OperatorRepository(local.Client, await local.Create("operator", "id"));
        const long now = 1793491200;
        const string key = "34964dea-8646-463f-abc1-94d3431ebcb0";
        var results = await Task.WhenAll(Enumerable.Range(0, 6).Select(_ => repository.Admit("owner", key, "same", now, 1, default)));
        var fresh = Assert.Single(results, result => result.Fresh).Record;
        Assert.All(results, result => Assert.Equal(OperatorRepository.RequestId("owner", key), result.Record["request_id"]!.ToString()));
        var incompatible = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("owner", key, "different", now, 1, default));
        Assert.Equal("IDEMPOTENCY_CONFLICT", incompatible.Code);
        var cap = await Assert.ThrowsAsync<CloudException>(() => repository.Admit("owner", Guid.NewGuid().ToString(), "same", now, 1, default));
        Assert.Equal("ADMISSION_UNAVAILABLE", cap.Code);
        await repository.Finish(fresh, "succeeded", default, new JsonObject { ["result"] = "value" }, new TokenUsage(3, 5));
        var completed = Assert.IsType<JsonObject>(await repository.Get(OperatorRepository.RequestId("owner", key), default));
        Assert.Equal("value", OperatorRepository.Public(completed, now)["result"]?["result"]?.ToString());
    }

    [Fact]
    public void UnknownOutcomeAndExpirationPreserveThePublicContract()
    {
        var row = new JsonObject { ["request_id"] = "id", ["state"] = "running", ["created_at"] = 100, ["delete_after"] = 1000 };
        Assert.Equal("running", OperatorRepository.Public(row, 129)["state"]!.ToString());
        Assert.Equal("outcome_unknown", OperatorRepository.Public(row, 130)["state"]!.ToString());
        Assert.Equal("RESULT_EXPIRED", Assert.Throws<CloudException>(() => OperatorRepository.Public(row, 1000)).Code);
    }
}
