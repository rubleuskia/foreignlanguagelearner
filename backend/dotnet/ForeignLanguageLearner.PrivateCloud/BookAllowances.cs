using System.Globalization;
using System.Text.Json.Serialization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>The catalog books a person may add without Premium, for life, and with Premium, per UTC month, and the bytes of book
/// archives a person may be given to download per UTC day.</summary>
internal sealed record BookLimits(int CatalogBooks, int PremiumBooksPerMonth, long DailyDownloadBytes);

/// <summary>On what grounds a catalog book was added.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<CatalogBookGrounds>))]
internal enum CatalogBookGrounds
{
    /// <summary>It took one of the free places.</summary>
    [JsonStringEnumMemberName("place")] Place,
    /// <summary>A short work, which takes no place.</summary>
    [JsonStringEnumMemberName("short")] Short,
    /// <summary>One of the month's books with Premium.</summary>
    [JsonStringEnumMemberName("premium")] Premium,
}

/// <summary>One added catalog book in the person's record, attribute <c>b#{book id}</c>.</summary>
internal sealed record CatalogBookEntry(
    [property: JsonPropertyName("added_at")] long AddedAt,
    [property: JsonPropertyName("by")] CatalogBookGrounds By);

/// <summary>A catalog book added just now; <see cref="Used"/> counts the places taken with it (zero for a short work).</summary>
internal sealed record CatalogClaim(CatalogBookGrounds By, int Used);

/// <summary>The catalog books of one person: every added one in a stable order, how many of them take a place, and how many were added
/// with Premium this UTC month.</summary>
internal sealed record CatalogLibrary(IReadOnlyList<string> Added, int Places, int ThisMonth);

/// <summary>Alignments of one person whose job records are gone: jobs created this UTC day and audio seconds finished this UTC month.</summary>
internal sealed record AlignmentCarry(int CreatedToday, long MonthSeconds);

/// <summary>
/// What a person may do with books, in the account table. Everyone chooses <see cref="BookLimits.CatalogBooks"/> books of the whole
/// catalog for good; Premium adds up to <see cref="BookLimits.PremiumBooksPerMonth"/> new ones a month, which stay when it ends. Short
/// works take no place. Own books need Premium. Records are keyed by the person (<see cref="AccountAccess.TrialKey"/>), not the account,
/// so recreating the account changes nothing. The daily download counter and the alignments carried over from deleted jobs live here too.
/// <para>The catalog books are one record without a TTL, <c>id=books:catalog:{person key}</c>: the set <c>book_ids</c> of the books that
/// take a place, the sets <c>m#{yyyy-MM}</c> of those added with Premium in a month, and a <see cref="CatalogBookEntry"/>
/// <c>b#{book id}</c> for every added book. One conditional write changes them together, so parallel requests cannot pass a limit. It is
/// a history of additions: the server does not know what is deleted on a device.</para>
/// </summary>
internal sealed class BookAllowances(IAmazonDynamoDB client, string table, BookLimits limits, TimeProvider clock)
{
    public PremiumEntitlements Premium { get; } = new(client, table, clock);

    public async Task<bool> IsPremium(string person, CancellationToken cancellation) => await Premium.ActiveUntil(person, cancellation) is not null;

    public BookLimits Limits => limits;

