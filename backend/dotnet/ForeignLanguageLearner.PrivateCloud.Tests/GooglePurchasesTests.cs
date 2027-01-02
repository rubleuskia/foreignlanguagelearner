using System.Text.Json;
using Amazon;
using Amazon.Runtime;
using Amazon.SecretsManager;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.GooglePlay.Tests;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

/// <summary>Free and paid use of an Android buyer from the first book to a refund, against DynamoDB and a stub of Google.</summary>
public sealed class GooglePurchasesTests
{
    private const string Anna = "anna";
    private const string Jan = "jan";

    private sealed class Shop(LocalDynamo local, string table) : IDisposable
    {
        public FakeGooglePlay Google { get; } = new();
        public BookAllowances Allowances => new(local.Client, table, new BookLimits(1, 15, 1000), Google.Clock);
        public PremiumEntitlements Premium => Allowances.Premium;
        private GooglePurchases Purchases => new(Google.Gateway, Premium, Google.Clock);

        public string Buy(string person, string token = "t1", int hours = 2, string? replaces = null) =>
            Google.Buy(token, PurchaseAccount.Token(person), TimeSpan.FromHours(hours), replaces: replaces);
        public Task<bool> Sync(string person, string token) => Purchases.Sync(person, token, default);
        public Task Notify(string token = "t1", string kind = "subscriptionNotification") =>
            Purchases.Notify(Google.Authorization(), Google.Notification(token, kind), default);
        public Task Forge(string token) => Purchases.Notify("Bearer a.b.c", Google.Notification(token), default);
        public Task<bool> IsPremium(string person) => Allowances.IsPremium(person, default);
        public Task Open(string person, string book) => Allowances.Claim(person, book, true, default);
        public long In(int hours) => Google.Clock.GetUtcNow().AddHours(hours).ToUnixTimeSeconds();
        public void Dispose() => Google.Dispose();
    }

    private static async Task<Shop> Open(LocalDynamo local) => new(local, await local.Create("account", "id"));

    private static async Task Refused(string code, int status, Func<Task> action)
    {
        var error = await Assert.ThrowsAnyAsync<CloudException>(action);
        Assert.Equal((code, status), (error.Code, error.Status));
    }

    [LocalDynamoFact]
    public async Task BuyingLiftsTheFreeLimitsUntilTheSubscriptionEnds()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        // Without Premium a person adds the books of the free places.
        await shop.Open(Anna, "1");
        await Refused("CATALOG_BOOK_LIMIT", 403, () => shop.Open(Anna, "4"));

        Assert.True(await shop.Sync(Anna, shop.Buy(Anna)));
        Assert.Equal(shop.In(2), await shop.Premium.ActiveUntil(Anna, default));
        foreach (var book in new[] { "4", "5", "6", "7" }) await shop.Open(Anna, book);
        Assert.False(await shop.IsPremium(Jan));
        // Google refunds a purchase that stays unacknowledged; later reports do not repeat it.
        Assert.False(await shop.Sync(Anna, "t1"));
        Assert.Equal([("t1", null)], shop.Google.Acknowledged);

        // A renewal arrives as a notification, without the app.
        shop.Google.Renew("t1", TimeSpan.FromHours(5));
        await shop.Notify();
        shop.Google.Clock.Advance(TimeSpan.FromHours(3));
        await shop.Open(Anna, "8");

        // Without a renewal Premium ends by itself; the books added with it stay.
        shop.Google.Clock.Advance(TimeSpan.FromHours(3));
        Assert.False(await shop.IsPremium(Anna));
        await Refused("CATALOG_BOOK_LIMIT", 403, () => shop.Open(Anna, "9"));
        foreach (var book in new[] { "1", "4", "8" }) await shop.Allowances.RequireDownload(Anna, book, default);

