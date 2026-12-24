using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class FeedbackTests
{
    private const string Id = "0b6f6a1e-3f4c-4f7e-9b2a-6c1d2e3f4a5b";

    private static JsonObject Body(string id = Id, string text = "Не хватает тёмной темы") => new()
    {
        ["schema_version"] = 1, ["feedback_id"] = id, ["text"] = text,
        ["client"] = new JsonObject { ["app_version"] = "1.4 (52)", ["os"] = "iOS 26.1", ["device"] = "iPhone17,1", ["locale"] = "ru_RU" },
    };

    private static FeedbackInput Input(string? id = null, string text = "Текст") =>
        FeedbackValidator.Read(JsonSerializer.SerializeToElement(Body(id ?? Guid.NewGuid().ToString("D"), text)));

    [Fact]
    public void TextIsTrimmedAndLimited()
    {
        Assert.Equal("Первая\nвторая", Input(text: "  Первая\nвторая \n").Text);
        Assert.Equal(2000, Input(text: new string('я', 2000)).Text.Length);
        // The longest message fits the body limit even when every character is escaped.
        Assert.True(Body(text: new string('я', 2000)).ToJsonString().Length < FeedbackValidator.MaximumBodyBytes);
    }

    [Fact]
    public void InvalidMessagesAreRejected()
    {
        void Rejects(Action<JsonObject> change)
        {
            var body = Body();
            change(body);
            Assert.Equal("INVALID_FEEDBACK", Assert.Throws<CloudException>(() => FeedbackValidator.Read(JsonSerializer.SerializeToElement(body))).Code);
        }
        Rejects(body => body["text"] = " \n ");
        Rejects(body => body["text"] = null);
        Rejects(body => body["text"] = new string('a', 2001));
        Rejects(body => body["text"] = "a\u0000");
        Rejects(body => body["schema_version"] = 2);
        Rejects(body => body["feedback_id"] = "pending");
        Rejects(body => body["status"] = "answered");
        Rejects(body => body["client"] = null);
        Rejects(body => ((JsonObject)body["client"]!).Remove("device"));
    }

    [Fact]
    public void ListMatchesTheWireContract() => Assert.Equal(
        """{"schema_version":1,"pending_limit":3,"items":[{"id":"b","text":"two","status":"pending","created_at":7},{"id":"a","text":"one","status":"answered","created_at":5,"answer":"ok","answered_at":6}]}""",
        PrivateCloudJson.Serialize(new FeedbackList
        {
            Items =
            [
                new FeedbackView { Id = "b", Text = "two", Status = FeedbackStatus.Pending, CreatedAt = 7 },
                new FeedbackView { Id = "a", Text = "one", Status = FeedbackStatus.Answered, CreatedAt = 5, Answer = "ok", AnsweredAt = 6 },
            ],
        }));

    [LocalDynamoFact]
    public async Task ThreeMessagesMayWaitAndAnAnswerFreesAPlace()
    {
        await using var local = new LocalDynamo();
        var table = await local.Create("feedback", "owner", "id");
        var repository = new FeedbackRepository(local.Client, table);
        var first = Input(Id);
        Assert.Equal(FeedbackStatus.Pending, (await repository.Store("anna", first, 1000, default)).Status);
        await repository.Store("anna", Input(), 1001, default);
        await repository.Store("anna", Input(), 1002, default);
        Assert.Equal("FEEDBACK_LIMIT", (await Assert.ThrowsAsync<CloudException>(() => repository.Store("anna", Input(), 1003, default))).Code);
        // A resent message is the stored one even with every place taken; another text under its id is not.
        Assert.Equal(1000, (await repository.Store("anna", first, 2000, default)).CreatedAt);
        Assert.Equal("IDEMPOTENCY_CONFLICT", (await Assert.ThrowsAsync<CloudException>(() => repository.Store("anna", Input(Id, "Другой"), 2000, default))).Code);
        // Other people have their own places and see only their own messages.
        await repository.Store("boris", Input(), 1004, default);
        Assert.Single((await repository.List("boris", default)).Items);

        await Answer(local, table, "anna", Id);
        await repository.Store("anna", Input(), 1005, default);
        var items = (await repository.List("anna", default)).Items;
        Assert.Equal([1005, 1002, 1001, 1000], items.Select(item => item.CreatedAt));
        Assert.Equal((FeedbackStatus.Answered, "Спасибо", 1500L), (items[3].Status, items[3].Answer, items[3].AnsweredAt));
        Assert.Equal("FEEDBACK_LIMIT", (await Assert.ThrowsAsync<CloudException>(() => repository.Store("anna", Input(), 1006, default))).Code);
    }

    [LocalDynamoFact]
    public async Task ParallelMessagesCannotPassTheLimit()
    {
        await using var local = new LocalDynamo();
        var repository = new FeedbackRepository(local.Client, await local.Create("feedback", "owner", "id"));
        await Task.WhenAll(Enumerable.Range(0, 6).Select(async index =>
        {
            try { await repository.Store("anna", Input(), index, default); }
            catch (CloudException error) when (error.Code == "FEEDBACK_LIMIT") { }
            catch (TransactionCanceledException) { }
        }));
        Assert.InRange((await repository.List("anna", default)).Items.Count, 1, FeedbackRepository.PendingLimit);
    }

    /// <summary>The transaction Cloud Control sends (<c>ControlFeedback.AnswerTransaction</c>).</summary>
    private static Task Answer(LocalDynamo local, string table, string owner, string id) => local.Client.TransactWriteItemsAsync(new TransactWriteItemsRequest
    {
        TransactItems =
        [
            new TransactWriteItem { Update = new Update
            {
                TableName = table, Key = new() { ["owner"] = new() { S = owner }, ["id"] = new() { S = id } },
                UpdateExpression = "SET #status = :answered, answer = :answer, answered_at = :now", ConditionExpression = "#status = :pending",
                ExpressionAttributeNames = new() { ["#status"] = "status" },
                ExpressionAttributeValues = new()
                {
                    [":answered"] = new() { S = "answered" }, [":pending"] = new() { S = "pending" }, [":answer"] = new() { S = "Спасибо" }, [":now"] = new() { N = "1500" },
                },
            } },
            new TransactWriteItem { Update = new Update
            {
                TableName = table, Key = new() { ["owner"] = new() { S = owner }, ["id"] = new() { S = "pending" } },
                UpdateExpression = "DELETE feedback_ids :ids", ExpressionAttributeValues = new() { [":ids"] = new() { SS = [id] } },
            } },
        ],
    });
}
