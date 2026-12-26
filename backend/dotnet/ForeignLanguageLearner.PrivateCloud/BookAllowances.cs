using System.Globalization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// What a person may do with books: catalog books and own files need Premium, the books free for everyone need nothing. The daily
/// download counter of <paramref name="dailyDownloadBytes"/> lives here too, keyed by the person (<see cref="AccountAccess.TrialKey"/>).
/// </summary>
internal sealed class BookAllowances(IAmazonDynamoDB client, string table, long dailyDownloadBytes, TimeProvider clock)
{
    public PremiumEntitlements Premium { get; } = new(client, table, clock);

    public async Task<bool> IsPremium(string person, CancellationToken cancellation) => await Premium.ActiveUntil(person, cancellation) is not null;

    /// <summary>Throws <c>PREMIUM_REQUIRED</c> (403) without an active Premium.</summary>
    public async Task RequirePremium(string person, CancellationToken cancellation)
    {
        if (!await IsPremium(person, cancellation)) throw new CloudException("PREMIUM_REQUIRED", 403);
    }

    /// <summary>
    /// Counts a book archive of <paramref name="bytes"/> against the person's downloads of this UTC day, before its address is signed:
    /// sending it costs data transfer each time, with Premium too. A download is admitted while the day is under
    /// the budget, so the last one may pass it; after that it is <c>DOWNLOAD_LIMIT_REACHED</c> (429).
    /// The record, <c>id=downloadday:{UTC day}:{person key}</c>, expires two days later.
    /// </summary>
    public async Task CountDownload(string person, long bytes, CancellationToken cancellation)
    {
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        try
        {
            await client.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = Key($"downloadday:{now / 86400}:{person}"),
                UpdateExpression = "SET delete_after = :ttl ADD download_bytes :bytes",
                ConditionExpression = "attribute_not_exists(download_bytes) OR download_bytes < :limit",
                ExpressionAttributeValues = new()
                {
                    [":ttl"] = N(now + 2 * 86400), [":bytes"] = N(Math.Max(0, bytes)), [":limit"] = N(dailyDownloadBytes),
                },
            }, cancellation);
        }
        catch (ConditionalCheckFailedException) { throw new CloudException("DOWNLOAD_LIMIT_REACHED", 429); }
    }

    private static DynamoItem Key(string id) => new() { ["id"] = S(id) };
    private static AttributeValue S(string value) => new() { S = value };
    private static AttributeValue N(long value) => new() { N = value.ToString(CultureInfo.InvariantCulture) };
}

/// <summary>What a signed-in account may do with catalog books and their import jobs in the book API.</summary>
internal sealed class CatalogBookAccess(AccountAccess account, BookAllowances allowances) : ICatalogImportAccess
{
    public bool IsOperator => account.IsOperator;

    public Task RequireImport(CancellationToken cancellation) =>
        account.IsOperator ? Task.CompletedTask : allowances.RequirePremium(account.TrialKey, cancellation);
}
