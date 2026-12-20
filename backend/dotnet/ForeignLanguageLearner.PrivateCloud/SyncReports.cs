using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

// "Out of sync here" reports sent from the book player (POST /v1/sync-reports). The app captures the playback position, the
// cues and word timings around it and its own version; Cloud Control lists the stored reports for triage. Field names are the
// contract with the iOS app and Cloud Control; change them only together.

#region Contract

/// <summary>Request body of <c>POST /v1/sync-reports</c>.</summary>
internal sealed record SyncReportInput
{
    [JsonPropertyName("schema_version"), JsonRequired] public required int SchemaVersion { get; init; }
    /// <summary>Client-generated UUID; resending the same report is idempotent.</summary>
    [JsonPropertyName("report_id"), JsonRequired] public required string ReportId { get; init; }
    [JsonPropertyName("kind"), JsonRequired] public required string Kind { get; init; }
    [JsonPropertyName("comment")] public string? Comment { get; init; }
    [JsonPropertyName("reported_at"), JsonRequired] public required string ReportedAt { get; init; }
    [JsonPropertyName("book"), JsonRequired] public required SyncReportBook Book { get; init; }
    [JsonPropertyName("track"), JsonRequired] public required SyncReportTrack Track { get; init; }
    [JsonPropertyName("playback"), JsonRequired] public required SyncReportPlayback Playback { get; init; }
    [JsonPropertyName("segments"), JsonRequired] public required IReadOnlyList<SyncReportSegment> Segments { get; init; }
    [JsonPropertyName("words"), JsonRequired] public required IReadOnlyList<SyncReportWord> Words { get; init; }
    [JsonPropertyName("client"), JsonRequired] public required SyncReportClient Client { get; init; }
}

internal sealed record SyncReportBook
{
    [JsonPropertyName("title"), JsonRequired] public required string Title { get; init; }
    /// <summary>Catalog id of a library book; <c>null</c> for a book the user imported.</summary>
    [JsonPropertyName("library_id")] public string? LibraryId { get; init; }
    [JsonPropertyName("language"), JsonRequired] public required string Language { get; init; }
    [JsonPropertyName("resource_revision"), JsonRequired] public required string ResourceRevision { get; init; }
    [JsonPropertyName("track_count"), JsonRequired] public required int TrackCount { get; init; }
}

internal sealed record SyncReportTrack
{
    [JsonPropertyName("id"), JsonRequired] public required string Id { get; init; }
    [JsonPropertyName("title"), JsonRequired] public required string Title { get; init; }
    [JsonPropertyName("index"), JsonRequired] public required int Index { get; init; }
    [JsonPropertyName("duration"), JsonRequired] public required double Duration { get; init; }
    [JsonPropertyName("alignment_status"), JsonRequired] public required string AlignmentStatus { get; init; }
    [JsonPropertyName("has_word_timings"), JsonRequired] public required bool HasWordTimings { get; init; }
}

internal sealed record SyncReportPlayback
{
    /// <summary>Seconds from the start of the track when the user pressed the button.</summary>
    [JsonPropertyName("position"), JsonRequired] public required double Position { get; init; }
    [JsonPropertyName("rate"), JsonRequired] public required double Rate { get; init; }
    [JsonPropertyName("playing"), JsonRequired] public required bool Playing { get; init; }
    /// <summary><c>track</c> (timed transcript) or <c>full</c> (full text).</summary>
    [JsonPropertyName("mode"), JsonRequired] public required string Mode { get; init; }
}

internal sealed record SyncReportSegment
{
    [JsonPropertyName("index"), JsonRequired] public required int Index { get; init; }
    [JsonPropertyName("start")] public double? Start { get; init; }
    [JsonPropertyName("end")] public double? End { get; init; }
    [JsonPropertyName("text"), JsonRequired] public required string Text { get; init; }
    /// <summary>The cue highlighted at <see cref="SyncReportPlayback.Position"/>.</summary>
    [JsonPropertyName("active"), JsonRequired] public required bool Active { get; init; }
}

internal sealed record SyncReportWord
{
    [JsonPropertyName("text"), JsonRequired] public required string Text { get; init; }
    [JsonPropertyName("start"), JsonRequired] public required double Start { get; init; }
    [JsonPropertyName("end"), JsonRequired] public required double End { get; init; }
    [JsonPropertyName("spoken"), JsonRequired] public required bool Spoken { get; init; }
}

internal sealed record SyncReportClient
{
    [JsonPropertyName("app_version"), JsonRequired] public required string AppVersion { get; init; }
    [JsonPropertyName("os"), JsonRequired] public required string Os { get; init; }
    [JsonPropertyName("device"), JsonRequired] public required string Device { get; init; }
    [JsonPropertyName("locale"), JsonRequired] public required string Locale { get; init; }
}