    /// <summary>
    /// Adds a catalog book to the person for good; <c>null</c> when it was added before, whatever the limits are now. Without a place
    /// left it is <c>CATALOG_BOOK_LIMIT</c> (403), and with Premium, when the books of the month are taken, <c>CATALOG_MONTH_LIMIT</c> (403).
    /// </summary>
    public async Task<CatalogClaim?> Claim(string person, string book, bool takesPlace, CancellationToken cancellation)
    {
        if (!takesPlace) return await Record(person, book, CatalogBookGrounds.Short, cancellation) ? new CatalogClaim(CatalogBookGrounds.Short, 0) : null;
        var premium = await IsPremium(person, cancellation);
        var by = premium ? CatalogBookGrounds.Premium : CatalogBookGrounds.Place;
        var month = MonthBooks(clock.GetUtcNow());
        var counted = premium ? "#month" : PlacesField;
        var names = new Dictionary<string, string> { ["#entry"] = EntryField(book) };
        if (premium) names["#month"] = month;
        try
        {
            var response = await client.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = Key(CatalogId(person)),
                UpdateExpression = $"SET #entry = :entry ADD {PlacesField} :books{(premium ? ", #month :books" : "")}",
                ConditionExpression = $"attribute_not_exists(#entry) AND (attribute_not_exists({PlacesField}) OR NOT contains({PlacesField}, :book)) " +
                    $"AND (attribute_not_exists({counted}) OR size({counted}) < :limit)",
                ExpressionAttributeNames = names,
                ExpressionAttributeValues = new()
                {
                    [":entry"] = Entry(by), [":books"] = new AttributeValue { SS = [book] }, [":book"] = S(book),
                    [":limit"] = N(premium ? limits.PremiumBooksPerMonth : limits.CatalogBooks),
                },
                ReturnValues = ReturnValue.UPDATED_NEW, ReturnValuesOnConditionCheckFailure = ReturnValuesOnConditionCheckFailure.ALL_OLD,
            }, cancellation);
            return new CatalogClaim(by, response.Attributes[PlacesField].SS.Count);
        }
        catch (ConditionalCheckFailedException refusal)
        {
            if (!Library(refusal.Item, month).Added.Contains(book)) throw new CloudException(premium ? "CATALOG_MONTH_LIMIT" : "CATALOG_BOOK_LIMIT", 403);
            // A recreated account has the place of an earlier book but no longer its entry.
            await Record(person, book, by, cancellation);
            return null;
        }
    }

    /// <summary>
    /// A catalog book is downloaded only by who has added it; otherwise it is <c>CATALOG_BOOK_LIMIT</c> (403). That includes Premium: the
    /// ids of the shared import jobs can be computed from the public catalog, so a download without adding would pass the month's limit.
    /// </summary>
    public async Task RequireDownload(string person, string book, CancellationToken cancellation)
    {
        if (!(await CatalogLibrary(person, cancellation)).Added.Contains(book)) throw new CloudException("CATALOG_BOOK_LIMIT", 403);
    }

    public async Task<CatalogLibrary> CatalogLibrary(string person, CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key(CatalogId(person)) }, cancellation);
        return Library(result.Item, MonthBooks(clock.GetUtcNow()));
    }

    /// <summary>
    /// Deletes when and why the person added each book, together with the account. The places and the books of the month stay, or a
    /// recreated account would get them back. Repeating it is harmless.
    /// </summary>
    public async Task ForgetCatalogEntries(string person, CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key(CatalogId(person)) }, cancellation);
        // An update expression is limited to 4 KB.
        foreach (var fields in (result.Item ?? []).Keys.Where(IsEntry).Chunk(100))
            await client.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = Key(CatalogId(person)),
                UpdateExpression = "REMOVE " + string.Join(", ", fields.Select((_, index) => $"#f{index}")),
                ExpressionAttributeNames = fields.Select((field, index) => (field, index)).ToDictionary(item => $"#f{item.index}", item => item.field),
            }, cancellation);
    }

    /// <summary>Writes the entry of a book without counting it; whether the book is new to the person.</summary>
    private async Task<bool> Record(string person, string book, CatalogBookGrounds by, CancellationToken cancellation)
    {
        var response = await client.UpdateItemAsync(new UpdateItemRequest
        {
            TableName = table, Key = Key(CatalogId(person)), UpdateExpression = "SET #entry = if_not_exists(#entry, :entry)",
            ExpressionAttributeNames = new() { ["#entry"] = EntryField(book) }, ExpressionAttributeValues = new() { [":entry"] = Entry(by) },
            ReturnValues = ReturnValue.ALL_OLD,
        }, cancellation);
        return !Library(response.Attributes, MonthBooks(clock.GetUtcNow())).Added.Contains(book);
    }

    private static CatalogLibrary Library(DynamoItem? item, string month)
    {
        var places = item?.GetValueOrDefault(PlacesField)?.SS ?? [];
        var entries = (item ?? []).Keys.Where(IsEntry).Select(field => field[EntryPrefix.Length..]);
        return new CatalogLibrary([.. places.Union(entries, StringComparer.Ordinal).Order(StringComparer.Ordinal)], places.Count,
            item?.GetValueOrDefault(month)?.SS?.Count ?? 0);
    }

    /// <summary>Unix seconds when the Premium books of this UTC month start again.</summary>
    public long NextMonth => Periods(clock.GetUtcNow()).Next.ToUnixTimeSeconds();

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

    private const string PlacesField = "book_ids";
    private const string EntryPrefix = "b#";
    private static bool IsEntry(string field) => field.StartsWith(EntryPrefix, StringComparison.Ordinal);
    private static string EntryField(string book) => EntryPrefix + book;
    private static string MonthBooks(DateTimeOffset now) => $"m#{now.ToString("yyyy-MM", CultureInfo.InvariantCulture)}";
    private static string CatalogId(string person) => $"books:catalog:{person}";
    private AttributeValue Entry(CatalogBookGrounds by) =>
        CloudDynamo.Value(new CatalogBookEntry(clock.GetUtcNow().ToUnixTimeSeconds(), by), PrivateCloudJson.Storage);
    private static string DayId(long day, string person) => $"alignmentday:{day}:{person}";
    private static string MonthId(DateTimeOffset month, string person) => $"alignmentmonth:{month.ToString("yyyy-MM", CultureInfo.InvariantCulture)}:{person}";
    private static DynamoItem Key(string id) => new() { ["id"] = S(id) };
    private static AttributeValue S(string value) => new() { S = value };
    private static AttributeValue N(long value) => new() { N = value.ToString(CultureInfo.InvariantCulture) };
}

