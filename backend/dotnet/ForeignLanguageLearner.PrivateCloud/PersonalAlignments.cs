using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;
using System.Text.Json;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>Limits on aligning own files: audio hours per UTC month with Premium, requests per person per UTC day, and the bytes of
/// uploads and results one person keeps in the cloud.</summary>
internal sealed record AlignmentLimits(int PremiumHours, int DailyRequests, long StorageBytes)
{
    public long MonthSeconds => PremiumHours * 3600L;
}

/// <summary>
/// Cloud alignment of an account's own files, which only Premium gives: an account without it is refused before it uploads anything.
/// Every person has a separate job partition, so nobody sees another person's uploads; the operator keeps
/// <see cref="BookRepository.Owner"/> and has no limits. An alignment uses Premium hours of the month in which it was queued.
/// <para>Files are never removed by age, so the cloud storage of one person is limited instead: a new upload is refused when it does
/// not fit, and the person frees room by deleting a book from the cloud (<see cref="Delete"/>), which works without Premium too. The
/// book stays on the devices that have it.</para>
/// </summary>
internal sealed class PersonalAlignments(BookRepository jobs, BookAllowances allowances, AccountAccess account, AlignmentLimits limits, BookFiles files,
    TimeProvider clock)
{
    private string Owner => account.IsOperator ? BookRepository.Owner : BookRepository.OwnerOf(account.TrialKey);

    public async Task<BookJob> Create(string? key, JsonElement body, CancellationToken cancellation)
    {
        if (account.IsOperator) return await jobs.Create(Owner, key, body, null, cancellation);
        return await jobs.Create(Owner, key, body, async bytes =>
        {
            await RequirePremium(cancellation);
            var usage = await Usage(cancellation);
            // The cap also bounds repeated failing alignments, which use no hours.
            if (usage.CreatedToday >= limits.DailyRequests) throw new CloudException("ALIGNMENT_DAILY_LIMIT", 429);
            // Both refused before the upload, which would be wasted. The result is stored on top of the upload, so the storage may
            // pass the limit by the last book's result.
            if (usage.MonthSeconds >= limits.MonthSeconds) throw HoursUsedUp();
            if (usage.StoredBytes + bytes > limits.StorageBytes) throw new CloudException("STORAGE_LIMIT_REACHED", 403);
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
        var usage = await Usage(cancellation);
        if (usage.Running) throw new CloudException("ALIGNMENT_IN_PROGRESS", 409);
        await RequirePremium(cancellation);
        var left = limits.MonthSeconds - usage.MonthSeconds;
        if (left <= 0) throw HoursUsedUp();
        return await jobs.Queue(job, left, cancellation);
    }

    /// <summary>
    /// Deletes a person's book from the cloud: the job and every version of its upload and result. What the job counts for, the hours
    /// of this month and the jobs of this day, is kept (<see cref="BookAllowances.CarryAlignment"/>), so deleting frees storage only.
    /// A job that is waiting for a worker or being aligned is refused with <c>ALIGNMENT_IN_PROGRESS</c> (409). Repeating the request
    /// after a failure removes the files that were left.
    /// </summary>
    public async Task Delete(string id, CancellationToken cancellation)
    {
        if (account.IsOperator) throw new CloudException("OPERATOR_ACCOUNT", 409);
        if (await jobs.Find(Owner, id, cancellation) is { } job)
        {
            if (job.Status.IsDispatched()) throw new CloudException("ALIGNMENT_IN_PROGRESS", 409);
            await allowances.CarryAlignment(account.TrialKey, job, cancellation);
            // The record before the files: a start that slipped in between changes the record and stops the deletion.
            await jobs.Delete(job, cancellation);
        }
        await files.DeleteAll(BookRepository.FilesPrefix(Owner, id), cancellation);
    }

    /// <summary>What the person has used of the limits, for the Premium screen. Without Premium the limits are those Premium gives.</summary>
    public async Task<AlignmentUsageView> View(CancellationToken cancellation)
    {
        if (account.IsOperator) throw new CloudException("NOT_FOUND", 404);
        var usage = await Usage(cancellation);
        var now = clock.GetUtcNow();
        return new AlignmentUsageView
        {
            AudioSeconds = new UsedOfLimit(limits.MonthSeconds, usage.MonthSeconds), JobsToday = new UsedOfLimit(limits.DailyRequests, usage.CreatedToday),
            StorageBytes = new UsedOfLimit(limits.StorageBytes, usage.StoredBytes),
            HoursResetAt = new DateTimeOffset(now.Year, now.Month, 1, 0, 0, 0, TimeSpan.Zero).AddMonths(1).ToUnixTimeSeconds(),
        };
    }

    /// <summary>The person's jobs together with what deleted jobs still count for.</summary>
    private async Task<AlignmentUsage> Usage(CancellationToken cancellation)
    {
        var usage = await jobs.Usage(Owner, cancellation);
        var carry = await allowances.AlignmentCarry(account.TrialKey, cancellation);
        return usage with { CreatedToday = usage.CreatedToday + carry.CreatedToday, MonthSeconds = usage.MonthSeconds + carry.MonthSeconds };
    }

    private async Task RequirePremium(CancellationToken cancellation)
    {
        if (!await allowances.IsPremium(account.TrialKey, cancellation)) throw new CloudException("PREMIUM_REQUIRED", 403);
    }

    private static CloudException HoursUsedUp() => new("ALIGNMENT_HOURS_LIMIT", 403);
}