internal sealed record SyncReportReceipt
{
    [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
    [JsonPropertyName("report_id")] public required string ReportId { get; init; }
    [JsonPropertyName("received_at")] public required long ReceivedAt { get; init; }
}

/// <summary>Stored report: <c>id={report_id}</c>, the summary attributes Cloud Control lists and the validated body as JSON.</summary>
internal sealed record SyncReportRecord
{
    [JsonPropertyName("id"), JsonRequired] public required string Id { get; init; }
    [JsonPropertyName("owner"), JsonRequired] public required string Owner { get; init; }
    [JsonPropertyName("fingerprint"), JsonRequired] public required string Fingerprint { get; init; }
    [JsonPropertyName("received_at"), JsonRequired] public required long ReceivedAt { get; init; }
    [JsonPropertyName("delete_after"), JsonRequired] public required long DeleteAfter { get; init; }
    [JsonPropertyName("kind"), JsonRequired] public required string Kind { get; init; }
    [JsonPropertyName("book_title"), JsonRequired] public required string BookTitle { get; init; }
    [JsonPropertyName("track_id"), JsonRequired] public required string TrackId { get; init; }
    [JsonPropertyName("report_json"), JsonRequired] public required string ReportJson { get; init; }
}

#endregion

/// <summary>Validates report bodies; every limit keeps one report well under the 16 KiB body and the DynamoDB item size.</summary>
internal static class SyncReportValidator
{
    public const int MaximumBodyBytes = 16384;
    public static readonly string[] Kinds = ["early", "late", "wrong_text", "stuck", "other"];

    public static SyncReportInput Read(JsonElement body)
    {
        SyncReportInput? value;
        try { value = body.Deserialize<SyncReportInput>(PrivateCloudJson.Exact); }
        catch (JsonException) { throw Invalid(); }
        if (value is null || value.SchemaVersion != 1) throw Invalid();
        if (!Guid.TryParseExact(value.ReportId, "D", out var id) || id.ToString("D") != value.ReportId) throw Invalid();
        if (!Kinds.Contains(value.Kind, StringComparer.Ordinal)) throw Invalid();
        Text(value.Comment, 1000, allowEmpty: true);
        if (!DateTimeOffset.TryParse(value.ReportedAt, CultureInfo.InvariantCulture, DateTimeStyles.None, out _) || value.ReportedAt.Length > 40) throw Invalid();
        Text(value.Book.Title, 300); Text(value.Book.LibraryId, 120); Text(value.Book.Language, 20); Text(value.Book.ResourceRevision, 120, allowEmpty: true);
        if (value.Book.TrackCount is < 0 or > 10000) throw Invalid();
        Text(value.Track.Id, 200); Text(value.Track.Title, 300); Text(value.Track.AlignmentStatus, 40);
        if (value.Track.Index < 0 || value.Track.Index >= Math.Max(1, value.Book.TrackCount)) throw Invalid();
        Seconds(value.Track.Duration);
        Seconds(value.Playback.Position);
        if (!double.IsFinite(value.Playback.Rate) || value.Playback.Rate is <= 0 or > 4) throw Invalid();
        if (value.Playback.Mode is not ("track" or "full")) throw Invalid();
        if (value.Segments.Count > 7 || value.Segments.Count(segment => segment.Active) > 1) throw Invalid();
        foreach (var segment in value.Segments)
        {
            if (segment.Index < 0) throw Invalid();
            Text(segment.Text, 600, allowEmpty: true);
            if (segment.Start is { } start) Seconds(start);
            if (segment.End is { } end) Seconds(end);
        }
        if (value.Words.Count > 40) throw Invalid();
        foreach (var word in value.Words) { Text(word.Text, 80, allowEmpty: true); Seconds(word.Start); Seconds(word.End); }
        Text(value.Client.AppVersion, 40); Text(value.Client.Os, 40); Text(value.Client.Device, 40); Text(value.Client.Locale, 40);
        return value;
    }

    private static void Seconds(double value)
    {
        if (!double.IsFinite(value) || value < 0 || value > 360000) throw Invalid();
    }

    private static void Text(string? value, int maximum, bool allowEmpty = false)
    {
        if (value is null) return;
        if (value.Length > maximum || (!allowEmpty && value.Trim().Length == 0) || value.Any(character => char.IsControl(character) && character is not ('\n' or '\t')))
            throw Invalid();
    }

    private static CloudException Invalid() => new("INVALID_SYNC_REPORT");
}

/// <summary>Sync report table: one item per report, kept for 180 days through <c>delete_after</c>.</summary>
internal sealed class SyncReportRepository(IAmazonDynamoDB client, string table)
{
    public const long Lifetime = 180 * 86400;

    public async Task<SyncReportReceipt> Store(string owner, SyncReportInput report, long now, CancellationToken cancellation)
    {
        var json = JsonSerializer.Serialize(report, PrivateCloudJson.Wire);
        var record = new SyncReportRecord
        {
            Id = report.ReportId, Owner = owner, Fingerprint = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(report, PrivateCloudJson.Wire)),
            ReceivedAt = now, DeleteAfter = now + Lifetime, Kind = report.Kind, BookTitle = report.Book.Title, TrackId = report.Track.Id, ReportJson = json,
        };
        try
        {
            await client.PutItemAsync(new PutItemRequest
            {
                TableName = table, Item = CloudDynamo.Item(record, PrivateCloudJson.Storage), ConditionExpression = "attribute_not_exists(id)",
            }, cancellation);
            return new SyncReportReceipt { ReportId = record.Id, ReceivedAt = now };
        }
        catch (ConditionalCheckFailedException)
        {
            var previous = await Get(record.Id, cancellation);
            if (previous is null || previous.Owner != owner || previous.Fingerprint != record.Fingerprint) throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
            return new SyncReportReceipt { ReportId = previous.Id, ReceivedAt = previous.ReceivedAt };
        }
    }

    public async Task<SyncReportRecord?> Get(string id, CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest
        {
            TableName = table, ConsistentRead = true, Key = new DynamoItem { ["id"] = new AttributeValue { S = id } },
        }, cancellation);
        return result.Item is { Count: > 0 } item ? CloudDynamo.Item<SyncReportRecord>(item, PrivateCloudJson.Storage) : null;
    }
}