/// <summary>What a signed-in account may do with catalog books and their import jobs in the book API. It counts what happens with the
/// limits in the log, without the person or the book.</summary>
internal sealed class CatalogBookAccess(AccountAccess account, BookAllowances allowances, IReadOnlyCollection<string> popular, Action<string> log)
    : ICatalogImportAccess
{
    public bool IsOperator => account.IsOperator;

    /// <summary>The operator takes any book without a record of it.</summary>
    public async Task Claim(string book, bool takesPlace, CancellationToken cancellation)
    {
        if (account.IsOperator) return;
        CatalogClaim? claim;
        try { claim = await allowances.Claim(account.TrialKey, book, takesPlace, cancellation); }
        catch (CloudException refusal) when (refusal.Code is "CATALOG_BOOK_LIMIT" or "CATALOG_MONTH_LIMIT")
        {
            Log(refusal.Code == "CATALOG_BOOK_LIMIT" ? new CatalogLimitLog("catalog_limit_reached", allowances.Limits.CatalogBooks)
                : new CatalogLimitLog("catalog_month_limit_reached", allowances.Limits.PremiumBooksPerMonth));
            throw;
        }
        if (claim is null) return;
        Log(new CatalogBookAddedLog(claim.By));
        if (claim.By == CatalogBookGrounds.Place)
            Log(new CatalogPlaceTakenLog(claim.Used, allowances.Limits.CatalogBooks, popular.Contains(book), claim.Used >= allowances.Limits.CatalogBooks));
    }

    public Task RequireDownload(string book, CancellationToken cancellation) =>
        account.IsOperator ? Task.CompletedTask : allowances.RequireDownload(account.TrialKey, book, cancellation);

    private void Log<T>(T line) => log(PrivateCloudJson.Serialize(line));
}
