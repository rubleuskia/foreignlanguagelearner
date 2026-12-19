using System.Text.Json;
using Amazon.Lambda.Serialization.SystemTextJson;
using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.Translation.Tests;

/// <summary>Wire formats that the app, the queues and the Lambda runtime depend on.</summary>
public sealed class TranslationContractTests
{
    [Fact]
    public void StatusResponseNamesStatesAndOmitsResultUntilSuccess()
    {
        var pending = new TranslationStatusResponse
        {
            RequestId = "r", State = TranslationState.OutcomeUnknown, PolicyVersion = "p", Kind = TranslationKind.ExamAssessment, CreatedAt = 5,
        };
        Assert.Equal("""{"schema_version":1,"request_id":"r","state":"outcome_unknown","policy_version":"p","kind":"exam_assessment","created_at":5}""",
            JsonSerializer.Serialize(pending, CloudJsonOptions.Wire));
        var done = pending with { State = TranslationState.Succeeded, Result = JsonDocument.Parse("""{"a":"кот"}""").RootElement, ResultExpiresAt = 9 };
        Assert.Equal("""{"statusCode":200,"headers":{"content-type":"application/json","cache-control":"no-store"},"body":"{\"schema_version\":1,\"request_id\":\"r\",\"state\":\"succeeded\",\"policy_version\":\"p\",\"kind\":\"exam_assessment\",\"created_at\":5,\"result\":{\"a\":\"\\u043A\\u043E\\u0442\"},\"result_expires_at\":9}"}""",
            LambdaJson(CloudResponse.Json(200, done)));
    }

    [Fact]
    public void BatchFailuresKeepUnknownIdentifiersAndQueueMessagesKeepTheirShape()
    {
        Assert.Equal("""{"batchItemFailures":[{"itemIdentifier":null},{"itemIdentifier":"m"}]}""", LambdaJson(new CloudBatchResponse
        {
            BatchItemFailures = [new CloudBatchFailure { ItemIdentifier = null }, new CloudBatchFailure { ItemIdentifier = "m" }],
        }));
        Assert.Equal("""{"kind":"requests"}""", JsonSerializer.Serialize(new MaintenanceTask { Kind = "requests" }, CloudJsonOptions.Wire));
        Assert.Equal("""{"kind":"contents","cursor":{"request_id":{"S":"r"}}}""", JsonSerializer.Serialize(new MaintenanceTask
        {
            Kind = "contents", Cursor = new MaintenanceCursor { RequestId = new DynamoStreamValue { S = "r" } },
        }, CloudJsonOptions.Wire));
        Assert.Equal("""{"id":"r"}""", JsonSerializer.Serialize(new InferenceMessage { Id = "r" }, CloudJsonOptions.Wire));
    }

    private static string LambdaJson<T>(T value)
    {
        using var stream = new MemoryStream();
        new DefaultLambdaJsonSerializer().Serialize(value, stream);
        return System.Text.Encoding.UTF8.GetString(stream.ToArray());
    }
}
