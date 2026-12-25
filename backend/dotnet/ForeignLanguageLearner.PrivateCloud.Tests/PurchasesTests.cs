using Amazon;
using Amazon.Runtime;
using Amazon.SecretsManager;
using ForeignLanguageLearner.AppStore;
using ForeignLanguageLearner.AppStore.Tests;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

/// <summary>Free and paid use from the first book to a refund, against DynamoDB and a stub of the App Store.</summary>
public sealed class PurchasesTests
{
    private const string Anna = "anna";
    private const string Jan = "jan";

    private sealed class Shop(LocalDynamo local, string table) : IDisposable
    {
        public FakeAppStore Store { get; } = new();
        public BookAllowances Allowances => new(local.Client, table, new BookLimits(3, 3, 1000), Store.Apple.Clock);
        public PremiumEntitlements Premium => Allowances.Premium;
        public Purchases Purchases => new(Store.Gateway, Premium, Store.Apple.Clock);

        public string Buy(string person, string id = "100", int hours = 2, string product = FakeAppStore.Monthly) =>
            Store.Buy(id, PurchaseAccount.Token(person), product, TimeSpan.FromHours(hours));
        public Task Sync(string person, string signed) => Purchases.Sync(person, signed, default);
        public Task Notify(string type, string id = "100") => Purchases.Notify(Store.Notification(type, id), default);
        public Task<bool> IsPremium(string person) => Allowances.IsPremium(person, default);
        public Task Open(string person, BookShelf shelf, string book) => Allowances.Claim(person, shelf, book, default);
        public long In(int hours) => Store.Apple.Clock.GetUtcNow().AddHours(hours).ToUnixTimeSeconds();
        public void Dispose() => Store.Dispose();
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
        foreach (var (shelf, code) in new[] { (BookShelf.Catalog, "CATALOG_BOOK_LIMIT"), (BookShelf.Personal, "PERSONAL_BOOK_LIMIT") })
        {
            foreach (var book in new[] { "1", "2", "3" }) await shop.Open(Anna, shelf, book);
            await Refused(code, 403, () => shop.Open(Anna, shelf, "4"));
        }

        await shop.Sync(Anna, shop.Buy(Anna));
        Assert.Equal(shop.In(2), await shop.Premium.ActiveUntil(Anna, default));
        foreach (var shelf in new[] { BookShelf.Catalog, BookShelf.Personal })
            foreach (var book in new[] { "4", "5", "6", "7" }) await shop.Open(Anna, shelf, book);
        Assert.False(await shop.IsPremium(Jan));

        // A renewal arrives as a notification, without the app.
        shop.Store.Renew("100", TimeSpan.FromHours(5));
        await shop.Notify("DID_RENEW");
        shop.Store.Apple.Clock.Advance(TimeSpan.FromHours(3));
        await shop.Open(Anna, BookShelf.Catalog, "8");

        // Without a renewal Premium ends by itself; the free books stay.
        shop.Store.Apple.Clock.Advance(TimeSpan.FromHours(3));
        Assert.False(await shop.IsPremium(Anna));
        await Refused("CATALOG_BOOK_LIMIT", 403, () => shop.Open(Anna, BookShelf.Catalog, "9"));
        await shop.Open(Anna, BookShelf.Catalog, "1");

        // Subscribing again continues the same chain.
        shop.Store.Renew("100", TimeSpan.FromHours(1));
        await shop.Sync(Anna, shop.Store.Signed("100"));
        await shop.Open(Anna, BookShelf.Catalog, "9");
    }

    [LocalDynamoFact]
    public async Task RefundEndsPremiumAtOnceAndGraceKeepsIt()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        await shop.Sync(Anna, shop.Buy(Anna, hours: 1));
        shop.Store.Grace("100", TimeSpan.FromHours(4));
        await shop.Notify("DID_FAIL_TO_RENEW");
        shop.Store.Apple.Clock.Advance(TimeSpan.FromHours(2));
        Assert.True(await shop.IsPremium(Anna));

        shop.Store.RetryBilling("100");
        await shop.Notify("GRACE_PERIOD_EXPIRED");
        Assert.False(await shop.IsPremium(Anna));

