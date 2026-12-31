# Future improvements

The earlier paid cloud backend plan and its unreleased subscription code were removed; a paid service is to be designed anew on the shared account backend.

**Status:** General project backlog, not an implementation order or a list of shipped features.  
**Updated:** 2026-12-24.

This document records work deliberately deferred while testing and developing the application. It covers the product as a whole rather than one feature. Detailed contracts remain in their individual implementation plans. Do not implement a backlog item merely because it is listed here; select its scope and acceptance criteria first.

The current testing decision is to allow public cloud processing without sign-in, with private per-job access tokens, bounded admission and a 60-minute recording limit. Accounts and production hardening are future work. Existing local workflows must continue to work without an account.

## Access, identity and ownership

**Before a production service is opened broadly:** introduce account authentication and a server-verified owner for private resources. Define sign-in, sign-out, token expiry/revocation, account recovery, account deletion and device loss. Decide whether guest activity can be adopted into an account and how ownership is proven; possession of a public resource ID is not proof.

Acceptance: a user cannot read, change or delete another user's resources; revoked credentials stop granting new access; recovery never reveals another user's data; local reading/import/practice remain usable without signing in.

## Abuse controls and operating costs

**Before removing testing caps:** add durable per-user allowances, rate limits, bounded retries, admission control and cost attribution. Decide how anonymous traffic, automated clients and repeated uploads are handled. Define operator controls to suspend new work separately from cancelling work already running.

Acceptance: simultaneous requests cannot exceed admitted limits; retrying an accepted request does not charge or run twice; alerts have owners and response instructions. Budget alerts are distinguished from enforced spending limits. Measure storage, networking and idle infrastructure costs as well as compute.

**Resumable upload of own books (deferred 2026-12-25).** Since the 100 MB limit was removed an own book may be up to 2 GB, and both apps
still send it as one signed PUT: after a break the upload starts again, and 2 GB take 53 minutes at 5 Mbit/s. Upload in parts (S3
multipart with a signed address per part, a checksum per part, and a list of finished parts kept in the draft) so that only the broken
part is repeated, and on iOS send it through a background `URLSession`: the upload now stops when the screen locks or the learner
leaves the app. Also show the Premium hours left before files are chosen, and estimate the length of the chosen audio on the device as
a warning, not as the limit: the server still measures.

**The list of synchronizations after Premium has ended (deferred 2026-12-26).** A finished synchronization is imported without Premium, but
"Audio and text" opens the Premium page for a person known to have none unless the app already knows of a job. Someone who starts the app
anew after Premium ended therefore does not reach a result they paid for. Load the jobs before the decision.

**Paragraphs in synchronized books (deferred 2026-12-26).** The text of a synchronized book is one block: the title page runs into the first
sentence and there are no paragraphs (seen in *Katarynka*). `EpubReadingText` joins the sections with a space, and the package stores the text
without line breaks. Keep the paragraph boundaries of the EPUB in the package and show them in both readers, then rebuild the packages of
about 1,550 books. Playback and saved places depend on offsets in this text, so the format needs a version.

**Count transferred bytes, not signed addresses (deferred 2026-12-25).** The daily download budget counts what `…/result` signs. An address
can be fetched again for 15 minutes, and the three free books of a guest are not counted. Serving books through CloudFront with signed
cookies and reading its logs would count real transfer; decide after the first month's S3 data-transfer bill.

