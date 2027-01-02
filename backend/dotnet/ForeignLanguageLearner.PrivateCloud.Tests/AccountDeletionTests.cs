using System.Text.Json;
using Amazon;
using Amazon.Runtime;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Tests;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class AccountDeletionTests
{
    private static readonly JsonElement Upload =
        JsonSerializer.SerializeToElement(new { title = "Book", language = "pl", size_bytes = 1, sha256 = new string('a', 64) });
    private static readonly AccountAccess Anna = new("anna-id", false, "anna");

    private sealed record Setup(BookRepository Jobs, FeedbackRepository Feedback, BookAllowances Allowances, Files Files)
    {
        public AccountDeletion Deletion => new(Jobs, Allowances, Feedback, new BookFiles(Files, "bucket"));
        public Task<BookJob> Job(string owner) => Jobs.Create(owner, Guid.NewGuid().ToString("D"), Upload, null, default);
        public Task Write(string user) => Feedback.Store(user, new FeedbackInput
        {
            SchemaVersion = 1, FeedbackId = Guid.NewGuid().ToString("D"), Text = "text",
            Client = new FeedbackClient { AppVersion = "1", Os = "iOS", Device = "iPhone", Locale = "ru" },
        }, 1, default);
        public async Task<int> Count(string owner) => (await Jobs.Page(owner, null, default)).Jobs.Count;
    }

    private static async Task<Setup> Create(LocalDynamo local) => new(
        new BookRepository(local.Client, await local.Create("books", "owner", "job_id"), TimeProvider.System),
        new FeedbackRepository(local.Client, await local.Create("feedback", "owner", "id")),
        new BookAllowances(local.Client, await local.Create("account", "id"), new BookLimits(3, 15, 1000), TimeProvider.System),
        new Files(("books/user-anna/1/input.zip", "v1"), ("books/user-anna/1/input.zip", "v2"), ("books/user-anna/1/l/book.book.zip", "v1"),
            ("books/user-annabel/1/input.zip", "v1"), ("books/system/1/input.zip", "v1")));

    [LocalDynamoFact]
    public async Task EverythingOfThePersonGoesAndTheSignInGoesLast()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        await setup.Job("user-anna");
        await setup.Job("user-anna");
        await setup.Job("user-annabel");
        await setup.Job(BookRepository.Owner);
        await setup.Write("anna-id");
        await setup.Write("boris-id");
        // One of Anna's books was aligned this month.
        var aligned = await setup.Jobs.Queue(await setup.Jobs.MarkUploaded(await setup.Job("user-anna"), "v", default), 3600, default);
        await setup.Jobs.Succeed(aligned, new BookArtifact(), false, 1200, default);
        foreach (var (book, takesPlace) in new[] { ("lalka", true), ("bajka", false) }) await setup.Allowances.Claim("anna", book, takesPlace, default);
        var signInDeleted = false;

        await setup.Deletion.Delete(Anna, async () =>
        {
            Assert.Equal(0, await setup.Count("user-anna"));
            Assert.Empty((await setup.Feedback.List("anna-id", default)).Items);
            signInDeleted = true;
        }, default);

        Assert.True(signInDeleted);
        // Every version of the person's files, and nothing under a similar prefix.
        Assert.Equal(["books/system/1/input.zip", "books/user-annabel/1/input.zip"], setup.Files.Keys.Order(StringComparer.Ordinal));
        Assert.Equal((1, 1), (await setup.Count("user-annabel"), await setup.Count(BookRepository.Owner)));
        Assert.Single((await setup.Feedback.List("boris-id", default)).Items);
        // The waiting messages no longer hold their places, but the alignments of the day and the hours of the month stay used:
        // a recreated account does not start from zero.
        for (var message = 0; message < FeedbackRepository.PendingLimit; message++) await setup.Write("anna-id");
        Assert.Equal(new AlignmentCarry(3, 1200), await setup.Allowances.AlignmentCarry("anna", default));
        Assert.Equal(new AlignmentCarry(0, 0), await setup.Allowances.AlignmentCarry("annabel", default));
        // Of the catalog books only the one that took a place is still known.
        Assert.Equal(["lalka"], (await setup.Allowances.CatalogLibrary("anna", default)).Added);
    }

    [LocalDynamoFact]
    public async Task AFailureKeepsTheSignInSoTheDeletionCanBeRepeated()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        await setup.Job("user-anna");
        setup.Files.Failure = new AmazonS3Exception("down");
        var deleted = 0;
        await Assert.ThrowsAsync<AmazonS3Exception>(() => setup.Deletion.Delete(Anna, () => { deleted++; return Task.CompletedTask; }, default));
        Assert.Equal(0, deleted);
        setup.Files.Failure = null;
        await setup.Deletion.Delete(Anna, () => { deleted++; return Task.CompletedTask; }, default);
        Assert.Equal(1, deleted);
        Assert.Equal(2, setup.Files.Keys.Count());
    }

    [LocalDynamoFact]
    public async Task AWorkerLosesTheJobOfADeletedAccount()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        var job = await setup.Jobs.Queue(await setup.Jobs.MarkUploaded(await setup.Job("user-anna"), "v", default), null, default);
        var claim = await setup.Jobs.Claim(job, default) ?? throw new InvalidOperationException();
        await setup.Deletion.Delete(Anna, () => Task.CompletedTask, default);
        await Assert.ThrowsAnyAsync<Exception>(() => setup.Jobs.Heartbeat(claim, default));
        await Assert.ThrowsAsync<CloudException>(() => setup.Jobs.Succeed(claim, new BookArtifact(), false, 1, default));
        Assert.Equal(0, await setup.Count("user-anna"));
        Assert.True(BookRepository.IsSettled("user-anna", null));
        Assert.False(BookRepository.IsSettled(BookRepository.Owner, null));
    }

    [LocalDynamoFact]
    public async Task AnOperatorIsRefusedAndNothingIsDeleted()
    {
        await using var local = new LocalDynamo();
        var setup = await Create(local);
        await setup.Write("anna-id");
        var error = await Assert.ThrowsAsync<CloudException>(() =>
            setup.Deletion.Delete(Anna with { IsOperator = true }, () => throw new InvalidOperationException(), default));
        Assert.Equal(("OPERATOR_ACCOUNT", 409), (error.Code, error.Status));
        Assert.Single((await setup.Feedback.List("anna-id", default)).Items);
        await Assert.ThrowsAsync<ArgumentException>(() => setup.Jobs.DeleteAll(BookRepository.Owner, _ => Task.CompletedTask, default));
    }

    /// <summary>A versioned bucket that lists two versions a page.</summary>
    private sealed class Files(params (string Key, string Version)[] files) : AmazonS3Client(new BasicAWSCredentials("test", "test"), RegionEndpoint.EUNorth1)
    {
        private readonly List<(string Key, string Version)> stored = [.. files];
        public Exception? Failure { get; set; }
        public IEnumerable<string> Keys => stored.Select(file => file.Key);

        public override Task<ListVersionsResponse> ListVersionsAsync(ListVersionsRequest request, CancellationToken cancellationToken = default)
        {
            if (Failure is { } failure) throw failure;
            var page = stored.Where(file => file.Key.StartsWith(request.Prefix, StringComparison.Ordinal)).Take(3).ToArray();
            return Task.FromResult(new ListVersionsResponse
            {
                Versions = page.Take(2).Select(file => new S3ObjectVersion { Key = file.Key, VersionId = file.Version }).ToList(),
                IsTruncated = page.Length > 2, NextKeyMarker = "next", NextVersionIdMarker = "next",
            });
        }

        public override Task<DeleteObjectsResponse> DeleteObjectsAsync(DeleteObjectsRequest request, CancellationToken cancellationToken = default)
        {
            Assert.All(request.Objects, item => Assert.NotNull(item.VersionId));
            stored.RemoveAll(file => request.Objects.Any(item => item.Key == file.Key && item.VersionId == file.Version));
            return Task.FromResult(new DeleteObjectsResponse());
        }
    }
}
