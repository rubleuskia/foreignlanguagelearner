using System.IO.Compression;
using System.Net;
using System.Text;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

internal sealed class CatalogWorker(WolneLekturySource source, IAmazonDynamoDB dynamo, string catalogTable, TimeProvider clock)
{
    private readonly CatalogRepository catalog = new(dynamo, catalogTable);

    public async Task<int> Refresh(BookRepository jobs, BookJob job, Func<BookJobStatus, int, Task> progress, CancellationToken cancellation)
    {
        var listing = await source.Listing(cancellation);
        var books = new List<CatalogBook>();
        for (var index = 0; index < listing.Count; index++)
        {
            if (listing[index] is not { } item) throw new CloudException("INVALID_SOURCE");
            var slug = item.Slug ?? throw new InvalidDataException("Wolne Lektury listing entry has no slug");
            var detail = await source.Detail(slug, cancellation);
            if (WolneLekturySource.Normalize(slug, detail) is { } book)
            {
                var validators = new List<SourceValidator>();
                foreach (var url in Urls(book.Source)) validators.Add(await source.Validator(url, cancellation));
                books.Add(WolneLekturySource.Normalize(slug, detail, validators)!);
            }
            await progress(BookJobStatus.Preparing, 10 + 80 * (index + 1) / listing.Count);
        }
        await Publish(books, jobs, job, cancellation);
        return books.Count;
    }

    /// <summary>
    /// Writes one batch until DynamoDB has stored every item. All records of a generation share one partition key, so a refresh
    /// writes into a single partition (about 1000 WCU/s) and DynamoDB throttles whole requests, not only individual items. Throttled
    /// requests and unprocessed items are retried with backoff for about two minutes before the refresh gives up.
    /// </summary>
    internal static async Task WriteAll(Func<Dictionary<string, List<WriteRequest>>, CancellationToken, Task<BatchWriteItemResponse>> write,
        Dictionary<string, List<WriteRequest>> pending, Func<TimeSpan, CancellationToken, Task> wait, CancellationToken cancellation)
    {
        var delay = TimeSpan.FromMilliseconds(100);
        for (var attempt = 0; pending.Count > 0; attempt++)
        {
            try { pending = (await write(pending, cancellation)).UnprocessedItems ?? []; }
            catch (AmazonDynamoDBException error) when (Throttled(error) && attempt < 30) { }
            if (pending.Count == 0) return;
            if (attempt >= 30) throw new InvalidOperationException("DynamoDB kept throttling the catalog generation");
            await wait(delay, cancellation);
            delay = TimeSpan.FromMilliseconds(Math.Min(5000, delay.TotalMilliseconds * 2));
        }
    }

    private static bool Throttled(AmazonDynamoDBException error) =>
        error is ProvisionedThroughputExceededException or RequestLimitExceededException || error.ErrorCode is "ThrottlingException";

    private async Task Publish(IReadOnlyCollection<CatalogBook> books, BookRepository jobs, BookJob job, CancellationToken cancellation)
    {
        if (books.Count == 0 || books.Select(book => book.Id).Distinct(StringComparer.Ordinal).Count() != books.Count)
            throw new CloudException("INVALID_SOURCE");
        var previous = await catalog.ActiveGeneration(cancellation);
        var generation = Guid.NewGuid().ToString("N");
        await catalog.WriteGeneration(generation, books, cancellation);
        var now = clock.GetUtcNow().ToUnixTimeSeconds();
        await catalog.Activate(new CatalogControl { Value = generation, UpdatedAt = now, Count = books.Count }, previous, jobs.LeaseCheck(job, now),
            cancellation);
    }

    private static IEnumerable<string> Urls(CatalogSource media) => new[] { media.Text }.Concat(media.Tracks.Select(track => track.Url));
}
