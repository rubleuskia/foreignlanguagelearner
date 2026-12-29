using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.Books;

/// <summary>
/// Jobs table: <see cref="BookJob"/> records (<c>owner=system</c> for the catalog and the operator, <c>owner=user-{person}</c> for
/// other accounts' own files; <c>job_id={hash}</c>) and the controller's
/// <see cref="CapacityControlRecord"/> (<c>owner=control</c>, <c>job_id=book-worker</c>); the <c>Recovery</c> index
/// (<c>dispatch_state</c>, <c>ready_at</c>) holds jobs owed compute. <c>ready_at</c> is when a job is next owed a queue pointer:
/// the lease expiry while a worker holds it, otherwise the end of the dispatch reservation taken by the last send (0 when none was
/// sent yet). Keys, attribute names and expressions never leave this class.
/// </summary>
internal sealed partial class BookRepository(IAmazonDynamoDB dynamo, string table, TimeProvider clock)
{
    public const string Owner = "system";
    private const string PersonPrefix = "user-";
    /// <summary>The partition of one person's own alignments.</summary>
    public static string OwnerOf(string person) => PersonPrefix + person;
    /// <summary>Whether the partition belongs to one person and not to the shared library.</summary>
    public static bool IsPerson(string? owner) => owner?.StartsWith(PersonPrefix, StringComparison.Ordinal) == true;
    public static bool IsOwner(string? owner) => owner == Owner || owner?.StartsWith(PersonPrefix, StringComparison.Ordinal) == true;
    /// <summary>
    /// Whether a queue pointer needs no worker: its job ended, or a person's job is gone because the account was deleted. A missing
    /// shared job stays an error.
    /// </summary>
    public static bool IsSettled(string owner, BookJob? job) =>
        job?.Status.IsTerminal() ?? owner.StartsWith(PersonPrefix, StringComparison.Ordinal);
    /// <summary>
    /// Largest input ZIP, uploaded by a client or staged from catalog media: what the worker's 40 GiB disk holds next to the decoded
    /// audio, the PCM copy and the package. The longest catalog book (50.7 h of 64 kbit/s MP3) is 1.47 GB. It is a technical bound:
    /// what a person may align is bounded by the Premium hours, not by the size of the files.
    /// </summary>
    public const long ArchiveLimit = 2_000_000_000;
    public const int MaxAttempts = 3;
    private const string ControlOwner = "control";
    private const string ControlId = "book-worker";
    private const long LeaseSeconds = 180;

    /// <summary>
    /// How long a sent queue pointer is trusted before recovery sends another. A pointer that sits in the queue behind a long job is
    /// not lost (14-day retention), so the window only bounds recovery from a send that crashed after its reservation or a pointer
    /// that ended in the dead-letter queue; it is far above the 2-minute visibility timeout times the 5 receives before redrive.
    /// </summary>
    public const long RedispatchSeconds = 1800;
    public long Now => clock.GetUtcNow().ToUnixTimeSeconds();

    public Task<BookJob?> Find(string id, CancellationToken cancellation) => Find(Owner, id, cancellation);

