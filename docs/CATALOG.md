# Operator discovery catalog

Status: current reference; the catalog is deployed and its metadata is refreshed weekly. [Delivery and remaining acceptance](#delivery-and-remaining-acceptance) is the record of the first implementation (2026-11-16), written before any deployment.

## API and storage

Two routes need no sign-in, so a guest sees what the catalog has. They return the metadata of the books an account may take (the ones with a
finished result); an unprepared or unknown book answers `404`. There is no import or download without an account:

- `GET /v1/catalog/public-books`: a page like `GET /v1/catalog/books` for an ordinary account.
- `GET /v1/catalog/public-books/{id}`: metadata and original chapter names.

They share the request rate of [the operator API](OPERATOR_CLOUD.md#capacity). Cloud Control refuses to deploy any other route without the JWT
authorizer (`ControlDeployment.PublicRoutes`).

Every signed-in account may use the other catalog routes; a refresh needs the operator role, and an import takes one of
the person's free places or of the books of a Premium month ([catalog books and Premium](OPERATOR_CLOUD.md#what-is-included)):

- `GET /v1/catalog/books`: paginated public metadata, opaque generation/id cursor.
- `GET /v1/catalog/books/{id}`: metadata and original chapter names.
- `POST /v1/catalog/refresh`: create/join the shared refresh job; poll through the existing book-job status API. The same shared job is also admitted every Monday at 03:00 UTC by an EventBridge rule on the dispatcher, and by the worker when a catalog import fails with `SOURCE_UNAVAILABLE` or `SOURCE_CHANGED` (at most once per six hours after the previous refresh finished).
- `POST /v1/catalog/books/{id}/import`: create/join the deterministic shared source-version/pipeline job, or regenerate a missing/failed result, for the operator; other accounts only get a finished result.
- `GET /v1/catalog/books/{id}/import`: current source-version job, or `{job:null}` if absent.
- `POST /v1/catalog/recognize` `{"audio_sha256": ["<64 hex>", …]}` (1 to 500): `{"book": <catalog book> | null}`, the prepared book that the
  learner's own audio files are. See [Recognizing a catalog book among own files](#recognizing-a-catalog-book-among-own-files).
- Existing `GET /v1/book-alignments/{id}` and `/result` provide status/progress and version-pinned result download.

Every book of an answer has `takesPlace`: whether adding it counts in a limit. It is false for a work shorter than `shortWorkMinutes`; the apps
do not compute it. The first page of both lists (no `cursor`) also brings, and later pages have `null` in:

- `popular`: the catalog ids offered first, best first. They come from the setting `popularBooks` (CDK context, Lambda env `POPULAR_BOOKS`, up to
  40 ids; the default is `OperatorOptions.DefaultPopularBooks`) and not from the catalog, whose generations are replaced every week. An id that is not
  in the active generation with a finished result is left out and logged as `popular_books_missing`.
- `plan`: `{freeBooks, shortWorkMinutes}`, so that a guest can be told the offer before signing in.

The Books catalog table stores complete metadata generations and one active pointer. Failed refreshes do not replace the current generation. Publishing the pointer transactionally checks the refresh job lease, preventing a stale worker from publishing. Source versions include text/audio resource validators (URL, ETag, Last-Modified, length; no Last-Modified for a file without an ETag, which the provider generates per request); refresh downloads metadata and HEAD responses only.

Source downloads accept only provider-pinned HTTPS API/media paths, including redirects. Download counts are bounded even when Content-Length is absent. Catalog inputs have their own bounds (see [Long books](#long-books)): at most 2,000,000,000 bytes of staged source media and 500 source tracks; a book with more than 100 tracks is packaged in at most 100 chapters, the importers' limit, by joining neighbouring tracks. Invalid or changed upstream files receive safe error codes. Shared source objects use the temporary artifact bucket's 30-day lifecycle. Prepared results live at `library/catalog-results/<job>/<lease>/book.book.zip` in the independent retained library bucket. Result pointers are version-pinned and worker success writes remain fenced by the durable lease.

A refresh request and import requests use the existing single worker and queue/outbox/recovery mechanisms. Existing local upload alignment remains supported. Refresh is not a bulk audiobook download.

Tracks keep the provider's order, except that a file listed twice is taken once and the few files known to be out of the order of the
text are moved (`WolneLekturySource.MisplacedTracks`): alignment needs the audio in the order of the text, and a misplaced chapter
longer than 180 seconds fails the book with `INSUFFICIENT_ANCHORS`.

A book whose recording does not narrate its text is kept out by its slug (`WolneLekturySource.Withdrawn`), so a refresh does not bring it
back. To withdraw a book at once, add the slug and delete its record from the active generation; its prepared result stays in the library bucket.

## App and book format

Catalog combines provider metadata with the existing prepared library titles. It does not reconcile editions by title. Default shelves show root works, with nested works reachable through collections and global search. Provider genres remain available while broad genre memberships determine shelves.

The Catalog tab replaces the dedicated Practice tab; dictionary-based learning remains.
The Dictionary toolbar opens the existing Practice screen, including listening practice,
saved rounds, round setup and cooldown settings. A book detail presents chapters, an excerpt when provided, source links, and import/status controls. Pending requests persist locally. While the app stays active after a request, successful results are downloaded and committed using the checked importer and source identity. After reopening or suspending the app, ready requests remain available for explicit download. Duplicate local imports preserve the existing book and progress.

Catalog metadata is cached on device between launches. Opening the tab displays the saved
catalog first and refreshes metadata older than one hour in the background. Refresh and
pull-to-refresh bypass that interval. On a first load, pages appear as they arrive; searching
the whole catalog is complete when loading finishes. Ready-to-download library metadata
loads independently so it does not wait for all provider pages. A failed refresh preserves
the last complete snapshot, and partial pagination never replaces that disk snapshot.
The cache contains shared book metadata only, with no access tokens or signed download URLs,
and is scoped to the configured API. Import requests and user progress remain separate.

Catalog screens share one navigation path with stable request-list, genre and book-ID routes.
Selecting an import request opens its book details and keeps the requests list in the back
path, including while background polling updates statuses.

The client downloads prepared archives through the shared BookDownloadService used by the
built-in library. S3 global and Stockholm regional signed URLs are accepted without rewriting
the signature; redirects remain restricted to supported S3 destinations. Size and SHA-256
are verified before handing an owned ZIP to the importer. Client download fixes need a new
iOS build; existing completed alignment results can be reused.

The provider worker aligns the full text/audio timeline, preserves the original audio chapter boundaries, and projects each aligned word once onto a chapter-local clock. Boundary clipping/empty narration chapters are marked for review. Each timed chapter has separate audio, subtitles, word-timing JSON and its original title. Publisher notices are separated from narrated TXT and retained in `provenance.json`; original EPUBs and available covers are retained in packages. Local book details expose retained source/attribution notices. Read/review uncertain timings before claiming acoustic quality.

## Long books

Before 2026-12-23 the worker rejected 160 of the 1,565 catalog books: all of them have more than 100 MB of
MP3 (`INPUT_TOO_LARGE`), and four of them also more than 100 tracks (`TRACK_LIMIT_EXCEEDED`: *Wesele* 107,
*Pieśń o Rolandzie* 291, *Don Kichot z La Manchy* 124, *Hrabia Monte Christo* 116). Together they hold
1,484 hours of audio; the longest, *Hrabia Monte Christo*, runs 50.7 h (1.47 GB at 64 kbit/s, 116 tracks).
The list is `.cloud-control/catalog-queue/too-large.json` in the main checkout (not in Git).

What changed so every one of them fits:

- **Input size.** A catalog import is staged by the worker itself from provider-pinned media, never
  sent by a client. Its bound is `BookRepository.ArchiveLimit` (2,000,000,000 bytes), since 2026-12-25 the same as for
  own uploads; the expanded archive may hold 100 MB more for text and cover. The staged ZIP is
  stored, not deflated (MP3 does not compress).
- **Tracks and chapters.** The worker accepts up to 500 source tracks for catalog imports, as for uploads.
  The iOS and Android importers accept at most 100 chapters, so above 100 tracks consecutive tracks are
  joined into equal runs of ⌈tracks / 100⌉ (the last run may be shorter); the chapter title lists the track
  titles separated by " / ". No track is split, dropped or truncated. Books with ≤100 tracks are unchanged.
  The catalog details screen still lists the original tracks.
- **Memory.** Guided alignment no longer holds the whole book. The aligner decodes the audio once to a raw
  16 kHz PCM file next to the job, transcribes it in windows of at most 20 minutes and aligns each ≤3-minute
  passage from that file. Only the transcribed words stay in memory, so peak memory is set by the window,
  not by the length of the book (measurements below).
- **Matching.** Passages are located by a longest common subsequence of the words of the text and of the transcription
  (`guided.common_subsequence`, memory bounded by halving). Until 2027-01-01 `difflib` did it, which takes the longest equal run first:
  in verse with a refrain that run could join one stanza of the text to another one heard, and the highlight then lagged by more than a minute.
  The time grows with the product of the lengths (1.6 s for 20,000 words, 6 s for 40,000 on a laptop), so a book of more than 40,000 words is
  first split at words that occur once in both the text and the transcription (patience matching).
- **Credits.** When the last words of the text were recognized, the last passage ends one second after them and not with the recording.

The worker task had 2 vCPU, 8 GiB and 40 GiB of ephemeral storage when these figures were taken; it runs on 8 vCPU and
16 GiB since 2026-12-24 (`CLOUD_BOOK_ALIGNMENT.md`).

| Resource for the 50.7 h book | Estimate |
| --- | --- |
| Aligner (Python) memory | ≈1.7 GiB, the peak of transcribing one 20-minute window, whatever the book length (measured below) |
| Worker (.NET) memory while reading the result | ≈2.1 GiB, measured on a synthetic 460,000-word alignment (88 MB engine output, 215 MB `alignment.json`) |
| Disk | ≈21 GB of 40 GiB: source MP3 + staged ZIP + extracted inputs (3 × 1.47 GB), per-track WAV and raw PCM (2 × 5.8 GB), whole-book M4A, chapter M4A and result ZIP (3 × ≈1.5 GB), alignment JSON |
| Run time | ≈23 h at the observed 0.45 × real time |
| Result ZIP | ≈1.5 GB, under the apps' 4 GiB download and 2 GiB per-audio limits |

Local measurement, 2026-12-23 (Apple silicon laptop, stable-ts 2.19.1, multilingual base on CPU, the first
chapters of *Lalka* from Wolne Lektury; peak RSS of the aligner process):

| Audio | Before: whole book in memory | After: 20-minute windows |
| --- | ---: | ---: |
| 1.05 h, 8,023 words | 1,438 MiB | 1,417 MiB |
| 2.78 h, 21,581 words | 1,755 MiB | 1,688 MiB |
| one 1,200 s window alone, at 0 s / at 8,000 s | — | 1,725 / 1,686 MiB |

Before, memory grew by about 183 MiB per hour of audio, so a 50.7 h book would have needed about 10 GiB and
more than 8 GiB from roughly 38 h. After, the peak is the transcription of one window (repeating 300 passage
alignments does not grow memory), so every book stays near 1.7 GiB. Both versions aligned every word of the
text (the old one also produced two engine duplicates that the worker removes).

On Fargate (v0.0.1-backend.438, 2026-12-23) *Wesele* — 3.94 h of audio in 107 tracks — took 89 minutes
from submission to `succeeded_with_review` (0.38 × audio length, including download and packaging). The
107 tracks became 54 chapters, each with word timings (23,522 words); the result package is 124 MB. The
service's `MemoryUtilization` peaked at 17.8 % of 8 GiB (about 1.4 GiB) and CPU averaged 80 % (peak 93 %).
Peak disk is not recorded: the cluster has no Container Insights. The memory and time of a book of tens of
hours (for example *Hrabia Monte Christo*, 50.7 h) still have to be recorded when the queue reaches it.

The whole-book `subtitles.srt` the aligner writes must stay under 10 MB (`OUTPUT_TOO_LARGE`); for a 50 h
Polish book it is estimated at about 7 MB. In chapter mode only per-chapter subtitles are packaged.

### Running the 160 long books

- **Time.** 1,484 h × 0.45 ≈ 670 worker hours ≈ 28 days on the single worker, after the 1,405 short
  books (313 h ≈ 141 worker hours ≈ 6 days) already in the queue.
- **Cost.** 2 vCPU + 8 GiB in eu-north-1 cost $0.1282 per task-hour (on-demand rates recorded on
  2026-11-10 in [the audio pilot benchmark](AUDIO_PILOT_BENCHMARK.md)); the 20 GiB of ephemeral storage above
  the free 20 GiB add about $0.002 and the public IPv4 address $0.005 per hour. About $0.135 per hour gives
  **≈$90** for the long books (≈$19 for the short ones). S3 adds about 43 GB of cached sources (kept, no
  lifecycle expiry since 2026-12-29) and about 43 GB of results in the library bucket, around $1 a month each. Check current prices
  before relying on these figures.
- **Order and deployments.** The queue runner submits books shortest first, so long books come last. Cloud
  Control pauses admission and waits for the worker to finish its current book before a deployment, which
  can now take up to a day; deploy between long books.
- **Retries.** A failed attempt restarts the book from the beginning; an infrastructure failure on the third
  attempt fails the job with `INFRASTRUCTURE_FAILURE`.

## Recognizing a catalog book among own files

The provider's recordings can be downloaded from its site and brought as an own book. `CatalogRecognition` recognizes them by the SHA-256
of each audio file, exactly as the provider serves it ([decision](../knowledgebase/decisions/2026-12-26-own-audio-that-is-a-catalog-book-is-recognized-by-its-files.md)).

- **Index.** The catalog table holds one record per provider audio file: `generation=tracks`, `id={SHA-256}`, `books` (a string set of
  catalog ids, since a collection and its parts share files). It is not part of a generation and survives refreshes: an older file of a
  book is still that book.
- **Who writes it.** The worker, when it finishes a catalog import, from the files it staged. For books whose result was published
  another way (the local run, everything prepared before this code) the operator runs
  `catalog-index --table <BooksCatalog table> --jobs-table <BooksRequests table> --library-bucket <library bucket>`: it reads
  `provenance.json` out of each published archive with ranged requests (about 0.5 MB a book, the archive is not downloaded) and records
  the `audio/…` hashes. It is safe to repeat and must be repeated after a local `catalog-publish`.
- **The rule.** More than half of the given files belong to one book that is in the published generation and has a finished import.
  Among several such books: the most files in common, then the closest number of tracks, then the id.
- **Where it is asked.** The app, before packing own files for [cloud alignment](CLOUD_BOOK_ALIGNMENT.md), through
  `POST /v1/catalog/recognize`; and the worker for every upload job, right after unpacking. The worker's answer is the one that counts.

An audio file is one track: for a chosen ZIP of tracks the app hashes every track inside, in playing order, not the archive, the same
files the worker sees after unpacking. Re-encoded, cut or retagged files are not recognized.

## Local bulk alignment

New catalog books are added with their alignment already prepared: align locally, publish, then offer the book to users.
Cloud alignment is meant for users' own uploads only. The weekly metadata refresh can still bring in new or changed books
without a result; they need a local run first. The server enforces it: ordinary accounts do not see unprepared books in
`GET /v1/catalog/books` (so their pages may be shorter), and importing one answers `409 BOOK_NOT_PREPARED`, takes no free
place and queues nothing. Only the operator can start cloud alignment of a catalog book.

Bulk alignment of the catalog runs on a development Mac, not on Fargate. The `ForeignLanguageLearner.BookWorker`
entry point has two local commands that reuse the worker's pipeline (`CatalogStaging` downloads from the provider,
`BookMedia` aligns and packages) without the queue, job table, source cache or buckets:

```sh
eval "$(aws configure export-credentials --profile default --format env)"   # the .NET SDK cannot read `aws login` itself
dotnet run --project backend/dotnet/ForeignLanguageLearner.BookWorker -- catalog-export \
  --table <BooksCatalog table> --output catalog.json
FLL_ALIGNMENT_PYTHON=tools/subtitle-aligner/.venv/bin/python \
dotnet run -c Release --project backend/dotnet/ForeignLanguageLearner.BookWorker -- catalog-align \
  --catalog catalog.json [--ids ids.txt] --output results [--model-dir ~/.cache/whisper] [--parallel 4]
```

`catalog-export` is the only AWS call: it saves the active catalog generation once. `catalog-align` then works
offline, in `--ids` order when given, and writes `results/<book id>/book.book.zip` with `result.json` (source
version, review flag, bytes, SHA-256, seconds) and one line per event to `results/log.jsonl`. The archive is
written last, so a rerun skips finished books and retries failed ones. Every failure, of alignment or of
publishing, is also appended to `results/failures.jsonl` (stage, book, error, time): the list to work through
once the run is over. Entries stay; a book that later succeeds has its archive or `published.json`. A failed book keeps its engine output, normalized transcript and stack trace (no audio) in
`results/_failed/<id>/`.

Two failure causes found by the run are fixed in the shared pipeline (cloud worker too): stable-ts merges a
free-standing ASCII hyphen into the next word's record (" - cztery"), which failed `BookTimings.EncodeWords` after a
complete alignment, so `AlignmentWordRepair.SplitMergedWords` now splits a record holding one spoken token plus
punctuation, or a run of punctuation alone (" - .", " ( ”"), keeping the record's times on the spoken (or first) token and
giving the other tokens zero duration at the record's edge (listed under `engine_split_words`); and the
provider generates the EPUB of a text-only book per request with no ETag and the request time as Last-Modified, so
`WolneLekturySource.Download` checks such files by length instead of Last-Modified, which always reported
`SOURCE_CHANGED`. Two more followed: a media download had the 15-second request deadline for the whole body, so a
long book's mp3 (90 MB and more) failed when four books downloaded at once; the deadline now covers the response
headers, the body may pause at most 60 seconds between reads, and a dropped or stalled download is retried up to
three times with a fresh file. And a word starting up to a millisecond before the previous word's end (engine
rounding, accepted by the whole-millisecond validation) failed `EncodeWords`; it now starts at the previous end.
The same rounding at a guided passage boundary failed the whole-millisecond validation itself: the engine put an
instant last word a fraction of a millisecond past its passage's audio range, which rounded past the start of the next
passage's first word. `guided.align_passages` clamps every passage's times to its own range.
Audio that does not narrate the text is deferred, see `FUTURE_IMPROVEMENTS.md`. Parallel model processes split the CPU
threads equally.

Measured on 2026-12-23 on an Apple M5 Pro (18 cores, 24 GB), CPU inference, Whisper base: a 25-minute book took
77 seconds with one process (about 0.05 of the audio length, about nine times faster than the 2-vCPU Fargate task),
peak 1.4 GB.

`catalog-cut-text --results results --output repaired` repairs the finished books whose recording lacks a piece of the text
(`CatalogTextCuts.Known`, [the triage](BOOK_TIMINGS_2026-12-31.md)): it cuts the piece, aligns that chapter again with its own audio and
writes the archive and `result.json` to the other directory. It changes neither `results` nor anything in AWS.

`catalog-publish --catalog catalog.json --results results --jobs-table <BooksRequests table> --library-bucket <library bucket>`
makes finished local books visible to the app. It verifies each archive against `result.json` and the catalog's
source version, uploads it to `library/catalog-results/<job>/local-<sha>/book.book.zip` in the versioned library
bucket and records the book's deterministic import job (`CatalogApi.ImportJobId`) directly as `succeeded` or
`succeeded_with_review` with that version-pinned result (`BookRepository.RecordLocalResult`). The row is never
written as `queued`, so the stream outbox, dispatcher and capacity controller see no runnable work and Fargate
stays at zero. Books whose cloud job is active or already succeeded are skipped; a failed one is replaced. A
`published.json` marks a published book, so the command can run repeatedly next to `catalog-align`.
Run it with `AWS_PROFILE` set to a profile whose `credential_process` is
`aws configure export-credentials --profile default --format process`, not with keys exported once by `eval`. The SDK
refreshes a process profile itself, while exported keys expire after about 15 minutes, which is less than the upload of
a 1 GB archive takes from a home connection. A book with long passages of text that the audio does not contain is
held back: `held` in the output and `held.json` next to the archive, see [evals](EVALS.md#book-timings). Archives over 64 MB go up as a multipart upload (`ArchiveUpload`), and a part
that fails is retried alone. Verified on
2026-12-23: the API returned the job as `succeeded_with_review`, `/result` served a signed URL whose download
matched the SHA-256, and the worker service stayed at 0/0.

## Delivery and remaining acceptance

A new digest-pinned image must declare `catalog-chapters-v1` as well as the existing book queue contract. The image builder and Cloud Control checks reject an older book-only worker. Build/publish an immutable image from a clean committed source and complete the normal verified-release/Cloud Control preparation, review and deployment workflow in eu-north-1. Do not manually overwrite running functions or deploy API routes against the old worker image.

After deployment, invoke the refresh endpoint once and verify the resulting metadata count. No source media will be fetched until import requests are submitted. Exercise one real short book, a multi-chapter book, duplicate concurrent requests, process-loss recovery, oversize validation, and an existing ready ZIP import before claiming production readiness.

Local validation on 2026-11-16: all 316 iOS unit tests, device Release compilation,
35 aligner/worker tests, 76 Cloud Control/benchmark tests, 33 CI tests, 9 YouTube
JavaScript tests, and CDK type/infrastructure assertions passed. The initial complete
UI run passed 53 of 64 scenarios; all 11 failures referenced the removed Practice tab.
After adding Dictionary → Practice and updating those scenarios, all 11 passed on
repeat. Backend discovery now uses the repository import root (`-t .`) to keep
catalog downloader mocks aligned with canonical module imports; the corrected script
passed all 132 backend tests against local DynamoDB without skips.
No live deployment, real-model timing acceptance or catalog import acceptance is claimed.

Deferred before release: measured large-book limits and paid entitlement/charging policy, mobile-download policy, source update UX, cache cleanup and full localization/accessibility/production acceptance. See `FUTURE_IMPROVEMENTS.md`.

## What the apps show

The apps still show the rules before 2027-01-02, with three books named by the server; the backend already has
[three books of one's choice](../knowledgebase/decisions/2027-01-02-three-books-of-ones-choice-from-the-whole-catalog.md).

- **Marks.** A cover carries "Free" (the three free books) or "Premium" with a lock (all others); a person with Premium and an operator see no
  marks. "Add to library" on a Premium book opens the Premium page for a guest and for an account without Premium.
- **One entry for a free book.** The free books come from the built-in library under other ids than their entries in the catalog. The apps
  match them by the source page, show the free one, and give it the cover, the length and the genres of the catalog entry.
- **Chapter names.** Wolne Lektury names a track "01. Author, Title, Chapter". The apps drop the number, the author and the title, and number
  the list themselves. The names are shortened when a book is added; books added earlier keep the long ones.
- **Covers** are fetched from wolnelektury.pl by a loader that repeats a failed or cancelled request and keeps the picture on the device, because
  the site forbids HTTP caching. A cover is shown whole.
- **Shelves** come from the genres of the source when the catalog is refreshed. A genre belongs to a shelf when one of its words *starts* with
  the fragment of the shelf: "przypowieść" (a parable) is not a "powieść" (a novel).
