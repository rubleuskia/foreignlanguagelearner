using System.Globalization;

namespace ForeignLanguageLearner.Books;

/// <summary>
/// The book worker's time model, kept in this one place so it can be refitted after new measurements. On Fargate 2 vCPU / 8 GiB,
/// 390 catalog books took 7 s + 0.42–0.45 × the audio length from the start of the download to publication (r = 0.99): about 5 %
/// preparing, 90 % aligning and 5 % packaging. The worker now runs on 8 vCPU / 16 GiB, where the benchmark book (3:08:55) took
/// 0.19 × its audio length (docs/CLOUD_BOOK_ALIGNMENT.md); the fixed part and the shares are kept from the 2 vCPU fit. Waiting in the queue comes on top and is simulated from the jobs ahead and the slots
/// of the worker limit (<see cref="Queue"/>).
/// </summary>
internal static class BookEstimate
{
    public const double FixedSeconds = 7;
    public const double SecondsPerAudioSecond = 0.19;
    public const double PreparingShare = 0.05;
    public const double AligningShare = 0.90;
    public const double PackagingShare = 0.05;

    /// <summary>
    /// Share of the aligning stage spent transcribing the windows of <c>guided.py</c> before its passages are aligned. Not measured
    /// separately yet; it only sets how fast the progress bar moves in each half, not the total.
    /// </summary>
    public const double TranscriptionShare = 0.5;

    /// <summary>Progress of the aligning stage: from <see cref="AligningStart"/> to <see cref="AligningEnd"/> percent.</summary>
    public const int AligningStart = 35;
    public const int AligningEnd = 85;

    /// <summary>A fresh Fargate task (image pull, model load) before it claims its first job.</summary>
    public const long StartupSeconds = 180;

    /// <summary>An upload's audio length is unknown until the worker decodes it; until then it is read from the size at 64 kbit/s.</summary>
    public const double UploadBytesPerAudioSecond = 8000;

    /// <summary>A catalog refresh walks the provider's catalog and has no audio.</summary>
    public const double RefreshSeconds = 600;

    /// <summary>Seconds from the start of the download to publication for this much audio.</summary>
    public static double Processing(double audioSeconds) => FixedSeconds + SecondsPerAudioSecond * audioSeconds;

    /// <summary>The audio length the estimate uses: decoded by the worker, else the catalog's length, else read from the upload size.</summary>
    public static double? AudioSeconds(BookJob job)
    {
        if (job.AudioSeconds is { } measured) return measured;
        if (job.SourceBook?.Duration is { } duration && Duration(duration) is { } catalog) return catalog;
        return job.SizeBytes is { } bytes ? bytes / UploadBytesPerAudioSecond : null;
    }

    /// <summary>All the processing a job needs once a worker claims it.</summary>
    public static double Total(BookJob job) =>
        job.EffectiveKind == BookJobKind.CatalogRefresh || AudioSeconds(job) is not { } audio ? RefreshSeconds : Processing(audio);

    /// <summary>The aligning-stage percentage once <paramref name="done"/> of the stage's work is complete (0..1).</summary>
    public static int AligningProgress(double done) =>
        AligningStart + (int)Math.Floor((AligningEnd - AligningStart) * Math.Clamp(done, 0, 1));

    /// <summary>
    /// Seconds left for a job a worker holds. While aligning, the pace observed since the stage began takes over from the model as
    /// the stage advances, so a book that aligns faster or slower than the fit converges on its real end.
    /// </summary>
    public static double Remaining(BookJob job, long now)
    {
        var total = Total(job);
        var packaging = total * PackagingShare;
        switch (job.Status)
        {
            case BookJobStatus.Aligning:
                var done = Math.Clamp((job.Progress - AligningStart) / (double)(AligningEnd - AligningStart), 0, 1);
                var model = total * AligningShare * (1 - done);
                var since = job.History.LastOrDefault(entry => entry.Status == BookJobStatus.Aligning)?.At;
                if (done >= 0.05 && since is { } start && now > start)
                {
                    var observed = (now - start) * (1 - done) / done;
                    model = done * observed + (1 - done) * model;
                }
                return model + packaging;
            case BookJobStatus.Validating or BookJobStatus.Publishing:
                return packaging * Math.Clamp((100 - job.Progress) / (double)(100 - AligningEnd), 0, 1);
            default:
                // Downloading and preparing: what the model leaves after the time spent since the claim, but never less than the
                // stages still ahead.
                var elapsed = job.ClaimedAt is { } claimed ? Math.Max(0, now - claimed) : 0;
                return Math.Max(total * (AligningShare + PackagingShare), total - elapsed);
        }
    }

