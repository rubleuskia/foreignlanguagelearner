using ForeignLanguageLearner.Cloud;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class OperatorLibraryTests
{
    [Fact]
    public void FreeBooksParsesTheWhitelist()
    {
        Assert.Equal(["a-book", "maly-ksiaze"], OperatorLibrary.FreeBooks(" maly-ksiaze, a-book ,").Order(StringComparer.Ordinal));
        Assert.Empty(OperatorLibrary.FreeBooks(null));
        Assert.Throws<InvalidDataException>(() => OperatorLibrary.FreeBooks("ok,Bad ID"));
    }

    [Fact]
    public async Task AnonymousDownloadRejectsBooksOutsideTheWhitelist()
    {
        // The whitelist check runs before any storage access.
        var library = new OperatorLibrary(null!, "bucket", TimeProvider.System);
        var error = await Assert.ThrowsAsync<CloudException>(() =>
            library.Download("lalka", CancellationToken.None, new HashSet<string> { "saint-exupery-maly-ksiaze" }));
        Assert.Equal(404, error.Status);
    }
}