**Recognize a catalog book whose audio was re-encoded.** Own audio is compared with the catalog by the SHA-256 of each file
([catalog](CATALOG.md#recognizing-a-catalog-book-among-own-files)), so a converted or retagged recording passes. The worker already cleans
the text of every job: compare a set of hashed word 5-grams of it with one stored for every catalog book. The threshold must be measured
on the catalog itself, where different editions and translations of one work must not match each other. Until then this route is
bounded by the 20 synchronization hours a month.

## Data lifecycle, portability and recovery

**Before expanding remote storage or cross-device workflows:** document which data is local, temporary or persistent; retention periods; export/import compatibility; backup exclusions; deletion and recovery. Distinguish user-facing access expiry from verified physical deletion.

Decide explicitly whether deleting source media should preserve saved vocabulary. The current app deletes locally linked dictionary entries with their library item; changing that policy requires a separate product decision and migration tests. Likewise, portable dictionary JSON currently does not carry usable local audio links.

Acceptance: failed saves/imports/deletions do not leave a misleading success state or destroy unrelated data; interrupted operations recover on relaunch; schema changes open representative old stores; exports remain usable when media is absent.

## Reliability and diagnosability

**As workflows become asynchronous or use more services:** standardize operation IDs, explicit state transitions, cancellation, retryable errors and recovery after uncertain responses. Build operator runbooks for stuck jobs, failed upgrades, missing files and unavailable dependencies.

Acceptance: every long-running operation reaches a visible terminal/recoverable state; stale callbacks cannot overwrite newer work; logs and diagnostic exports avoid unnecessary source content and credentials. Diagnostic collection and retention are explicit, bounded and testable.

## Performance and supported limits

**Before increasing input sizes or claiming support for longer/larger content:** measure startup time, memory, disk, battery, playback transitions and processing time on representative devices and workloads. Maintain reproducible benchmark fixtures and documented environment/version information.

Acceptance: supported limits follow measurements rather than file-size guesses; text rendering and progress saves avoid loading/rewriting an entire library; users receive actionable messages for limits. Changes that require streaming, chunking, caching or preloading get a separate architecture review.

**Parallel passages in one alignment (deferred 2026-12-24).** One engine process does not get faster past 8 vCPU (16 vCPU
was slower than 8 on the same book, see `CLOUD_BOOK_ALIGNMENT.md`), because `guided.py` transcribes its 20-minute windows and
aligns its ~20-second passages one after another. Transcribing shorter overlapping windows and aligning passages in a pool of
model processes (processes × threads = vCPU, for example 4 × 2), with `plan_chunks` kept single-threaded, is estimated at
3.5–4× on 8 vCPU. Acceptance: the same timings as the sequential run on the benchmark book, the memory of several models
fits the task, and `BookEstimate` is re-measured.

## Product clarity and accessibility

**Before broad release:** audit terminology, empty/error/review states, progress semantics, localization, VoiceOver, Dynamic Type, contrast, reduced motion and iPad layouts. Clearly distinguish viewing from saving, local from remote processing, and an estimate from verified timing or learning progress.

Acceptance: users can explain what an action stores/sends, recover from a failure, and complete the primary workflows without relying on color, a precise gesture or a small screen size. Optional persisted settings should have defined ownership, defaults and reset behavior before being added.

## Quality, content compatibility and dependencies

**Before expanding supported formats, languages or automatic processing:** create a compatibility matrix and quality evaluation set. Track upstream dependency versions, licenses, security fixes and platform availability. Separate structural validity from content correctness: parsable subtitles and successful translation calls do not prove timing or meaning is accurate.

Acceptance: new algorithms/formats have representative success and failure fixtures; upgrades preserve established behavior; uncertain generated output is labeled for review; dependency updates have a rollback path. Automated chapter matching, source replacement, richer exports and other expanded workflows require their own concrete proposal.

## Android UI-test parity with the iOS user journeys (deferred 2026-12-24)

The parity check of the QA session of 2026-12-23 (`docs/QA_REPORT_2026-12-23.md`, PAR-18) counted
about 50 of the 77 iOS UI scenarios in `Tests/UI` (exams excluded) without an Android counterpart in `android/app/src/androidTest`, and most of
the about 30 iOS UI launch fixtures without an Android fixture (`fixtures/UiTestFixtures.kt`).
The instrumented tests also do not run in CI (`.github/workflows/ci.yml` runs the JVM tests only; the decision
`2026-12-22-android-phase-2…` keeps them on an emulator).

Scenarios without an Android test that matter most: automatic translation feeding the dictionary, switching the
layout while keeping the place, swiping while paused, the chapter list during playback, ▶ in the Explain sheet, the
boundary editor (three scenarios), editing a translation in the round, card → chapter, the cover at import, both pickers and the contextual translation in the round and the word breakdown. Port them with the same fixtures and test tags as iOS, and decide whether the Gradle managed device
(`:app:pixel7Api35DebugAndroidTest`) is stable enough for CI.

Acceptance: every iOS UI scenario has an Android test or a written reason why it does not apply; the fixtures are
listed side by side in `android/README.md`; the instrumented suite runs on every pull request or on a schedule.

## Left after the QA session of 2026-12-23 (deferred 2026-12-24)

`docs/QA_REPORT_2026-12-23.md` lists what that session found; these items were set aside when its defects were fixed.

- **Android cloud alignment wizard (PAR-08).** Android still uploads one file or an audio ZIP, then generates in a separate step, offers no
  "Try again" after a failure, and imports the result straight into the library; iOS takes up to 500 audio
  files, starts on one button, retries with a new key and imports through the review screen. Bringing Android to the iOS flow is a rewrite of `ui/cloud/*` and `CloudAlignmentModel.kt`, not a fix.

## Delivery discipline

For any item selected from this backlog, specify:

1. The user problem and exact included/excluded behavior.
2. Data/API/state contracts, migration and failure handling.
3. A bounded implementation sequence with measurable acceptance cases.
4. Deployment/rollback implications and operational ownership, where applicable.
5. Updates to `knowledgebase/CHANGELOG.md`, `DECISIONS.md` and, when boundaries/workflows change, `PROJECT.md` in the implementation PR.

Do not label these improvements complete until code, verification and any required operational work are complete. Planning decisions do not change the description of the currently shipped application.


## Wolne Lektury catalog — large-book paid limits (before release)

Approved 2026-11-16. Keep books visible in discovery even if their requested processing exceeds the current limits. Return explicit validation failures above the current limits; never truncate audio/text or silently skip chapters. No subscription or payment flow is implemented by catalog admission.

Updated 2026-12-23: the operator catalog now accepts every Wolne Lektury book (up to 2,000,000,000 bytes of staged media and 500 tracks; more than 100 tracks are joined into at most 100 chapters). See [catalog long books](CATALOG.md#long-books). The paid/free limits below are still to be chosen before public access.

Before release, select measured free/paid limits for total bytes, chapter count, duration and processing work. Define server-verified entitlements and durable quotas before enqueueing. Decide charging for shared cache hits, concurrent waiters, failed runs, infrastructure retries, regeneration and upstream updates. Keep shared provider assets separate from private entitlement/usage data. Measure memory, temporary disk, timings and recovery on representative long books before lifting limits.

Acceptance: concurrent requests cannot bypass admission or pay/process twice; a limit error is actionable and localized; all supported chapters survive output packaging; existing local reading progress/vocabulary survive updates. Also define automatic-download policy for mobile/expensive connections, old metadata-generation cleanup, abandoned persistent result cleanup, and permanent-vs-review result acceptance before broad release.

## Wolne Lektury catalog — books the local run could not align (deferred 2026-12-23, updated 2026-12-25)

The 10 books left after the run finished on 2026-12-25 are listed in the decision
["Catalog books the local run could not align stay out of the library for now"](../knowledgebase/decisions/2026-12-25-catalog-books-the-local-run-could-not-align-stay-out-of-the-library.md).
The server keeps them out of the library until a local run publishes them. The groups below are deferred.

### Audio that does not narrate the text

The local bulk run found catalog books whose audio cannot be aligned to their text, all failing late as
`INSUFFICIENT_ANCHORS`: sung carols (Whisper hears no words in choir singing), collection records whose text is a
stub annotation while the audio holds several child poems ("same same", "Pokrewne": 11–14 words per minute against
at least 28 in every aligned book), a recording of a different edition ("O niedźwiedziu królewiczu") and dialect
narration ("Co nigdy prawdą nie było…"). Recordings shorter than the 180-second anchor gap pass without any check,
so about 14 sung carols were "aligned" with meaningless timings, and `requires_review` (set on almost every book)
does not single them out.

Proposed: measure the share of transcribed words matched by anchors in `guided.plan_chunks` and fail below a
calibrated threshold with a distinct code (for example `TEXT_AUDIO_MISMATCH`, mapped in `AlignmentInference`),
for recordings of any length; check words per minute of text against audio duration before downloading audio in
`CatalogStaging`; build a collection's text from its child books in `WolneLekturySource.Normalize` or drop such
parent records; recheck the already published carols. Genre alone (`Pieśń`) cannot decide it: read
Kochanowski songs align well. The failures are listed in the local run's `results/failures.jsonl`.

### Long books that fail with `INSUFFICIENT_ANCHORS`

Gargantua i Pantagruel, Inwazja jaszczurów, Pamiętniki and Dawid Copperfield t. 2 (6–16 hours) failed again after the
fixes of `3329dc6` (repeated tracks removed, track order corrected, `condition_on_previous_text=False`). Compare the
first minutes of every track with the text: look for a different translation or edition, a missing or extra
track, or long passages read from another text. Fix the source in `WolneLekturySource` where it can be fixed;
otherwise the book moves to the group above.

### Android: the changes of the iOS walkthrough of 2026-12-25

iOS got a first screen with sign-in, the catalog instead of the Built-in library screen, "Start reading" on a book nobody has opened,
"Show tutorial" in the reader, a new selection card, a Settings tab with the library backup, the question for the consent at the first Explain or
Ask, "How to get translations" with one next step, the catalog for guests (`GET /v1/catalog/public-books`) with the sign-in on the page of a book,
and the line about the free books left (`docs/IOS_FEEDBACK_2026-12-25.md`). Android still has the former screens. The strings are already in its
resources, generated from the iOS ones; port the screens together with their tests.

### Android: the selection card and saved answers of iOS (2026-12-30)

iOS has one card for a selection with the explanation inside it, answers saved with the phrase (`details.questions` of the dictionary file,
which Android ignores and does not write back), and a ⋮ menu cut down to the files of own books and the tutorial of catalog books
([decision](../knowledgebase/decisions/2026-12-30-ios-an-answer-belongs-to-the-phrase-it-was-asked-about.md)). Android keeps its dock and sheet,
puts answers into the note of the sentence and compares phrases exactly. Port `questions` first: an Android backup restored on iOS has no answers.

### Android: "More precise", the month of saved answers and their reset (2026-12-31)

iOS asks a stronger model about a phrase for 30 requests, keeps every answer of the model for 30 days, listening choices included, and has
"Reset saved answers" in Settings ([decision](../knowledgebase/decisions/2026-12-31-a-precise-translation-costs-30-requests-and-answers-are-kept-for-a-month.md)).
The route and the strings are ready for Android. Port them with the selection card above, and check there what is paid for twice.

## Updating a book that is already on the device (requested 2026-12-31)

A corrected package reaches only people who add the book after its publication: the apps keep the copy they have, and
`BuiltinLibraryService.commit` returns the existing book. Today the only way to get the new text is to delete the book, which also deletes its
phrases, and to add it again.

Wanted: the backend says that a book has a newer version, and the app shows a popup with a button that updates the text and the alignment.

- **Backend:** the version of the content in the answers of the built-in library and of the catalog. `sha256` and `contentFingerprint` (library)
  and `source_version` (catalog) exist, but none of them means "the same source, corrected alignment"; choose one field for both.
- **App:** remember the version a book was added from, compare it when the catalog is refreshed, offer the update once per version, and let the
  person postpone it. The audio is downloaded again only when it changed.
- **What must survive:** saved phrases with their context and audio ranges, the reading position, completed chapters and the read words. Positions
  are UTF-16 offsets in the chapter, so a changed text needs them mapped to the new one (by word index: a correction rarely changes the words).
- Applies to iOS and Android; books added from the reader's own files are not affected.