    /// <summary>
    /// The queue as one job sees it. <paramref name="active"/> holds every job owed compute (an eventually consistent index read is
    /// enough). Leased jobs occupy slots until their <see cref="Remaining"/> time; waiting jobs take the earliest free slot in the
    /// order they were queued, as the worker queue serves them, roughly. A slot without a running job costs a task start.
    /// </summary>
    public static BookQueueEstimate Queue(BookJob job, IReadOnlyCollection<BookJob> active, int limit, long now)
    {
        if (job.Status.IsTerminal() || !job.Status.IsDispatched()) return BookQueueEstimate.None;
        if (job.LeaseUntil > now) return new(null, null, Seconds(Remaining(job, now)));
        var others = active.Where(other => other.Owner != job.Owner || other.JobId != job.JobId).ToArray();
        var running = others.Where(other => other.LeaseUntil > now).Select(other => Remaining(other, now)).OrderBy(seconds => seconds).ToList();
        var ahead = others.Where(other => !(other.LeaseUntil > now) && !other.Status.IsTerminal() && Order(other).CompareTo(Order(job)) < 0)
            .OrderBy(Order).ToArray();
        var slots = new PriorityQueue<double, double>();
        for (var slot = 0; slot < limit; slot++)
        {
            var free = slot < running.Count ? running[slot] : StartupSeconds;
            slots.Enqueue(free, free);
        }
        foreach (var waiting in ahead)
        {
            var free = slots.Dequeue() + Total(waiting);
            slots.Enqueue(free, free);
        }
        var start = slots.Dequeue();
        return new(ahead.Length + 1, running.Count >= limit, Seconds(start + Total(job)));
    }

    /// <summary>Queue order: when the job last entered <c>queued</c>, then its id.</summary>
    private static (long At, string Id) Order(BookJob job) =>
        (job.History.LastOrDefault(entry => entry.Status == BookJobStatus.Queued)?.At ?? job.CreatedAt, job.JobId);

    private static long Seconds(double value) => (long)Math.Ceiling(Math.Max(0, value));

    /// <summary>A provider duration such as <c>3:38:19</c> or <c>45:12</c>, in seconds.</summary>
    internal static double? Duration(string value)
    {
        var parts = value.Split(':');
        if (parts.Length is < 1 or > 3) return null;
        double seconds = 0;
        foreach (var part in parts)
        {
            if (!int.TryParse(part, NumberStyles.None, CultureInfo.InvariantCulture, out var number)) return null;
            seconds = seconds * 60 + number;
        }
        return seconds > 0 ? seconds : null;
    }
}

/// <summary>
/// What a job's view adds about the queue: its place among the waiting jobs (1 = next), whether every worker slot is busy, and the
/// seconds left until its result, waiting included. All null for a job that is not owed compute.
/// </summary>
internal sealed record BookQueueEstimate(int? Position, bool? AllBusy, long? RemainingSeconds)
{
    public static readonly BookQueueEstimate None = new(null, null, null);
}

/// <summary>Public views of jobs with their queue estimates. The active jobs are read once per call, and only when a job needs them.</summary>
internal sealed class BookQueue(BookRepository repository, int limit)
{
    public async Task<BookJobView> View(BookJob job, CancellationToken cancellation) => (await Views([job], cancellation))[0];

    public async Task<IReadOnlyList<BookJobView>> Views(IReadOnlyList<BookJob> jobs, CancellationToken cancellation)
    {
        if (!jobs.Any(job => job.Status.IsDispatched())) return jobs.Select(job => BookJobView.From(job)).ToArray();
        var active = new List<BookJob>();
        await foreach (var job in repository.Active(cancellation)) active.Add(job);
        var now = repository.Now;
        return jobs.Select(job => BookJobView.From(job, BookEstimate.Queue(job, active, limit, now))).ToArray();
    }
}
