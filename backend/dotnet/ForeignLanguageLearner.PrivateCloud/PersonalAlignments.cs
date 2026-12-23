using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using System.Text.Json;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>Limits on aligning own files: audio hours per UTC month with Premium, and requests per person per UTC day.</summary>
internal sealed record AlignmentLimits(int PremiumHours, int DailyRequests);

/// <summary>
/// Cloud alignment of an account's own files. Every person has a separate job partition, so nobody sees another person's uploads;
/// the operator keeps <see cref="BookRepository.Owner"/> and has no limits. An alignment takes one free own-book place, or Premium
/// hours. The place is named by the request's idempotency key, which the app repeats when it imports the result, so one book costs
/// one place.
/// </summary>
internal sealed class PersonalAlignments(BookRepository jobs, BookAllowances allowances, AccountAccess account, AlignmentLimits limits)
{
    private string Owner => account.IsOperator ? BookRepository.Owner : BookRepository.OwnerOf(account.TrialKey);

    public async Task<BookJob> Create(string? key, JsonElement body, CancellationToken cancellation)
    {
        if (account.IsOperator) return await jobs.Create(Owner, key, body, null, cancellation);
        // The cap also bounds stored uploads and repeated failing alignments, which take no place.
        return await jobs.Create(Owner, key, body, async () =>
        {
            if ((await jobs.Usage(Owner, cancellation)).CreatedToday >= limits.DailyRequests) throw new CloudException("ALIGNMENT_DAILY_LIMIT", 429);
        }, cancellation);
    }

    public async Task<BookJobPage> Page(string? cursor, CancellationToken cancellation)
    {
        var page = await jobs.Page(Owner, cursor, cancellation);
        await Refund(page.Jobs.Where(job => job.Status == BookJobStatus.Failed), cancellation);
        return page;
    }

    /// <summary>The account's own job, or null when it has none with this id.</summary>
    public async Task<BookJob?> Find(string id, CancellationToken cancellation)
    {
        var job = await jobs.Find(Owner, id, cancellation);
        if (job?.Status == BookJobStatus.Failed) await Refund([BookJobView.From(job)], cancellation);
        return job;
    }

    /// <summary>Queues an uploaded job after taking a free place or checking the Premium hours left this month.</summary>
    public async Task<BookJob> Start(BookJob job, CancellationToken cancellation)
    {
        if (job.Status != BookJobStatus.Uploaded) return job;
        if (account.IsOperator) return await jobs.Queue(job, false, cancellation);
        var usage = await jobs.Usage(Owner, cancellation);
        // Audio length is known only after the worker decodes the file, so one job runs at a time and the last one may pass the limit.
        if (usage.Running) throw new CloudException("ALIGNMENT_IN_PROGRESS", 409);
        var premium = await allowances.IsPremium(account.TrialKey, cancellation);
        if (premium && usage.MonthSeconds >= limits.PremiumHours * 3600L) throw new CloudException("ALIGNMENT_HOURS_LIMIT", 403);
        if (!premium)
            await allowances.Claim(account.TrialKey, BookShelf.Personal,
                job.PersonalBookId ?? throw new InvalidDataException("Missing DynamoDB record field personal_book_id"), cancellation);
        return await jobs.Queue(job, !premium, cancellation);
    }

    /// <summary>A failed alignment gives its free place back.</summary>
    private async Task Refund(IEnumerable<BookJobView> failed, CancellationToken cancellation)
    {
        var books = failed.Select(job => job.PersonalBookId).OfType<string>().ToArray();
        if (!account.IsOperator && books.Length > 0) await allowances.Release(account.TrialKey, BookShelf.Personal, books, cancellation);
    }
}