    public async Task<BookJob?> Find(string owner, string id, CancellationToken cancellation)
    {
        var response = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key(owner, id) }, cancellation);
        return response.Item is { Count: > 0 } item ? Entity(item) : null;
    }

    public async Task<BookJob> Get(string id, CancellationToken cancellation) =>
        await Find(id, cancellation) ?? throw new CloudException("NOT_FOUND", 404);

    /// <summary>Which of these jobs (at most 100, the size of a catalog page) ended with a result.</summary>
    public async Task<IReadOnlySet<string>> Finished(IReadOnlyList<string> ids, CancellationToken cancellation)
    {
        var finished = new HashSet<string>();
        if (ids.Count == 0) return finished;
        var pending = new Dictionary<string, KeysAndAttributes>
        {
            [table] = new()
            {
                Keys = ids.Select(Key).ToList(), ProjectionExpression = "job_id, #status", ExpressionAttributeNames = new() { ["#status"] = "status" },
            },
        };
        for (var attempt = 0; attempt < 5; attempt++)
        {
            if (attempt > 0) await Task.Delay(TimeSpan.FromMilliseconds(50 << attempt), cancellation);
            var response = await dynamo.BatchGetItemAsync(new BatchGetItemRequest { RequestItems = pending }, cancellation);
            foreach (var item in response.Responses?.GetValueOrDefault(table) ?? [])
                if (item["status"].S == Status(BookJobStatus.Succeeded).S || item["status"].S == Status(BookJobStatus.SucceededWithReview).S)
                    finished.Add(item["job_id"].S);
            if (response.UnprocessedKeys is not { Count: > 0 } rest) return finished;
            pending = rest;
        }
        // A shorter page would look like a complete one to the client.
        throw new CloudException("SERVICE_BUSY", 503);
    }

    /// <summary>What one person has aligned lately. Failed jobs use no Premium hours.</summary>
    public async Task<AlignmentUsage> Usage(string owner, CancellationToken cancellation)
    {
        var now = clock.GetUtcNow();
        var today = new DateTimeOffset(now.UtcDateTime.Date, TimeSpan.Zero).ToUnixTimeSeconds();
        var month = new DateTimeOffset(now.Year, now.Month, 1, 0, 0, 0, TimeSpan.Zero).ToUnixTimeSeconds();
        var request = new QueryRequest
        {
            TableName = table, ConsistentRead = true, KeyConditionExpression = "#owner=:owner",
            ExpressionAttributeNames = new() { ["#owner"] = "owner" }, ExpressionAttributeValues = new() { [":owner"] = S(owner) },
        };
        var created = 0;
        long seconds = 0, stored = 0;
        var running = false;
        do
        {
            var page = await dynamo.QueryAsync(request, cancellation);
            foreach (var job in (page.Items ?? []).Select(Entity))
            {
                if (job.CreatedAt >= today) created++;
                running |= job.Status.IsDispatched();
                seconds += job.CountedSeconds(month);
                stored += job.StoredBytes;
            }
            request.ExclusiveStartKey = page.LastEvaluatedKey;
        } while (request.ExclusiveStartKey is { Count: > 0 });
        return new AlignmentUsage(created, seconds, running, stored);
    }

    /// <summary>
    /// Deletes every job of one person. A worker still aligning one of them loses its lease at the next heartbeat or status change
    /// and stops. <paramref name="before"/> sees each job before its record goes.
    /// </summary>
    public async Task DeleteAll(string owner, Func<BookJob, Task> before, CancellationToken cancellation)
    {
        RequirePerson(owner);
        var request = new QueryRequest
        {
            TableName = table, ConsistentRead = true, KeyConditionExpression = "#owner=:owner",
            ExpressionAttributeNames = new() { ["#owner"] = "owner" }, ExpressionAttributeValues = new() { [":owner"] = S(owner) },
        };
        do
        {
            var page = await dynamo.QueryAsync(request, cancellation);
            foreach (var job in (page.Items ?? []).Select(Entity))
            {
                await before(job);
                await dynamo.DeleteItemAsync(new DeleteItemRequest { TableName = table, Key = Key(owner, job.JobId) }, cancellation);
            }
            request.ExclusiveStartKey = page.LastEvaluatedKey;
        } while (request.ExclusiveStartKey is { Count: > 0 });
    }

    /// <summary>Deletes one job of a person as it was read; <c>STATE_CHANGED</c> (409) when it has changed since, for example was queued.</summary>
    public async Task Delete(BookJob job, CancellationToken cancellation)
    {
        RequirePerson(job.Owner);
        try
        {
            await dynamo.DeleteItemAsync(new DeleteItemRequest
            {
                TableName = table, Key = Key(job.Owner, job.JobId), ConditionExpression = "revision=:revision",
                ExpressionAttributeValues = new() { [":revision"] = N(job.Revision) },
            }, cancellation);
        }
        catch (ConditionalCheckFailedException) { throw new CloudException("STATE_CHANGED", 409); }
    }

    private static void RequirePerson(string owner)
    {
        if (!IsPerson(owner)) throw new ArgumentException("Only a person's jobs can be deleted", nameof(owner));
    }

    public async Task<BookJobRows> Page(string owner, string? cursor, CancellationToken cancellation)
    {
        if (cursor is { Length: > 0 } && !Hash().IsMatch(cursor)) throw new CloudException("INVALID_CURSOR");
        var response = await dynamo.QueryAsync(new QueryRequest
        {
            TableName = table, ConsistentRead = true, ScanIndexForward = false, Limit = 50,
            KeyConditionExpression = "#owner=:owner", ExpressionAttributeNames = new() { ["#owner"] = "owner" },
            ExpressionAttributeValues = new() { [":owner"] = S(owner) },
            ExclusiveStartKey = cursor is { Length: > 0 } ? Key(owner, cursor) : null,
        }, cancellation);
        return new BookJobRows((response.Items ?? []).Select(Entity).ToArray(), response.LastEvaluatedKey?.GetValueOrDefault("job_id")?.S);
    }

    /// <summary>Job id for an owner and idempotency key: SHA-256 of <c>owner:key</c>, the same form as operator request ids.</summary>
    internal static string JobId(string owner, string key) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes($"{owner}:{key}")));

    /// <summary>
    /// Creates an upload job for an idempotency key, or returns the job the same declaration created before.
    /// <paramref name="admit"/> gets the declared size of the upload, runs only for a new job and refuses it by throwing.
    /// </summary>
    public async Task<BookJob> Create(string owner, string? key, JsonElement body, Func<long, Task>? admit, CancellationToken cancellation)
    {
        var declaration = Validate(body);
        if (!Guid.TryParseExact(key, "D", out var guid) || !string.Equals(guid.ToString("D"), key, StringComparison.OrdinalIgnoreCase))
            throw new CloudException("INVALID_IDEMPOTENCY_KEY");
        var id = JobId(owner, guid.ToString("D"));
        var digest = CanonicalJson.Fingerprint(JsonSerializer.SerializeToElement(declaration), spaced: true);
        var candidate = New(id, BookJobStatus.AwaitingUpload, 0) with
        {
            Title = declaration.Title, Language = declaration.Language, SizeBytes = declaration.SizeBytes, Sha256 = declaration.Sha256,
            Fingerprint = digest, Owner = owner, PersonalBookId = guid.ToString("D"),
        };
        var previous = await Find(owner, id, cancellation);
        if (previous is null)
        {
            if (admit is not null) await admit(declaration.SizeBytes);
            if (await Insert(candidate, cancellation)) return candidate;
            previous = await Find(owner, id, cancellation) ?? throw new CloudException("NOT_FOUND", 404);
        }
        if (previous.Fingerprint != digest) throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
        return previous;
    }

    /// <summary>Queues a catalog job; a terminal job is restarted from scratch when <paramref name="restart"/> is set.</summary>
    public async Task<BookJob> AdmitCatalog(string id, CatalogAdmission fields, bool restart, CancellationToken cancellation)
    {
        var candidate = New(id, BookJobStatus.Queued, 5) with
        {
            Kind = fields.Kind, Title = fields.Title, Language = fields.Language, CatalogId = fields.CatalogId, SourceVersion = fields.SourceVersion,
            SourceBook = fields.SourceBook, Pipeline = fields.Pipeline, DispatchState = DispatchState.Active, ReadyAt = 0,
        };
        if (await Insert(candidate, cancellation)) return candidate;
        var previous = await Get(id, cancellation);
        if (!restart || !previous.Status.IsTerminal()) return previous;
        try
        {
            return await Change(previous, BookJobStatus.Queued, 5,
                job => job with { Attempts = 0, ErrorCode = "", Result = new BookArtifact(), LeaseUntil = 0 }, cancellation);
        }
        catch (CloudException error) when (error.Code == "STATE_CHANGED") { return await Get(id, cancellation); }
    }

    /// <summary>
    /// Records a catalog import aligned outside the worker as a finished job. The row is written directly in its terminal status, never
    /// as <c>queued</c>, so neither the stream outbox nor the capacity controller sees runnable work. Returns null, and writes nothing,
    /// when the job already succeeded or is still active in the cloud; a failed job is replaced.
    /// </summary>
    public async Task<BookJob?> RecordLocalResult(string id, CatalogAdmission fields, BookArtifact artifact, bool review, CancellationToken cancellation)
    {
        var status = review ? BookJobStatus.SucceededWithReview : BookJobStatus.Succeeded;
        var candidate = New(id, status, 100) with
        {
            Kind = fields.Kind, Title = fields.Title, Language = fields.Language, CatalogId = fields.CatalogId, SourceVersion = fields.SourceVersion,
            SourceBook = fields.SourceBook, Pipeline = fields.Pipeline, Result = artifact, RequiresReview = review,
        };
        if (await Insert(candidate, cancellation)) return candidate;
        var previous = await Get(id, cancellation);
        if (!previous.Status.IsTerminal() || previous.Status.IsSuccess()) return null;
        return await Change(previous, status, 100,
            job => job with { ErrorCode = "", Result = artifact, RequiresReview = review, LeaseUntil = 0 }, cancellation);
    }

    public Task<BookJob> MarkUploaded(BookJob job, string inputVersion, CancellationToken cancellation) =>
        Change(job, BookJobStatus.Uploaded, 0, current => current with { InputVersion = inputVersion }, cancellation);

    /// <summary>Hands an uploaded job to the worker, which fails a book with more audio than <paramref name="audioSecondsLimit"/>.</summary>
    public Task<BookJob> Queue(BookJob job, long? audioSecondsLimit, CancellationToken cancellation) =>
        Change(job, BookJobStatus.Queued, 5, current => current with { AudioSecondsLimit = audioSecondsLimit }, cancellation);

    /// <summary>Reports worker progress and extends the lease.</summary>
    public Task<BookJob> Advance(BookJob job, BookJobStatus status, int progress, CancellationToken cancellation)
    {
        var until = Now + LeaseSeconds;
        return Change(job, status, progress, current => current with { LeaseUntil = until }, cancellation);
    }

    /// <summary>Records the decoded audio length once the worker knows it (alignment starts), so estimates use it; extends the lease.</summary>
    public Task<BookJob> Measure(BookJob job, double audioSeconds, CancellationToken cancellation)
    {
        var until = Now + LeaseSeconds;
        return Change(job, job.Status, job.Progress,
            current => current with { AudioSeconds = (long)Math.Ceiling(audioSeconds), LeaseUntil = until }, cancellation);
    }

    public Task<BookJob> Succeed(BookJob job, BookArtifact artifact, bool review, long audioSeconds, CancellationToken cancellation) =>
        Change(job, review ? BookJobStatus.SucceededWithReview : BookJobStatus.Succeeded, 100,
            current => current with { Result = artifact, RequiresReview = review, AudioSeconds = audioSeconds, LeaseUntil = 0 }, cancellation);

    public Task<BookJob> CompleteRefresh(BookJob job, int count, CancellationToken cancellation) =>
        Change(job, BookJobStatus.Succeeded, 100, current => current with { CatalogCount = count, LeaseUntil = 0 }, cancellation);

    public Task<BookJob> Fail(BookJob job, string errorCode, CancellationToken cancellation, long? leaseMustExpireBy = null) =>
        Change(job, BookJobStatus.Failed, job.Progress, current => current with { ErrorCode = errorCode, LeaseUntil = 0 }, cancellation,
            leaseMustExpireBy);

    /// <summary>Ends an upload job whose audio is a prepared catalog book; nothing is aligned and no hours are spent.</summary>
    public Task<BookJob> FailRecognized(BookJob job, string book, CancellationToken cancellation) =>
        Change(job, BookJobStatus.Failed, job.Progress,
            current => current with { ErrorCode = CatalogRecognition.ErrorCode, RecognizedBook = book, LeaseUntil = 0 }, cancellation);

    /// <summary>
    /// Writes the next revision of a job: the update, then status, progress and bookkeeping (revision, history, recovery index).
    /// Guarded by the revision, the current lease token and, when given, the lease having expired by <paramref name="leaseMustExpireBy"/>.
    /// </summary>
    internal async Task<BookJob> Change(BookJob previous, BookJobStatus status, int progress, Func<BookJob, BookJob>? update,
        CancellationToken cancellation, long? leaseMustExpireBy = null)
    {
        var now = Now;
        var next = (update?.Invoke(previous) ?? previous) with { Status = status, Progress = progress, UpdatedAt = now, Revision = previous.Revision + 1 };
        next = status.IsDispatched()
            ? next with { DispatchState = DispatchState.Active, ReadyAt = next.LeaseUntil ?? 0 }
            : next with { DispatchState = null, ReadyAt = null };
        if (previous.Status != status)
            next = next with { History = next.History.Append(new BookJobEvent(status, now)).TakeLast(100).ToArray() };
        var condition = "revision=:revision";
        var values = new DynamoItem { [":revision"] = N(previous.Revision) };
        if (previous.LeaseToken is { Length: > 0 } token)
        {
            condition += " AND lease_token=:lease";
            values[":lease"] = S(token);
        }
        if (leaseMustExpireBy is { } limit)
        {
            condition += " AND (attribute_not_exists(lease_until) OR lease_until<=:lease_expiry)";
            values[":lease_expiry"] = N(limit);
        }
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = table, Item = Record(next), ConditionExpression = condition, ExpressionAttributeValues = values,
            }, cancellation);
            return next;
        }
        catch (ConditionalCheckFailedException) { throw new CloudException("STATE_CHANGED", 409); }
    }

    /// <summary>Takes a fresh lease on a runnable job, or returns null when it is not runnable or another worker won.</summary>
    public async Task<BookJob?> Claim(BookJob row, CancellationToken cancellation)
    {
        var now = Now;
        if (row.Status is BookJobStatus.AwaitingUpload or BookJobStatus.Uploaded || row.Status.IsTerminal() ||
            row.LeaseUntil > now || row.Attempts >= MaxAttempts) return null;
        try
        {
            return await Change(row, BookJobStatus.Downloading, 10, job => job with
            {
                LeaseToken = Guid.NewGuid().ToString("D"), LeaseUntil = now + LeaseSeconds, Attempts = row.Attempts + 1, ClaimedAt = now,
            }, cancellation, leaseMustExpireBy: now);
        }
        catch (CloudException error) when (error.Code == "STATE_CHANGED") { return null; }
    }

    public Task Heartbeat(BookJob job, CancellationToken cancellation) => dynamo.UpdateItemAsync(new UpdateItemRequest
    {
        TableName = table, Key = Key(job.Owner, job.JobId), UpdateExpression = "SET lease_until=:until, ready_at=:until",
        ConditionExpression = "lease_token=:token AND NOT (#s IN (:success, :review, :failed))",
        ExpressionAttributeNames = new() { ["#s"] = "status" },
        ExpressionAttributeValues = new()
        {
            [":until"] = N(Now + LeaseSeconds), [":token"] = S(job.LeaseToken ?? throw new InvalidDataException("Missing DynamoDB record field lease_token")),
            [":success"] = Status(BookJobStatus.Succeeded), [":review"] = Status(BookJobStatus.SucceededWithReview), [":failed"] = Status(BookJobStatus.Failed),
        },
    }, cancellation);

    /// <summary>A transaction check that the job still holds the given lease and it has not expired.</summary>
    public TransactWriteItem LeaseCheck(BookJob job, long now) => new()
    {
        ConditionCheck = new ConditionCheck
        {
            TableName = table, Key = Key(job.Owner, job.JobId), ConditionExpression = "lease_token=:token AND lease_until>:now",
            ExpressionAttributeValues = new()
            {
                [":token"] = S(job.LeaseToken ?? throw new InvalidDataException("Missing DynamoDB record field lease_token")), [":now"] = N(now),
            },
        },
    };

    /// <summary>
    /// Reserves the next queue pointer for a job that is owed one: dispatched, unleased, with attempts left and no pointer sent
    /// within <see cref="RedispatchSeconds"/>. Exactly one of the stream outbox and the recovery replay wins a reservation, and only
    /// the winner sends. Returns the reserved job, or null when the job is not owed a pointer. The revision is untouched: a
    /// reservation is dispatch bookkeeping, not a job state change, so it never fences a worker's claim.
    /// </summary>
    public async Task<BookJob?> ReserveDispatch(string owner, string id, CancellationToken cancellation)
    {
        var now = Now;
        try
        {
            var response = await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = Key(owner, id), UpdateExpression = "SET ready_at=:next", ReturnValues = ReturnValue.ALL_NEW,
                ConditionExpression = "dispatch_state=:active AND ready_at<=:now AND attempts<:max AND " +
                    "(attribute_not_exists(lease_until) OR lease_until<=:now)",
                ExpressionAttributeValues = new()
                {
                    [":active"] = Dispatch(), [":now"] = N(now), [":next"] = N(now + RedispatchSeconds), [":max"] = N(MaxAttempts),
                },
            }, cancellation);
            return Entity(response.Attributes);
        }
        catch (ConditionalCheckFailedException) { return null; }
    }

    /// <summary>
    /// Gives up a dispatch reservation whose pointer is known not to reach a worker (the send failed, or a paused worker dropped
    /// it), so the next recovery replay sends one instead of waiting out <see cref="RedispatchSeconds"/>. No-op once the job changed.
    /// </summary>
    public async Task ReleaseDispatch(BookJob job, CancellationToken cancellation)
    {
        var now = Now;
        try
        {
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = Key(job.Owner, job.JobId), UpdateExpression = "SET ready_at=:now",
                ConditionExpression = "revision=:revision AND dispatch_state=:active AND ready_at>:now AND " +
                    "(attribute_not_exists(lease_until) OR lease_until<=:now)",
                ExpressionAttributeValues = new() { [":active"] = Dispatch(), [":now"] = N(now), [":revision"] = N(job.Revision) },
            }, cancellation);
        }
        catch (ConditionalCheckFailedException) { }
    }

    /// <summary>Fails a job whose lease expired after its last permitted attempt, so it never needs compute again.</summary>
    public async Task Exhaust(BookJob row, CancellationToken cancellation)
    {
        try { await Fail(row, "INFRASTRUCTURE_FAILURE", cancellation, leaseMustExpireBy: Now); }
        catch (CloudException error) when (error.Code == "STATE_CHANGED") { }
    }

    /// <summary>Every non-terminal dispatched job, leased or not. Index reads are eventually consistent; callers confirm each row.</summary>
    public IAsyncEnumerable<BookJob> Active(CancellationToken cancellation) => Recovery("dispatch_state=:active",
        new() { [":active"] = Dispatch() }, cancellation);

    /// <summary>Candidates owed a queue pointer now; <see cref="ReserveDispatch"/> confirms each one against the table.</summary>
    public IAsyncEnumerable<BookJob> Ready(CancellationToken cancellation) => Recovery("dispatch_state=:active AND ready_at<=:now",
        new() { [":active"] = Dispatch(), [":now"] = N(Now) }, cancellation);

    private async IAsyncEnumerable<BookJob> Recovery(string condition, DynamoItem values,
        [System.Runtime.CompilerServices.EnumeratorCancellation] CancellationToken cancellation)
    {
        var request = new QueryRequest
        {
            TableName = table, IndexName = "Recovery", Limit = 100, KeyConditionExpression = condition, ExpressionAttributeValues = values,
        };
        do
        {
            var page = await dynamo.QueryAsync(request, cancellation);
            foreach (var item in page.Items ?? []) yield return Entity(item);
            request.ExclusiveStartKey = page.LastEvaluatedKey;
        } while (request.ExclusiveStartKey is { Count: > 0 });
    }

    /// <summary>The controller state and whether its record exists yet.</summary>
    public async Task<(CapacityControl Control, bool Exists)> LoadControl(CancellationToken cancellation)
    {
        var response = await dynamo.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = ControlKey() }, cancellation);
        if (response.Item is not { Count: > 0 } item) return (CapacityControl.Initial, false);
        var row = CloudDynamo.Item<CapacityControlRecord>(item, BookJson.Storage);
        return (new CapacityControl(row.Paused == true, row.IdleSince ?? 0, row.IdleChecks ?? 0, row.StarvedSince ?? 0,
            row.FailedLaunches ?? 0, row.Revision ?? 0), true);
    }

    /// <summary>Stores a controller decision unless another reconciliation changed the state first; keeps an operator's pause.</summary>
    public async Task<bool> SaveControl(CapacityDecision decision, bool exists, long now, CancellationToken cancellation)
    {
        var next = decision.Control;
        var values = new DynamoItem
        {
            [":idle_since"] = N(next.IdleSince), [":idle_checks"] = N(next.IdleChecks), [":starved_since"] = N(next.StarvedSince),
            [":failed"] = N(next.FailedLaunches), [":target"] = N(decision.Target), [":reason"] = S(decision.Reason), [":now"] = N(now),
            [":next"] = N(next.Revision + 1), [":paused"] = new AttributeValue { BOOL = next.Paused },
        };
        string condition;
        if (exists)
        {
            condition = "revision=:revision";
            values[":revision"] = N(next.Revision);
        }
        else condition = "attribute_not_exists(job_id)";
        try
        {
            await dynamo.UpdateItemAsync(new UpdateItemRequest
            {
                TableName = table, Key = ControlKey(), ConditionExpression = condition,
                UpdateExpression = "SET idle_since=:idle_since, idle_checks=:idle_checks, starved_since=:starved_since, failed_launches=:failed, " +
                    "target=:target, reason=:reason, decided_at=:now, revision=:next, paused=if_not_exists(paused, :paused)",
                ExpressionAttributeValues = values,
            }, cancellation);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    public static bool IsHash(string id) => Hash().IsMatch(id);
    /// <summary>The prefix of every upload and result of one owner in the artifact bucket.</summary>
    public static string FilesPrefix(string owner) => $"books/{owner}/";
    /// <summary>The prefix of the upload and the results of one job of an owner.</summary>
    public static string FilesPrefix(string owner, string jobId) => $"books/{owner}/{jobId}/";
    public static string InputKey(string owner, string jobId) => $"books/{owner}/{jobId}/input.zip";
    public static string InputKey(BookJob job) => InputKey(job.Owner, job.JobId);

    private async Task<bool> Insert(BookJob record, CancellationToken cancellation)
    {
        try
        {
            await dynamo.PutItemAsync(new PutItemRequest
            {
                TableName = table, Item = Record(record), ConditionExpression = "attribute_not_exists(job_id)",
            }, cancellation);
            return true;
        }
        catch (ConditionalCheckFailedException) { return false; }
    }

    private BookJob New(string id, BookJobStatus status, int progress)
    {
        var now = Now;
        return new BookJob
        {
            Owner = Owner, JobId = id, Status = status, Progress = progress, Revision = 0, CreatedAt = now, UpdatedAt = now, Attempts = 0,
            History = [new BookJobEvent(status, now)],
        };
    }

    private static BookUploadDeclaration Validate(JsonElement body)
    {
        BookUploadRequest request;
        try { request = body.Deserialize<BookUploadRequest>(BookJson.Exact) ?? throw new CloudException("INVALID_PARAMETER"); }
        catch (JsonException) { throw new CloudException("INVALID_PARAMETER"); }
        var title = request.Title?.Trim();
        if (string.IsNullOrEmpty(title) || title.EnumerateRunes().Count() > 200) throw new CloudException("INVALID_TITLE");
        var language = request.Language;
        if (language is not ("en" or "fr" or "es" or "de" or "it" or "pl")) throw new CloudException("INVALID_LANGUAGE");
        if (request.SizeBytes is not { } size || size is <= 0 or > ArchiveLimit) throw new CloudException("INPUT_TOO_LARGE", 413);
        var sha = request.Sha256;
        if (sha is null || !Hash().IsMatch(sha)) throw new CloudException("INVALID_CHECKSUM");
        return new BookUploadDeclaration(title, language, size, sha);
    }

    private static BookJob Entity(DynamoItem item) => CloudDynamo.Item<BookJob>(item, BookJson.Storage);
    private static DynamoItem Record(BookJob job) => CloudDynamo.Item(job, BookJson.Storage);
    private static DynamoItem Key(string id) => Key(Owner, id);
    private static DynamoItem Key(string owner, string id) => new() { ["owner"] = S(owner), ["job_id"] = S(id) };
    private static DynamoItem ControlKey() => Key(ControlOwner, ControlId);
    private static AttributeValue S(string value) => new() { S = value };
    private static AttributeValue N(long value) => new() { N = value.ToString(CultureInfo.InvariantCulture) };
    private static AttributeValue Status(BookJobStatus status) => S(BookJson.Name(status));
    private static AttributeValue Dispatch() => S(BookJson.Name(Books.DispatchState.Active));

    [GeneratedRegex(@"\A[0-9a-f]{64}\z")]
    private static partial Regex Hash();
}
