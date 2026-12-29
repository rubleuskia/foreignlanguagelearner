using System.Globalization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>The catalog books free for everyone, and the bytes of book archives a person may be given to download per UTC day.</summary>
internal sealed record BookLimits(IReadOnlySet<string> FreeBooks, long DailyDownloadBytes);

/// <summary>Alignments of one person whose job records are gone: jobs created this UTC day and audio seconds finished this UTC month.</summary>
internal sealed record AlignmentCarry(int CreatedToday, long MonthSeconds);

/// <summary>
/// What a person may do with books, in the account table. Without Premium only the free books of the catalog
/// (<see cref="BookLimits.FreeBooks"/>) can be added; the rest of the catalog and own books need Premium. Records are keyed by the
/// person (<see cref="AccountAccess.TrialKey"/>), not the account, so recreating the account changes nothing. The daily download
/// counter and the alignments carried over from deleted jobs live here too.
/// </summary>
internal sealed class BookAllowances(IAmazonDynamoDB client, string table, BookLimits limits, TimeProvider clock)
{
    public PremiumEntitlements Premium { get; } = new(client, table, clock);

    public async Task<bool> IsPremium(string person, CancellationToken cancellation) => await Premium.ActiveUntil(person, cancellation) is not null;

    /// <summary>The catalog books everyone keeps without Premium, in a stable order.</summary>
    public IReadOnlyList<string> FreeBooks => [.. limits.FreeBooks.Order(StringComparer.Ordinal)];

    /// <summary>A catalog book may be added and downloaded with Premium, or by anyone when it is one of the free books; otherwise it is
    /// <c>PREMIUM_REQUIRED</c> (403).</summary>
    public async Task RequireCatalogBook(string person, string book, CancellationToken cancellation)
    {
        if (limits.FreeBooks.Contains(book) || await IsPremium(person, cancellation)) return;
        throw new CloudException("PREMIUM_REQUIRED", 403);
    }

    /// <summary>
    /// Counts a book archive of <paramref name="bytes"/> against the person's downloads of this UTC day, before its address is signed:
    /// sending it costs data transfer each time, with Premium too. A download is admitted while the day is under
    /// <see cref="BookLimits.DailyDownloadBytes"/>, so the last one may pass it; after that it is <c>DOWNLOAD_LIMIT_REACHED</c> (429).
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
                    [":ttl"] = N(now + 2 * 86400), [":bytes"] = N(Math.Max(0, bytes)), [":limit"] = N(limits.DailyDownloadBytes),
                },
            }, cancellation);
        }
        catch (ConditionalCheckFailedException) { throw new CloudException("DOWNLOAD_LIMIT_REACHED", 429); }
    }

    /// <summary>
    /// Keeps what a job counts for after its record is deleted (the person removed the book from the cloud, or the account): a job
    /// created today still counts against the jobs of the day, and audio aligned this month still counts against the Premium hours.
    /// Without it deleting would give both back. Each job is added once, whatever the number of calls, so a deletion that failed
    /// half-way can be repeated. The records, <c>id=alignmentday:{UTC day}:{person key}</c> (<c>created</c>) and
    /// <c>id=alignmentmonth:{yyyy-MM}:{person key}</c> (<c>seconds</c>), both with the set <c>jobs</c>, expire two days after their period.
    /// </summary>
    public async Task CarryAlignment(string person, BookJob job, CancellationToken cancellation)
    {
        var now = clock.GetUtcNow();
        var (day, month, next) = Periods(now);
        if (job.CreatedAt >= day * 86400) await Add(DayId(day, person), "created", 1, (day + 3) * 86400);
        if (job.CountedSeconds(month.ToUnixTimeSeconds()) is > 0 and var seconds)
            await Add(MonthId(month, person), "seconds", seconds, next.ToUnixTimeSeconds() + 2 * 86400);

        async Task Add(string id, string field, long amount, long expires)
        {
            try
            {
                await client.UpdateItemAsync(new UpdateItemRequest
                {
                    TableName = table, Key = Key(id), UpdateExpression = "SET delete_after = :ttl ADD #field :amount, jobs :job",
                    ConditionExpression = "attribute_not_exists(jobs) OR NOT contains(jobs, :id)",
                    ExpressionAttributeNames = new() { ["#field"] = field },
                    ExpressionAttributeValues = new()
                    {
                        [":ttl"] = N(expires), [":amount"] = N(amount), [":job"] = new AttributeValue { SS = [job.JobId] }, [":id"] = S(job.JobId),
                    },
                }, cancellation);
            }
            catch (ConditionalCheckFailedException) { }
        }
    }

    /// <summary>What <see cref="CarryAlignment"/> has kept for this UTC day and month.</summary>
    public async Task<AlignmentCarry> AlignmentCarry(string person, CancellationToken cancellation)
    {
        var (day, month, _) = Periods(clock.GetUtcNow());
        return new AlignmentCarry((int)await Number(DayId(day, person), "created"), await Number(MonthId(month, person), "seconds"));

        async Task<long> Number(string id, string field)
        {
            var result = await client.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key(id) }, cancellation);
            return result.Item is { } item && item.TryGetValue(field, out var value) &&
                long.TryParse(value.N, NumberStyles.Integer, CultureInfo.InvariantCulture, out var number) ? Math.Max(0, number) : 0;
        }
    }

    private static (long Day, DateTimeOffset Month, DateTimeOffset Next) Periods(DateTimeOffset now)
    {
        var month = new DateTimeOffset(now.Year, now.Month, 1, 0, 0, 0, TimeSpan.Zero);
        return (now.ToUnixTimeSeconds() / 86400, month, month.AddMonths(1));
    }

    private static string DayId(long day, string person) => $"alignmentday:{day}:{person}";
    private static string MonthId(DateTimeOffset month, string person) => $"alignmentmonth:{month.ToString("yyyy-MM", CultureInfo.InvariantCulture)}:{person}";
    private static DynamoItem Key(string id) => new() { ["id"] = S(id) };
    private static AttributeValue S(string value) => new() { S = value };
    private static AttributeValue N(long value) => new() { N = value.ToString(CultureInfo.InvariantCulture) };
}

/// <summary>What a signed-in account may do with catalog books and their import jobs in the book API.</summary>
internal sealed class CatalogBookAccess(AccountAccess account, BookAllowances allowances) : ICatalogImportAccess
{
    public bool IsOperator => account.IsOperator;

    /// <summary>A catalog book is added and its finished import downloaded by the operator, with Premium, or when it is a free book.</summary>
    public Task Require(string book, CancellationToken cancellation) =>
        account.IsOperator ? Task.CompletedTask : allowances.RequireCatalogBook(account.TrialKey, book, cancellation);
}
