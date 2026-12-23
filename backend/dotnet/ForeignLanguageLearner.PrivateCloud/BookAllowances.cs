using System.Globalization;
using System.Text.Json.Serialization;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>The two free lifetime book limits: books taken from the catalog and books the learner brings.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<BookShelf>))]
internal enum BookShelf
{
    [JsonStringEnumMemberName("catalog")] Catalog,
    [JsonStringEnumMemberName("personal")] Personal,
}

/// <summary>Free places used by one person on one shelf, <c>id=books:{shelf}:{person key}</c>.</summary>
internal sealed record BookSlots
{
    /// <summary>Every book that ever took a place. Deleting a book in the app does not remove it. Absent when no place is taken.</summary>
    [JsonPropertyName("book_ids")] public IReadOnlyList<string>? BookIds { get; init; }
}

/// <summary>Free lifetime limits of both shelves.</summary>
internal sealed record BookLimits(int Catalog, int Personal)
{
    public int Of(BookShelf shelf) => shelf == BookShelf.Catalog ? Catalog : Personal;
}

/// <summary>
/// Free lifetime book places in the account table. Records are keyed by the person
/// (<see cref="AccountAccess.TrialKey"/>), not the account, and have no TTL, so neither deleting a book nor recreating the account
/// gives a place back. Books added with Premium take no free place.
/// </summary>
internal sealed class BookAllowances(IAmazonDynamoDB client, string table, BookLimits limits, TimeProvider clock)
{
    public PremiumEntitlements Premium { get; } = new(client, table, clock);

    public async Task<bool> IsPremium(string person, CancellationToken cancellation) => await Premium.ActiveUntil(person, cancellation) is not null;

    public async Task<AllowanceStatus> Status(string person, BookShelf shelf, CancellationToken cancellation)
    {
        var used = (await Read<BookSlots>(SlotsId(person, shelf), cancellation))?.BookIds?.Count ?? 0;
        return new AllowanceStatus(limits.Of(shelf), used, Math.Max(0, limits.Of(shelf) - used));
    }

    public async Task<bool> Holds(string person, BookShelf shelf, string book, CancellationToken cancellation) =>
        (await Read<BookSlots>(SlotsId(person, shelf), cancellation))?.BookIds?.Contains(book, StringComparer.Ordinal) == true;

    /// <summary>Takes a free place for a book. A book that already holds one keeps it, so retries are free; Premium takes none.
    /// Without a place left it is <c>CATALOG_BOOK_LIMIT</c> or <c>PERSONAL_BOOK_LIMIT</c> (403).</summary>
    public async Task Claim(string person, BookShelf shelf, string book, CancellationToken cancellation)
    {
        if (await IsPremium(person, cancellation)) return;
        try
        {
            await client.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = Key(SlotsId(person, shelf)), UpdateExpression = "ADD book_ids :books",
                ConditionExpression = "attribute_not_exists(book_ids) OR size(book_ids) < :limit OR contains(book_ids, :book)",
                ExpressionAttributeValues = new()
                {
                    [":books"] = new AttributeValue { SS = [book] }, [":book"] = S(book),
                    [":limit"] = new AttributeValue { N = limits.Of(shelf).ToString(CultureInfo.InvariantCulture) },
                },
            }, cancellation);
        }
        catch (ConditionalCheckFailedException) { throw LimitReached(shelf); }
    }

    /// <summary>Gives back the places of books the service failed to deliver. Never called for a book the learner deleted.</summary>
    public async Task Release(string person, BookShelf shelf, IReadOnlyCollection<string> books, CancellationToken cancellation)
    {
        var held = (await Read<BookSlots>(SlotsId(person, shelf), cancellation))?.BookIds?.Intersect(books, StringComparer.Ordinal).ToList();
        if (held is not { Count: > 0 }) return;
        await client.UpdateItemAsync(new UpdateItemRequest
        {
            TableName = table, Key = Key(SlotsId(person, shelf)), UpdateExpression = "DELETE book_ids :books",
            ExpressionAttributeValues = new() { [":books"] = new AttributeValue { SS = held } },
        }, cancellation);
    }

    public static CloudException LimitReached(BookShelf shelf) =>
        new(shelf == BookShelf.Catalog ? "CATALOG_BOOK_LIMIT" : "PERSONAL_BOOK_LIMIT", 403);

    private async Task<T?> Read<T>(string id, CancellationToken cancellation) where T : class
    {
        var result = await client.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key(id) }, cancellation);
        return result.Item is { Count: > 0 } item ? CloudDynamo.Item<T>(item, PrivateCloudJson.Storage) : null;
    }

    private static string SlotsId(string person, BookShelf shelf) => $"books:{PrivateCloudJson.Name(shelf)}:{person}";
    private static DynamoItem Key(string id) => new() { ["id"] = S(id) };
    private static AttributeValue S(string value) => new() { S = value };
}

/// <summary>What a signed-in account may do with catalog books and their import jobs in the book API.</summary>
internal sealed class CatalogBookAccess(AccountAccess account, BookAllowances allowances) : ICatalogImportAccess
{
    public bool IsOperator => account.IsOperator;

    public Task Claim(string book, CancellationToken cancellation) =>
        account.IsOperator ? Task.CompletedTask : allowances.Claim(account.TrialKey, BookShelf.Catalog, book, cancellation);

    /// <summary>A finished import is downloadable by the operator, with Premium, or when the book holds a free place.</summary>
    public async Task RequireDownload(string book, CancellationToken cancellation)
    {
        if (account.IsOperator || await allowances.IsPremium(account.TrialKey, cancellation) ||
            await allowances.Holds(account.TrialKey, BookShelf.Catalog, book, cancellation)) return;
        throw BookAllowances.LimitReached(BookShelf.Catalog);
    }
}