        // Buying again after the end is a new purchase.
        await shop.Sync(Anna, shop.Buy(Anna, "t2"));
        await shop.Open(Anna, "9");
    }

    [LocalDynamoFact]
    public async Task RevocationAndHoldEndPremiumAtOnceAndGraceKeepsIt()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        await shop.Sync(Anna, shop.Buy(Anna, hours: 1));
        shop.Google.Set("t1", "IN_GRACE_PERIOD", TimeSpan.FromHours(4));
        await shop.Notify();
        shop.Google.Clock.Advance(TimeSpan.FromHours(2));
        Assert.True(await shop.IsPremium(Anna));

        shop.Google.Set("t1", "ON_HOLD");
        await shop.Notify();
        Assert.False(await shop.IsPremium(Anna));

        shop.Google.Renew("t1", TimeSpan.FromHours(5));
        await shop.Notify();
        Assert.True(await shop.IsPremium(Anna));

        // Turning renewal off keeps the paid time.
        shop.Google.Set("t1", "CANCELED");
        await shop.Notify();
        Assert.True(await shop.IsPremium(Anna));

        shop.Google.Set("t1", "EXPIRED");
        await shop.Notify(kind: "voidedPurchaseNotification");
        Assert.False(await shop.IsPremium(Anna));
        // The device still knows the purchase; replaying it asks Google again and gives nothing.
        await shop.Sync(Anna, "t1");
        Assert.False(await shop.IsPremium(Anna));
    }

    [LocalDynamoFact]
    public async Task APurchaseServesOnlyTheAccountThatBoughtIt()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        var token = shop.Buy(Anna);
        await Refused("PURCHASE_ACCOUNT_CONFLICT", 409, () => shop.Sync(Jan, token));
        Assert.Empty(shop.Google.Acknowledged);
        Assert.True(await shop.Sync(Anna, token));
        await Refused("PURCHASE_ACCOUNT_CONFLICT", 409, () => shop.Sync(Jan, token));
        Assert.Equal((true, false), (await shop.IsPremium(Anna), await shop.IsPremium(Jan)));
    }

    [LocalDynamoFact]
    public async Task AReplacedPurchaseGivesNothingMore()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        await shop.Sync(Anna, shop.Buy(Anna, "monthly", hours: 9));

        // Not paid yet: the earlier plan stays in force, and there is nothing to acknowledge.
        shop.Buy(Anna, "yearly", hours: 3, replaces: "monthly");
        shop.Google.Set("yearly", "PENDING");
        await shop.Sync(Anna, "yearly");
        Assert.Equal(shop.In(9), await shop.Premium.ActiveUntil(Anna, default));
        Assert.Equal([("monthly", null)], shop.Google.Acknowledged);

        shop.Google.Set("yearly", "ACTIVE");
        await shop.Notify("yearly");
        Assert.Equal(shop.In(3), await shop.Premium.ActiveUntil(Anna, default));
        Assert.Equal([("monthly", null), ("yearly", null)], shop.Google.Acknowledged);
        // Changing the plan is not a new subscription.
        Assert.False(await shop.Sync(Anna, "yearly"));
        shop.Buy(Anna, "weekly", hours: 3, replaces: "yearly");
        Assert.False(await shop.Sync(Anna, "weekly"));
        // Neither a late notification nor the app brings the old purchase back.
        await shop.Notify("monthly");
        await shop.Sync(Anna, "monthly");
        Assert.Equal(shop.In(3), await shop.Premium.ActiveUntil(Anna, default));
    }

    [LocalDynamoFact]
    public async Task BuyingAgainInGooglePlayKeepsTheAccount()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        shop.Google.BuyOutsideApp("t2", PurchaseAccount.Token(Anna), TimeSpan.FromHours(2));
        await Refused("PURCHASE_ACCOUNT_CONFLICT", 409, () => shop.Sync(Jan, "t2"));
        await shop.Sync(Anna, "t2");
        Assert.Equal([("t2", PurchaseAccount.Token(Anna).ToString("D"))], shop.Google.Acknowledged);
        await shop.Notify("t2");
        Assert.True(await shop.IsPremium(Anna));
    }

    [LocalDynamoFact]
    public async Task PurchasesOfBothStoresCountApart()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        await shop.Premium.Apply(Anna, new PremiumPeriod { Source = EntitlementSource.Apple, Id = "Sandbox:1", ExpiresAt = shop.In(3), VerifiedAtMs = 1 }, default);
        await shop.Sync(Anna, shop.Buy(Anna, hours: 6));
        Assert.Equal(shop.In(6), await shop.Premium.ActiveUntil(Anna, default));
        shop.Google.Set("t1", "EXPIRED");
        await shop.Notify();
        Assert.Equal(shop.In(3), await shop.Premium.ActiveUntil(Anna, default));
    }

    [LocalDynamoFact]
    public async Task NothingIsGrantedWithoutGoogle()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        var token = shop.Buy(Anna);
        shop.Google.Down = true;
        await Refused("GOOGLE_STATUS_UNAVAILABLE", 503, () => shop.Sync(Anna, token));
        Assert.False(await shop.IsPremium(Anna));
        shop.Google.Down = false;
        await Refused("INVALID_GOOGLE_PURCHASE", 400, () => shop.Sync(Anna, "made-up"));

        // Whose purchase it is only the signed-in app can tell, so an early notification asks Google nothing.
        await Refused("INVALID_GOOGLE_NOTIFICATION", 401, () => shop.Forge(token));
        var asked = shop.Google.StatusRequests;
        await shop.Notify();
        Assert.Equal(asked, shop.Google.StatusRequests);
        Assert.False(await shop.IsPremium(Anna));

        // A failed acknowledgement is reported, so that the app repeats it; the buyer has Premium already.
        shop.Google.AcknowledgementsDown = true;
        await Refused("GOOGLE_STATUS_UNAVAILABLE", 503, () => shop.Sync(Anna, token));
        Assert.True(await shop.IsPremium(Anna));
        shop.Google.AcknowledgementsDown = false;
        await shop.Notify();
        Assert.Equal([(token, null)], shop.Google.Acknowledged);

        // While Google is unavailable a notification fails, so that Pub/Sub repeats it, and Premium stays.
        shop.Google.Down = true;
        await Refused("GOOGLE_STATUS_UNAVAILABLE", 503, () => shop.Notify());
        Assert.True(await shop.IsPremium(Anna));
        // A purchase Google forgot after its end is not worth repeating.
        shop.Google.Down = false;
        shop.Google.Forget(token);
        await shop.Notify();
    }

    [Fact]
    public async Task WithoutGoogleSettingsNothingIsOnSale()
    {
        Assert.Null(PremiumSales.GooglePlayOffer(Anna));
        using var secrets = new AmazonSecretsManagerClient(new AnonymousAWSCredentials(), RegionEndpoint.EUNorth1);
        await Refused("PURCHASES_UNAVAILABLE", 503, () => PremiumSales.OpenGooglePlay(secrets, default));
    }

    [Fact]
    public void EachStoreHasItsOwnOffer()
    {
        var limits = new PlanLimits
        {
            CatalogBooks = 3, PremiumBooksPerMonth = 15, ShortWorkMinutes = 10, TrialRequests = 100, PremiumRequests = 5000, QuestionsPerDay = 30, PageSentencesPerRequest = 3, PreciseTranslationRequests = 30, AlignmentHours = 20, AlignmentsPerDay = 10,
            StorageGigabytes = 10, DownloadGigabytesPerDay = 5,
        };
        var allowance = JsonSerializer.SerializeToElement(new LibraryAllowance
        {
            Premium = false, CatalogBooks = new CatalogBookStatus(3, 4), AddedCatalogBooks = ["lalka"], CatalogMonth = null, ModelRequests = null!, Limits = limits,
            GooglePurchases = new GooglePurchaseOffer { AccountId = PurchaseAccount.Token(Anna), Products = ["premium"] },
        });
        Assert.False(allowance.TryGetProperty("purchases", out _));
        Assert.Equal(PurchaseAccount.Token(Anna).ToString("D"), allowance.Child("google_purchases").Text("account_id"));
        // Books added with Premium may pass the free places; a month is counted only with Premium.
        Assert.Equal("""{"limit":3,"used":4,"remaining":0}""", allowance.GetProperty("catalog_books").GetRawText());
        Assert.Equal("""["lalka"]""", allowance.GetProperty("added_catalog_books").GetRawText());
        Assert.Equal(JsonValueKind.Null, allowance.GetProperty("catalog_month").ValueKind);
        Assert.Equal("""{"limit":15,"used":1,"remaining":14,"resets_at":1801440000}""",
            PrivateCloudJson.Serialize(new CatalogBookStatus(15, 1) { ResetsAt = 1801440000 }));
        // The numbers of both plans come with every answer.
        Assert.Equal("""{"catalog_books":3,"premium_books_per_month":15,"short_work_minutes":10,"trial_requests":100,"premium_requests":5000,"questions_per_day":30,"page_sentences_per_request":3,"precise_translation_requests":30,"alignment_hours":20,"alignments_per_day":10,"storage_gigabytes":10,"download_gigabytes_per_day":5}""",
            allowance.GetProperty("limits").GetRawText());
    }
}
