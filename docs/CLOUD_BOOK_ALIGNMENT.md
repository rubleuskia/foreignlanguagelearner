# Cloud book alignment

Implemented for the next operator release; this document does not claim an AWS deployment or
long-book acoustic acceptance. An account with Premium can align its own books within the limits below. Open
Library → + → Audio and text, or Library → + → Add book → Audio and text.

## Files and screen

1. Choose one or several MP3/M4A/WAV files (at most 500) and one UTF-8 TXT or EPUB (10 MB). Several files are joined in the
   natural order of their names (1, 2, 10) and must together narrate the complete text. The app does not accept archives,
   PDF, DOCX, SRT or VTT here.
2. **Create synchronized book** does the rest: it stages persistent copies, packs them into the ZIP the service expects
   (≤2,000,000,000 bytes with text and manifest), uploads it directly to private versioned S3 with a signed length and
   SHA-256, and queues the job. The API independently checks actual S3 size/checksum and pins its VersionId before the job
   can start. Every step is saved, so pressing the button again continues where it stopped, also after a lost response.
3. Progress follows server stages; during the long aligning stage it moves from 35 to 85 % as the engine transcribes its
   windows and aligns its passages. A waiting book shows its place in the queue, and **All alignment servers are busy. Your
   book is #N in the queue.** when every worker is taken; next to the status the app shows the server's estimate of the time
   left (see [queue and estimate](#queue-and-estimate)). After success the app downloads the SHA-256-verified book
   ZIP and opens it in the book wizard for review and import. **Try again** after a failure sends the same files as a new
   request.

The unfinished book lives in Application Support's `CloudAlignment/Drafts/<profile>` directory, excluded from device backup, so
each account sees only its own. An interrupted upload is retried from the staged ZIP; it does not resume individual byte
ranges, so a large book on a slow connection starts again after every break. Starting another book clears the draft, not remote jobs.

## Limits

| Who | Limit | Answer |
| --- | --- | --- |
| account without Premium | own files are not aligned | `403 PREMIUM_REQUIRED` at create and at start |
| Premium | `premiumAlignmentHours` (20) hours of audio per UTC month | `403 ALIGNMENT_HOURS_LIMIT` at create and at start once the month is used up; a job fails with the same code when its book is longer than the hours left |
| Premium | one queued or running alignment at a time | `409 ALIGNMENT_IN_PROGRESS` |
| Premium | `alignmentDailyLimit` (10) new requests per UTC day | `429 ALIGNMENT_DAILY_LIMIT` |
| Premium | `premiumStorageGigabytes` (10) GB of own books in the cloud, uploads and results together | `403 STORAGE_LIMIT_REACHED` at create, before the upload |
| every account | `downloadDailyGigabytes` (5) GB of results and catalog books per UTC day | `429 DOWNLOAD_LIMIT_REACHED` at `…/result` |

The operator has no limits. An account without Premium is refused when the draft is created, before anything is uploaded. The job
returns the request's idempotency key as `personal_book_id`, the id of the book in the app; the app imports such a result without asking
for Premium again.

**Storage.** Files are never removed by age ([decision](../knowledgebase/decisions/2026-12-29-book-files-in-s3-have-no-expiry.md)), so the
cloud storage of one person is limited instead ([decision](../knowledgebase/decisions/2026-12-29-own-books-in-the-cloud-are-limited-to-10-gb-a-person.md)).
A job holds the declared size of its upload from the moment it is created and the size of its result once it has one (`stored_bytes` of the
job); a job that failed or was never uploaded holds its upload until it is deleted. A new job is refused when the storage used plus its
declared size is over the limit; the result is stored on top, so the storage may pass the limit by the last book's result.
`DELETE /v1/book-alignments/{id}` removes the job and every version of its files and frees the storage; it works without Premium, is
refused with `409 ALIGNMENT_IN_PROGRESS` while the job waits for a worker or is aligned, and may be repeated after a failure. The book
stays on the devices that have it; it can no longer be downloaded to another one. Deleting frees storage only: the audio hours of the month
and the place among the books of the day stay used (kept in the account table as `alignmentmonth:{yyyy-MM}:{trial key}` and
`alignmentday:{UTC day}:{trial key}`, which expire after their period), and the same holds when the account is deleted and created again.
`GET /v1/book-alignments/usage` answers `{audio_seconds: {limit, used}, jobs_today: {limit, used}, storage_bytes: {limit, used},
hours_reset_at}` for the Premium page; without Premium the limits are those Premium gives, and the storage is what the cloud still holds.
When an upload does not fit, the apps list the books in the cloud by size and offer to delete one.
On Android this is the page "Books in the cloud" (`CloudStorageSheet`): it opens from "Manage cloud storage" on the Premium page and under
the error "Your cloud storage is full…" of this screen, and asks before every deletion; after one the learner presses the same button of the
screen again and the same request is sent. Deleting the request the screen is working on keeps the chosen files and starts a new request
with a new key.

### Books in the cloud in the app

The sheet "Books in the cloud" (iOS: `CloudStorageView`, `CloudStorageModel`) lists the person's jobs from `GET /v1/book-alignments`,
largest `stored_bytes` first, with what is used of the storage above the list. Each book has "Delete from cloud"; the confirmation
"Delete this book from the cloud?" says that the book stays on this device, can no longer be downloaded to another one and that its hours
are not returned. A book that waits or is being synchronized answers "A book that is being synchronized cannot be deleted yet." and
stays in the list. Deleting never touches the library on the device. The sheet opens from "Manage cloud storage" on the Premium page,
with and without Premium, and from the screen "Audio and text" when the storage is full.

When creating a book answers `403 STORAGE_LIMIT_REACHED`, the screen "Audio and text" shows "Your cloud storage is full. Delete a book
from the cloud to upload a new one." with "Manage cloud storage" under it; the chosen files and the packed ZIP stay staged, so after a
deletion "Create synchronized book" sends the same request again. If the deleted job was the one of the open draft, the draft keeps its
files and becomes a new request.

**Hours are strict.** Audio length is known only after the worker decodes the files, so a job is queued with the seconds left in the
person's month (`audio_seconds_limit`), and the worker fails a longer book with `ALIGNMENT_HOURS_LIMIT` right after decoding, before
the long stage. A failed alignment uses no hours. Hours belong to the month in which the job was queued.

**A catalog book is not aligned again.** Before packing, the app sends the SHA-256 of each chosen audio file to
`POST /v1/catalog/recognize` ([catalog](CATALOG.md#recognizing-a-catalog-book-among-own-files)); for a recognized book it uploads nothing
and opens the book in the catalog. A failed request does not hold the learner back, because the worker compares the uploaded files
itself: such a job ends as `failed` with `error_code: "CATALOG_BOOK"` and `catalog_book_id`, before decoding, and uses no hours.

**Size.** The archive may be up to `BookRepository.ArchiveLimit` (2,000,000,000 bytes), the worker's own bound, the same as for catalog
media. There is no smaller limit for uploads: 20 hours of MP3 are 0.6 to 1.2 GB, so the hours bound a book before its size does.

**Downloads.** `GET …/result` adds the size of the archive it signs to the person's day (`downloadday:{UTC day}:{trial key}` in the
account table, removed by TTL after two days) and refuses once the day has reached the budget. A download is admitted while the day is
under the budget, so one book of any size passes. Premium is counted too; the operator is not. The budget counts signed addresses, not
transferred bytes: an address works for 15 minutes.

## API (Cognito account JWT)

| Method | Path | Behavior |
| --- | --- | --- |
| POST | `/v1/book-alignments` | UUID Idempotency-Key, title/language/size_bytes/sha256; durable draft; checks Premium, the day, the hours and the storage |
| GET | `/v1/book-alignments` | Owner-scoped request page, optional cursor |
| GET | `/v1/book-alignments/usage` | What the person has used of the hours, the books of the day and the storage |
| GET | `/v1/book-alignments/{id}` | Status, stage progress, attempts, timestamps, safe error code, queue place and estimate, `stored_bytes` |
| DELETE | `/v1/book-alignments/{id}` | Delete the job and every version of its files from the cloud; `{"deleted": true}` |
| POST | `/v1/book-alignments/{id}/upload` | Renew signed ZIP PUT (15 minutes) |
| POST | `/v1/book-alignments/{id}/complete` | Validate uploaded S3 version; never starts processing |
| POST | `/v1/book-alignments/{id}/start` | Check Premium and the limits and idempotently queue a validated input |
| GET | `/v1/book-alignments/{id}/result` | Version-pinned signed book ZIP, the `headers` to send with it ([the download address](BOOK_LIBRARY.md#the-download-address)) and bytes/SHA-256; 410 when removed; counted against the daily download budget |

The server derives the owner from the token: `user-{trial key}` for an account, `system` for the operator and the shared
catalog imports. Neither owner nor arbitrary S3 URLs/keys are accepted from clients. DynamoDB partitions and S3 keys are
separate per owner, so an account cannot read, start or download another person's job, and neither can the operator through
this API.

## Queue and estimate

The job views (`GET` and `POST …/start` of `/v1/book-alignments`, the list, and the operator's catalog import status) add
three optional fields while a job is owed compute:

| Field | When | Meaning |
| --- | --- | --- |
| `queue_position` | waiting (`queued`, or between attempts) | place among the waiting jobs, 1 = next to start |
| `workers_busy` | waiting | every slot of `BOOK_WORKER_LIMIT` runs another book |
| `remaining_seconds` | waiting or running | estimated seconds until the result, waiting included |

`BookEstimate` (`backend/dotnet/ForeignLanguageLearner.Books/BookEstimate.cs`) is the one place of the time model: **7 s +
0.19 × audio length** on the 8 vCPU worker. The fixed part and the shares come from the earlier 2 vCPU / 8 GiB task, where
390 catalog books took **7 s + 0.44 × audio length** from the start of the download to publication
(0.42–0.45, r = 0.99): about 5 % preparing, 90 % aligning, 5 % packaging. The audio length is the one the worker decoded
(stored as `audio_seconds` when alignment starts), else the catalog's `audio_length`, else the upload size read at 64 kbit/s.
A running job's estimate is what the model leaves after the time since its claim (`claimed_at`); while aligning, the pace
observed since the stage began takes over in proportion to the stage's progress. A waiting job is simulated: running jobs
hold their slots until their estimate, a slot without a running job costs a 3-minute task start, and the waiting jobs ahead
(ordered by when they entered `queued`) take the earliest free slot. SQS does not keep strict order, so the place is
approximate. Change the coefficients there when the task size changes.

Larger tasks were measured on 2026-12-23 and 2026-12-24 with one book, «Sny i kamienie» (3:08:55, one mp3), on the same
worker image, one book per task (`--parallel 1`, so the engine uses every vCPU). Costs are at the eu-north-1 Fargate
prices ($0.0445 per vCPU-hour, $0.0049 per GB-hour):

| Task | Time | × audio | Speed-up | Cost of the book |
| --- | --- | --- | --- | --- |
| 2 vCPU / 8 GB | ≈ 5000 s (from the model above) | 0.44 | 1× | ≈ $0.18 |
| 4 vCPU / 8 GB | 2744 s | 0.24 | 1.8× | ≈ $0.17 |
| 8 vCPU / 16 GB | 2113 s | 0.19 | 2.4× | ≈ $0.26 |
| 16 vCPU / 32 GB | 2336 s | 0.21 | 2.1× | ≈ $0.56 |

The worker runs on 8 vCPU (decision of 2026-12-24): 4 vCPU are cheapest per book, but 8 vCPU cut the wait for a long book
more than twice; past 8 vCPU one engine process does not get faster, because
transcription windows and passages are processed one after another. More vCPU pay off only with parallel passages
(`FUTURE_IMPROVEMENTS.md`). A single Fargate task has at most 16 vCPU; the project's vCPU quota (32) bounds all tasks
together, so 4 workers × 8 vCPU fill it.

Aligning progress comes from the engine log: `guided.py` prints `Transcribed window i/n` and then `Aligned passage i/n` to
stderr, the worker reads them (`AlignmentProgress`) and stores at most one new percentage every 15 s. Transcription and
passages count as half of the stage each (`TranscriptionShare`, not measured separately yet).

## Worker, durability and concurrency

The job table is authoritative. Its stream is an outbox to standard SQS; a sparse Recovery index
and a once-per-minute dispatcher replay queued jobs and expired worker leases even after a missed
stream event. Every send first takes a conditional dispatch reservation on the job: it moves the
index key `ready_at` to now + 30 minutes only if the job is dispatched, unleased, has attempts left
and is due. So the stream and the replay send one pointer between them on a cold start, and a job
waiting behind a long book gets another pointer only every 30 minutes, not every minute. A failed
send and a pointer dropped by a paused worker give the reservation back, so the next replay sends
at once; any other loss is covered when the window ends. The stream consumers react only to
transitions into `queued`, not to reservation writes. SQS deliveries may still duplicate. Conditional revision/lease-token writes allow one
worker to claim a job and fence late output after recovery. The worker acknowledges the message
after obtaining its durable lease; heartbeats refresh that lease every ≤20 seconds during compute.
Recovery is independent of SQS's maximum visibility period. Infrastructure failures retry up to
three claimed attempts; deterministic input/alignment errors become terminal with a safe code.

One ECS Fargate service runs up to `bookWorkerLimit` workers (CDK context, default 1, 1..10; Lambda env
`BOOK_WORKER_LIMIT`; Cloud Control may set it), each processing one book at a time (8 vCPU, 16 GiB, 40 GiB ephemeral
storage). It stays at 1 until the App Store release and becomes 4 then (4 × 8 vCPU = the Fargate quota of 32) (see the production checklist). It scales to zero:
the service is deployed and idles at desired count 0. The `BookScale` Lambda (reserved concurrency 1, so decisions are
serialized) is the only actuator and sets the desired count from 0 up to the limit. It is woken by queued-job stream records and by the
once-per-minute recovery schedule, and decides from durable DynamoDB state (every active job in the
Recovery index, each confirmed by a strongly consistent read), never from SQS depth:

- each live lease keeps a worker; runnable work with admission open wakes one more worker per job, up to the limit
  less any foreign task in the cluster; when jobs end, the count drops to the leases at once (ECS stops the idle,
  unprotected task, never one holding a job);
- with no runnable work or lease, two idle reconciliations at least a minute apart stop it;
- free slots that see no new claim (`claimed_at`) within 15 minutes count as a failed launch; after three the controller
  launches no more tasks (StarvedDemand alarm), keeping the running ones, until a worker claims a job again or a Cloud
  Control resume resets the counter;
- a job whose lease expired after its third attempt is failed without compute;
- any other task in the worker cluster (the operator one-shot workflow, which stays closed to new
  jobs in operator mode) occupies a slot of the limit.
- while no worker task exists or is wanted and no job is runnable or leased, it deletes queue
  pointers to terminal jobs (a re-sent copy or SQS duplicate the worker never polled) and releases every other message,
  so a stale copy neither ages in the queue forever nor starts Fargate.

The worker sets ECS task scale-in protection (10-minute expiry, renewed with the lease heartbeat)
before it can receive a message and clears it when idle, so scale-in never interrupts a claimed job.
A durable `paused` flag in the control item (`owner=control`, `job_id=book-worker`) stops new
claims; Cloud Control sets it before deploying, waits for zero tasks, forces the service back to
zero if CloudFormation rolls back, and resumes admission only after a verified deployment.
Alarms: idle compute for five minutes, starved demand for 20 minutes, more worker tasks than the limit,
and a silent controller. The plan this was built from is kept as a [historical record](DOTNET_AWS_DEPLOYMENT_PLAN.md).
API/dispatch errors, queue age, DLQ messages and table throttles raise operational alarms.

The worker independently checks pinned ZIP bytes and SHA-256; rejects unsafe/duplicate paths,
symlinks, encrypted archives, >1,000 entries or >1 GB expanded input. (Catalog imports, which the worker
stages itself, allow 2,000,000,000 bytes of input; see [catalog long books](CATALOG.md#long-books).) It prepares EPUB text,
validates audio with FFprobe, normalizes tracks, joins them in the manifest's client-selected
order, and creates one M4A timeline. Guided multilingual base alignment produces subtitles and
word timings. It decodes the timeline once to a raw 16 kHz PCM file in the job's scratch directory,
transcribes it in windows of at most 20 minutes, locates matching passages (longest common subsequence up to 40,000
words, otherwise split first at words that occur once in both the text and the transcription) and aligns
each ≤3-minute passage read from that file, so memory does not grow with the length of the book. Cue/word validation precedes publication of an importable single-track book ZIP.
ML runs in a child process so losing the lease or stopping the service terminates inference.
There is no five-minute, one-hour or legacy watchdog duration admission limit on this path.
Finite container disk and model limitations still apply (a 50 h book needs about 21 GB of the 40 GiB and
about a day); alignment quality requires review.

S3 artifacts (uploads, results and staged catalog sources) do not expire: the bucket's only lifecycle rule drops the parts of
an upload that was never completed, and a result is downloadable whatever its age. An account's files are erased, with every
version, when the account is deleted. Database request/history records are retained, encrypted and
protected by PITR/deletion protection. Files are not added automatically to the curated catalog.
The legacy pilot's Step Functions/resources are retained to avoid destructive migration, but its
operator `/v1/alignments` routes are removed. Public-test and paid v2 contracts remain unchanged.

## Release and validation

Build a **new immutable worker image containing these modules**. The old pilot digest does not
contain this queue consumer. Cloud Control reads the digest-bound ECR configuration and requires
the `book-queue-v1` contract, Linux/amd64, the supported entrypoint and a source-revision label.
It checks readiness, the exported release before building assets, and existing prepared plans
again before CDK deployment. A legacy-only release can still use its legacy image for rollback.

Use the `alignment-image` command of `ForeignLanguageLearner.Release` to build a replacement.
It stamps the image with its contracts and source revision and runs the C# worker entrypoint with
networking disabled to read its supported contracts. The build report records provenance.
Publishing requires a clean
checkout; a local-only dirty build remains available for development. A manual image-matched benchmark report is no longer a deployment prerequisite;
automated digest-bound measurement and quality acceptance are deferred to the release pipeline.
Read checks additionally need `ecr:BatchGetImage` and `ecr:GetDownloadUrlForLayer`; the panel does
not change IAM or publish images automatically.

After a failed mixed deployment, inspect both stacks separately. `UPDATE_ROLLBACK_COMPLETE` means
the alignment update rolled back; the earlier API stack can already be on the newer release.
Fix the image settings and prepare a fresh plan against that actual baseline.
Do not reuse a consumed plan or run rollback-recovery commands on an already completed rollback.

Use the normal verified-release Cloud Control preparation/diff/deploy
workflow for the operator stacks in eu-north-1, then build iOS. No manual benchmark report blocks deployment; deployment does not prove
that arbitrary long books or six languages have passed acoustic review. Run representative long
single/multi-track TXT/EPUB jobs, process-loss/recovery and authenticated API acceptance against the
new image before announcing production readiness. Do not substitute the fake-engine tests for it.

Local validation uses the backend moto suite, ZIP/lease/outbox tests, FFmpeg pipeline smoke with
306-second audio and a fake ML engine, CDK assertions, iOS unit tests and wizard relaunch UI test.
No deployment, image publication, release tag, Cognito change or AWS resource creation is included.
