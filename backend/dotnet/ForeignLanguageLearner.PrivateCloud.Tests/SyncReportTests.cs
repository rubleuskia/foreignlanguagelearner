using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class SyncReportTests
{
    private const string Id = "0b6f6a1e-3f4c-4f7e-9b2a-6c1d2e3f4a5b";

    private static JsonObject Body() => JsonNode.Parse($$$"""
        {"schema_version":1,"report_id":"{{{Id}}}","kind":"late","comment":"Подсветка отстаёт на фразу","reported_at":"2026-12-20T10:00:00Z",
         "book":{"title":"Lalka","library_id":"lalka","language":"pl","resource_revision":"r1","track_count":3},
         "track":{"id":"t2","title":"Rozdział 2","index":1,"duration":1200.5,"alignment_status":"review-required","has_word_timings":true},
         "playback":{"position":431.2,"rate":1.25,"playing":true,"mode":"track"},
         "segments":[{"index":40,"start":425.0,"end":430.9,"text":"Poprzednia fraza.","active":false},
                     {"index":41,"start":431.0,"end":436.0,"text":"Ta fraza nie pasuje.","active":true},
                     {"index":42,"start":null,"end":null,"text":"Bez czasu.","active":false}],
         "words":[{"text":"Ta","start":431.0,"end":431.2,"spoken":true},{"text":"fraza","start":431.2,"end":431.2,"spoken":false}],
         "client":{"app_version":"1.4 (52)","os":"iOS 26.1","device":"iPhone17,1","locale":"ru_RU"}}
        """)!.AsObject();

    private static JsonElement Element(JsonNode node) => JsonSerializer.SerializeToElement(node);

    [Fact]
    public void ValidReportIsAcceptedWithOptionalFieldsAbsent()
    {
        var report = SyncReportValidator.Read(Element(Body()));
        Assert.Equal("late", report.Kind);
        Assert.Single(report.Segments, segment => segment.Active);
        var minimal = Body();
        minimal.Remove("comment");
        ((JsonObject)minimal["book"]!).Remove("library_id");
        Assert.Null(SyncReportValidator.Read(Element(minimal)).Comment);
    }

    [Theory]
    [InlineData("kind", "\"sideways\"")]
    [InlineData("report_id", "\"not-a-uuid\"")]
    [InlineData("schema_version", "2")]
    [InlineData("unexpected", "1")]
    [InlineData("comment", "\"\\u0000\"")]
    public void InvalidFieldsAreRejected(string field, string json)
    {
        var body = Body();
        body[field] = JsonNode.Parse(json);
        Assert.Equal("INVALID_SYNC_REPORT", Assert.Throws<CloudException>(() => SyncReportValidator.Read(Element(body))).Code);
    }

    [Fact]
    public void LimitsAndRangesAreEnforced()
    {
        void Rejects(Action<JsonObject> change)
        {
            var body = Body();
            change(body);
            Assert.Equal("INVALID_SYNC_REPORT", Assert.Throws<CloudException>(() => SyncReportValidator.Read(Element(body))).Code);
        }
        Rejects(body => body["comment"] = new string('a', 1001));
        Rejects(body => body["playback"]!["rate"] = 0);
        Rejects(body => body["playback"]!["mode"] = "video");
        Rejects(body => body["playback"]!["position"] = -1);
        Rejects(body => body["track"]!["index"] = 3);
        Rejects(body => body["segments"]!.AsArray()[0]!["active"] = true);
        Rejects(body => body["segments"] = new JsonArray(Enumerable.Range(0, 8).Select(index =>
            (JsonNode)new JsonObject { ["index"] = index, ["text"] = "x", ["active"] = false }).ToArray()));
        Rejects(body => ((JsonObject)body["client"]!).Remove("device"));
    }

    [LocalDynamoFact]
    public async Task ResendingTheSameReportIsIdempotentAndADifferentBodyConflicts()
    {
        await using var local = new LocalDynamo();
        var repository = new SyncReportRepository(local.Client, await local.Create("reports", "id"));
        var report = SyncReportValidator.Read(Element(Body()));
        var first = await repository.Store("owner", report, 1000, default);
        var again = await repository.Store("owner", report, 2000, default);
        Assert.Equal(1000, again.ReceivedAt);
        Assert.Equal(first, again);
        var stored = Assert.IsType<SyncReportRecord>(await repository.Get(Id, default));
        Assert.Equal(1000 + SyncReportRepository.Lifetime, stored.DeleteAfter);
        Assert.Equal("Lalka", stored.BookTitle);
        Assert.Equal("late", JsonDocument.Parse(stored.ReportJson).RootElement.GetProperty("kind").GetString());
        var changed = Body();
        changed["kind"] = "early";
        var conflict = await Assert.ThrowsAsync<CloudException>(() => repository.Store("owner", SyncReportValidator.Read(Element(changed)), 3000, default));
        Assert.Equal("IDEMPOTENCY_CONFLICT", conflict.Code);
        await Assert.ThrowsAsync<CloudException>(() => repository.Store("someone-else", report, 3000, default));
    }

    [Fact]
    public void ReceiptMatchesTheWireContract() =>
        Assert.Equal($$"""{"schema_version":1,"report_id":"{{Id}}","received_at":5}""",
            PrivateCloudJson.Serialize(new SyncReportReceipt { ReportId = Id, ReceivedAt = 5 }));
}
