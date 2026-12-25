using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using System.Text.Json;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>Limits on aligning own files: audio hours per UTC month with Premium, and requests per person per UTC day.</summary>
internal sealed record AlignmentLimits(int PremiumHours, int DailyRequests)
{
    public long MonthSeconds => PremiumHours * 3600L;
}

/// <summary>
/// Cloud alignment of an account's own files, which only Premium gives: an account without it is refused before it uploads anything.
/// Every person has a separate job partition, so nobody sees another person's uploads; the operator keeps
/// <see cref="BookRepository.Owner"/> and has no limits. An alignment uses Premium hours of the month in which it was queued.
/// </summary>
internal sealed class PersonalAlignments(BookRepository jobs, BookAllowances allowances, AccountAccess account, AlignmentLimits limits)
{
    private string Owner => account.IsOperator ? BookRepository.Owner : BookRepository.OwnerOf(account.TrialKey);

    public async Task<BookJob> Create(string? key, JsonElement body, CancellationToken cancellation)
    {
        if (account.IsOperator) return await jobs.Create(Owner, key, body, null, cancellation);
        return await jobs.Create(Owner, key, body, async () =>
        {
            await RequirePremium(cancellation);
            var usage = await jobs.Usage(Owner, cancellation);
            // The cap also bounds stored uploads and repeated failing alignments, which use no hours.
            if (usage.CreatedToday >= limits.DailyRequests) throw new CloudException("ALIGNMENT_DAILY_LIMIT", 429);
            // Refused before the upload, which would be wasted.
            if (usage.MonthSeconds >= limits.MonthSeconds) throw HoursUsedUp();
        }, cancellation);
    }

    public Task<BookJobRows> Page(string? cursor, CancellationToken cancellation) => jobs.Page(Owner, cursor, cancellation);

    /// <summary>The account's own job, or null when it has none with this id.</summary>
    public Task<BookJob?> Find(string id, CancellationToken cancellation) => jobs.Find(Owner, id, cancellation);

    /// <summary>
    /// Queues an uploaded job with the Premium hours left this month. Audio length is known only after the worker decodes the files,
    /// so one job runs at a time and the worker fails a book longer than what is left (<c>ALIGNMENT_HOURS_LIMIT</c>).
    /// </summary>
    public async Task<BookJob> Start(BookJob job, CancellationToken cancellation)
    {
        if (job.Status != BookJobStatus.Uploaded) return job;
        if (account.IsOperator) return await jobs.Queue(job, null, cancellation);
        var usage = await jobs.Usage(Owner, cancellation);
        if (usage.Running) throw new CloudException("ALIGNMENT_IN_PROGRESS", 409);
        await RequirePremium(cancellation);
        var left = limits.MonthSeconds - usage.MonthSeconds;
        if (left <= 0) throw HoursUsedUp();
        return await jobs.Queue(job, left, cancellation);
    }

    private async Task RequirePremium(CancellationToken cancellation)
    {
        if (!await allowances.IsPremium(account.TrialKey, cancellation)) throw new CloudException("PREMIUM_REQUIRED", 403);
    }

    private static CloudException HoursUsedUp() => new("ALIGNMENT_HOURS_LIMIT", 403);
}