        shop.Store.Renew("100", TimeSpan.FromHours(5));
        await shop.Notify("DID_RENEW");
        Assert.True(await shop.IsPremium(Anna));
        shop.Store.Refund("100");
        await shop.Notify("REFUND");
        Assert.False(await shop.IsPremium(Anna));
        // The signed purchase stays valid on the device; replaying it asks the App Store again and gives nothing.
        await shop.Sync(Anna, shop.Store.Signed("100"));
        Assert.False(await shop.IsPremium(Anna));
    }

    [LocalDynamoFact]
    public async Task ASubscriptionServesOnlyTheAccountThatBoughtItLast()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        var signed = shop.Buy(Anna);
        await Refused("PURCHASE_ACCOUNT_CONFLICT", 409, () => shop.Sync(Jan, signed));
        Assert.False(await shop.IsPremium(Jan));
        await shop.Sync(Anna, signed);

        // The same Apple ID subscribes again from Jan's account.
        shop.Store.Transaction("100")["appAccountToken"] = PurchaseAccount.Token(Jan).ToString();
        await Refused("PURCHASE_ACCOUNT_CONFLICT", 409, () => shop.Sync(Anna, signed));
        await shop.Sync(Jan, shop.Store.Signed("100"));
        Assert.Equal((false, true), (await shop.IsPremium(Anna), await shop.IsPremium(Jan)));

        // When the notification comes first, Anna only loses it; Jan's app reports the purchase itself.
        shop.Store.Transaction("100")["appAccountToken"] = PurchaseAccount.Token(Anna).ToString();
        await shop.Notify("SUBSCRIBED");
        Assert.Equal((false, false), (await shop.IsPremium(Anna), await shop.IsPremium(Jan)));
    }

    [LocalDynamoFact]
    public async Task PeriodsOfDifferentSourcesDoNotEndEachOther()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        await shop.Premium.Apply(Anna, new PremiumPeriod { Source = EntitlementSource.Grant, Id = "gift", ExpiresAt = shop.In(3), VerifiedAtMs = 1 }, default);
        await shop.Sync(Anna, shop.Buy(Anna, "100"));
        await shop.Sync(Anna, shop.Buy(Anna, "200", hours: 6, product: FakeAppStore.Yearly));
        Assert.Equal(shop.In(6), await shop.Premium.ActiveUntil(Anna, default));
        shop.Store.Refund("200");
        await shop.Notify("REFUND", "200");
        Assert.Equal(shop.In(3), await shop.Premium.ActiveUntil(Anna, default));
    }

    [LocalDynamoFact]
    public async Task AnOlderAnswerNeverReplacesANewerOne()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        PremiumPeriod Period(int hours, long verified) => new() { Source = EntitlementSource.Apple, Id = "s", ExpiresAt = shop.In(hours), VerifiedAtMs = verified };
        await shop.Premium.Apply(Anna, Period(-1, 200), default);
        await shop.Premium.Apply(Anna, Period(5, 100), default);
        Assert.False(await shop.IsPremium(Anna));
        // Simultaneous reports are all recorded.
        await Task.WhenAll(Enumerable.Range(1, 4).Select(index => shop.Premium.Apply(Anna, Period(index, 300) with { Id = $"s{index}" }, default)));
        Assert.Equal(shop.In(4), await shop.Premium.ActiveUntil(Anna, default));
    }

    [LocalDynamoFact]
    public async Task NothingIsGrantedWithoutTheAppStore()
    {
        await using var local = new LocalDynamo();
        using var shop = await Open(local);
        var signed = shop.Buy(Anna);
        shop.Store.Down = true;
        await Refused("APPLE_STATUS_UNAVAILABLE", 503, () => shop.Sync(Anna, signed));
        Assert.False(await shop.IsPremium(Anna));
        shop.Store.Down = false;
        await Refused("INVALID_APPLE_SIGNATURE", 400, () => shop.Sync(Anna, signed[..^8] + "AAAAAAAA"));

        // Whose subscription it is only the signed-in app can tell, so an early notification asks Apple nothing.
        var asked = shop.Store.StatusRequests;
        await shop.Notify("SUBSCRIBED");
        Assert.Equal(asked, shop.Store.StatusRequests);
        Assert.False(await shop.IsPremium(Anna));
        await shop.Sync(Anna, signed);
        Assert.True(await shop.IsPremium(Anna));
        // While Apple is unavailable a notification fails, so that Apple repeats it, and Premium stays.
        shop.Store.Down = true;
        await Refused("APPLE_STATUS_UNAVAILABLE", 503, () => shop.Notify("DID_RENEW"));
        Assert.True(await shop.IsPremium(Anna));
    }

    [Fact]
    public void AccountTokenIsAStableUuidOfThePerson()
    {
        Assert.Equal(PurchaseAccount.Token(Anna), PurchaseAccount.Token(Anna));
        Assert.NotEqual(PurchaseAccount.Token(Anna), PurchaseAccount.Token(Jan));
        Assert.Equal((8, 0x8), (PurchaseAccount.Token(Anna).Version, PurchaseAccount.Token(Anna).Variant & 0xC));
    }

    [Fact]
    public async Task WithoutAppleSettingsNothingIsOnSale()
    {
        Assert.Null(PremiumSales.AppStoreOffer(Anna));
        using var secrets = new AmazonSecretsManagerClient(new AnonymousAWSCredentials(), RegionEndpoint.EUNorth1);
        await Refused("PURCHASES_UNAVAILABLE", 503, () => PremiumSales.OpenAppStore(secrets, default));
    }
}
