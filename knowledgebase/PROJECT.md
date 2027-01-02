# Foreign Language Learner

What the product and the system are now. Every section describes merged behaviour; plans live in `docs/`,
the reasons in [DECISIONS.md](DECISIONS.md), the history in [CHANGELOG.md](CHANGELOG.md). When behaviour,
a workflow or a boundary changes, change the sentence here that describes it; do not append a dated note.
The parked exam domain is described last.

## Purpose

Foreign Language Learner is a native SwiftUI iPhone and iPad application for learning from spoken content. A learner imports local audio or video, or the audio and text of a book, reads matching full text and available per-track subtitles, selects words or phrases, saves them to a personal dictionary, and practices them later.

The project also contains a standalone local subtitle-aligner utility. It extracts reviewable UTF-8 sections from EPUB when needed, converts matching text and narration into timed SRT/WebVTT files and can batch an explicitly mapped multi-track book into an importable package.

## Current scope

Book pages support selecting a phrase across page boundaries: long press, drag either selection handle to a horizontal edge and hold to turn pages. Translation, dictionary capture, copying and phrase audio use the resulting whole-chapter selection.

Local book readers expose the saved page/vertical layout and new-word highlighting
controls in a compact top strip. The existing YouTube reader keeps these controls
in its ⋯ menu. Switching layout retains the reading position.

Reading controls automatically choose synchronized track text or full text. The
reading canvas omits vocabulary statistics and the player omits completion
percentage to preserve text space.

Local book pages also offer **parallel text**: automatic sentence translation in one of four
modes remembered per book (Off, On tap, Under the sentence, Two columns; an iPhone shows two columns
on its side and the translation under the sentence upright, whichever of the two is chosen), with device-wide
options "Only sentences with new words" (on), "Audio first" (the narrator reveals the
translations as the audio advances; off on iOS, on on Android) and "Translate ahead" (off: the next three pages on
unmetered networks only, never learning words). The page modes reserve the translation
heights in the pagination itself, so page breaks and drawing always agree. New-word
sentences are translated without word breakdown and cached on the device (on iOS for 30 days). Strict
sentence-ending punctuation bounds sentences; a line or cue break of the subtitles does not, an empty line of plain text does. Yellow new-word highlights use dotted markers
with a saved sentence translation; neighboring white words/spaces have no dots.
Successful results atomically teach the sentence's new forms across books in that
language; reading forward does not. A visible page keeps its yellow until leaving it, failed
translations or turning the mode off; audio following continues. Saved translations reopen
offline and can explicitly save the whole sentence to Dictionary without another
request. On iOS the selection card opens upwards with the explanation in context, extends the selection with the words beside it and copies
the phrase; what it says about the dictionary is read from the dictionary all the time. The selection dock shows the sentence translation as a third line and offers
"Ask" about the sentence: four fixed questions (Why this form?, Grammar, Other meanings,
Say it simpler) and a free one go to the account backend (`POST /v1/sentence-questions`)
within a per-person daily quota. On iOS the question is asked from the open card, beside the sentence, or from the page of a saved
phrase, and one button, "Add to Dictionary with answer", saves the selected phrase together with the question and the answer
(`DictionaryEntry.questions`, shown under "Questions and answers", searched, exported and backed up); it spends a request on a translation only
when the device has none. Selections that differ only in the punctuation at their edges are one entry. On Android "Add to Dictionary with audio"
saves the sentence and "Save answer" appends the question and answer to the note of that entry. On iOS the answers about a selection
and to a question are kept on the device for 30 days (`SelectionAnswer`, `SentenceAnswer`; also `ListeningAnswer`, word explanations and sentence
translations, all under `AnswerCache`; "Reset saved answers" in Settings forgets them and makes the phrases of the dictionary ask again when opened).
"More precise" in the open card asks a stronger model about the phrase for 30 requests (`POST /v1/precise-translations`); for a whole sentence the answer also replaces its translation on the page. A request whose answer was lost is repeated with its idempotency key
(`PendingModelRequests`), so neither is paid for twice. On iOS a guest who taps "Ask" is offered to sign in.
Vertical layout disables automatic work while retaining access to saved translations.
Whole sentences support up to 1400 UTF-16 units (2800 for results); the
[parallel text specification](../docs/PARALLEL_TEXT.md) is authoritative, the earlier
[automatic translation specification](../docs/AUTO_TRANSLATION_REQUIREMENTS.md) describes the original behaviour.

Both apps save the reading place per chapter (`LearningTrack.readingCharacterOffset`), apart from the audio position. A chapter
reopens at the place the reader turned or scrolled to; without one it follows the audio. Choosing a chapter in the list, the
current one included, starts it from the beginning. Replacing the text (on Android the synchronization too) forgets the places in the
chapters. A library backup carries them: a restore returns every chapter to its saved place, and a chapter saved without one
opens at its audio.

Native page transitions retain neighboring pages throughout swipes. Timed audio phrases stay whole on one page; an oversized phrase has its own vertically scrollable page. Follow audio is available in the fixed bottom reader footer.

Both readers present book pages with horizontal page turns and text wrapped to the viewport. Timed subtitle breaks are reflowed into continuous prose; untimed text preserves paragraphs. Font and viewport changes repaginate around the current reading position, and audio following selects the active cue's page.

The interface starts in the first language of the device that is Russian, English or Polish, else in Russian, and can be switched in Settings; open screens change at once, without changing the language of a book or dictionary entry. The chosen interface language is saved locally and included in library-state backups.


- Progressive book onboarding: the import wizard offers audio with text (synchronized in the cloud), TXT only or audio only. Books can be supplemented or updated through their resource menu with journaled file publication and database rollback. Unsynchronized books open full text directly; text position is independent of audio position. Contextual tutorial popovers, a guide, an isolated tutorial reset and a locally narrated original example support first use.

- Editorial Library (warm palette following the system light/dark appearance, serif headings, accent progress) that opens with the book being read and a Continue reading action, title search, reading filters and recent/title sorting. Search in the library, the catalog and the dictionary ignores case, diacritics ("ł" is "l") and spaces around the query. Opening a book shows an overview, read/new/studied word and saved-phrase statistics, and chapter/part progress before entering the reader. Continue preserves saved positions; chapter images inherit one book cover. Import accepts an uploaded image, a `cover` image in ZIP or one of six small bundled offline covers.

- Native Library / Catalog / Dictionary / Activity / Settings tabs (Android opens Settings from the Library bar), on the iPad in the top bar without a sidebar, a dedicated practice home and a featured unfinished book, the one opened in the reader or played last; shared native action hierarchy with Liquid Glass on iOS 26 and iOS 18 fallbacks. Both readers use scalable editorial serif typography and a comfortable iPad text measure, with floating playback controls and disclosed reading options.

- iOS 18+; Swift 6; SwiftUI; iPhone and iPad.
- Local media library backed by SwiftData and Application Support files. Settings → Library backup on iOS, the Library bar on Android, offers portable state backups without book assets: reimport matching books on a new phone, then restore dictionary/reading and training progress, playback positions, settings and prompts, reconnecting phrase audio to the new local books. API credentials remain device-local.
- Previewed import of prepared audiobook packages (strict manifest) with 1–100 physical audio tracks, sequential/background audio playback, per-track seeking and timers, local progress, and crash recovery.
- Audio and video playback with timed SRT/WebVTT transcript highlighting.
- Plain TXT import for selectable, untimed text, including full-book reading that never invents track boundaries.
- Native transcript selection and dictionary capture, with paint-only word/cue highlighting and a stable chapter/part chooser that can be scrolled while playback continues.
- Confirmed irreversible chapter/whole-book reading, accumulated language-scoped studied word forms, new-word counts in both import workflows and library rows (total unique forms for completed books), and optional viewport-based new-word highlighting in both readers. A persistent derived index caches source vocabularies and updates book counts through word memberships. Reading knowledge is independent of dictionary learning levels, survives library deletion, and is portable in dictionary JSON v3 without media.
- Dictionary and learning workflows, including versioned JSON backups and previewed dictionary restoration with contextual analysis, notes and audio-source metadata, OpenAI contextual previews with explicit dictionary saving and concise word/lemma/meaning breakdowns, level-aware pre-learning card review followed by resumable practice rounds restricted to the lowest eligible level, preview Skip without level changes, swipe answers with a three-second undo and retrying wrong answers with immediate per-answer level saves and dictionary level filters, global learned-phrase review, word-level phrase audio from validated optional timing sidecars, context playback when word timings are unavailable, existing-book phrase-audio updates, and session-local playback speed, a source-first detail card with inline playback followed by translation and Meaning in context. Legacy word-help and Polish definition data remain portable in backups; their unused lookup and translation services have been removed.
- On-demand inline word explanations in contextual previews, dictionary details and learning: simple definitions, contextual meaning and 1–2 complete example sentences in independent situations, with a separate editable prompt, with a bounded local derived cache.
- Color-coded dictionary progress and local diagnostic-log export from settings and translation details.
- Activity starts, on iOS, with the limits of the plan as bars (requests, and with Premium the synchronization hours and the cloud storage) by the last answer of the backend; a guest sees none.
- Local Activity dashboard with day/week/month views, language-scoped reading-word counts, distinct phrase advancements and level-4 completions, reading/listening wall time, charts, monthly activity calendar, current streak and recent transitions. Phrase/time history starts with the update, survives source deletion and is included in library-state backups; reading words reuse their existing first-learned dates. Statistics reuse a persistent derived snapshot and prepared reports; pull down from the top of Activity to refresh explicitly. A missing cache is built once, and the last-update timestamp remains visible.
- XcodeGen project generation, XCTest unit/UI coverage, GitHub Actions CI, and manually triggered signed publishing.
- Local subtitle alignment with normal and guided modes, diagnostics, review flags, SRT/WebVTT output, and manifest-driven sequential audiobook batch/rerun support.
- Google and Apple sign-in through the Cognito pool; contextual translations, word explanations, listening choices and sentence questions through the account backend, within a free trial of 100 requests, 5000 a month with Premium, or the operator role; sentence questions also count against a per-person daily quota (`questionDailyLimit`, default 30).
- AWS implementations for optional temporary audio + TXT alignment jobs. The private operator
  variant is deployed for Polish up to 5 minutes. The anonymous public-test variant with per-job
  bearer capabilities, strict global admission limits and a 60-minute ceiling remains undeployed.

## Boundaries

Any signed-in user can send feedback from Settings and read the answers there; at most three messages wait for an answer
at once (`/v1/feedback`, answered from Cloud Control).

There is one account backend, the deployed operator stack: any signed-in account is a `user` with a free
trial of 100 model requests per person for life on `gpt-6-luna` (`403 TRIAL_EXHAUSTED` when used up),
and the three catalog books that are free for everyone, a guest included; the Cognito group `operator` adds
library, exams, sync reports and alignment without limits. A Premium entitlement gives the whole catalog, own books (imported, synchronized,
or new files for a book), 5000 model requests and 20 hours of aligning own audio a month, and 10 GB of own books in the cloud, where files
have no expiry and the person deletes what they no longer need. A page of parallel text is one request that costs a unit for every three
sentences. Every account may download 5 GB of books a day. The numbers are settings of the backend and reach the apps in `GET /v1/me`.
When Premium ends, the catalog books other than the three free ones stay on the device but do not open, also offline (7 days of grace
past the stored end while the app cannot ask the backend); own books stay open.
Premium is a subscription in the App Store (StoreKit 2) or Google Play (Play Billing Library) and works in both apps whichever store was
paid; verification and notifications are in the operator Lambda. It is written and tested with stubs but not deployed and off until a store is configured: see [purchases](../docs/PURCHASES.md). The app has no personal OpenAI key; model requests go through the account
backend. The earlier subscription backend (Translation, Billing, its stacks and paid alignment routes) was
removed before release without ever being deployed.
In-app alignment UI and real release acceptance remain future work.

The normal build has the account backend endpoint and no analytics. Media, saved dictionary data and reading vocabulary remain local unless the user explicitly exports a dictionary file. Ordinary Apple Translation uses installed on-device language models for explicit translation, legacy pending recovery and untranslated imports. Contextual translation is opt-in: on iOS the first Explain or Ask of an account asks for the consent and names OpenAI, and the switch is in Settings. The default account route sends only selected text and bounded context through the account backend, within the free trial or the operator role. The app no longer ships the unreachable Wiktionary lookup or its exclusive SGJP morphology pack. Existing cached definitions and historical diagnostics remain readable and exportable; contextual lemmas use the existing OpenAI analysis. The private operator alignment backend is deployed but is not connected to iOS; the broader alignment variants retain their benchmark/deployment gates before public testing. Cloud sync, lock-screen controls, in-app alignment, arbitrary track editing after import, automatic TXT chapter detection, and gapless playback remain future work or are not yet established as shipped behavior. The resource menu supports replacing the complete audio set; synchronization attachment verifies current recordings rather than generating alignment.

## Accounts and local profiles

Learners can use the app as a guest or sign in with Google or Apple. The first launch of the iOS app offers
both and the guest; later the choice is in Settings → Account. A guest also sees the whole catalog of prepared
books, each marked "Free" or "Premium"; adding a Premium book or an own book opens the Premium page, which offers the sign-in. Each account has its own
isolated local profile: books, dictionary, progress, reading vocabulary, statistics and learning preferences.
Signing out shows guest data; account data stays on the device. The account cannot be changed while files are
uploaded for synchronization or a catalog book is downloaded. Guest data can move into a new account once per
device after confirmation. The identity is verified on the device only; there is no server account or sync
for these profiles yet. "Delete account" removes the sign-in, the
person's server data (`DELETE /v1/me`) and the local profile. See [accounts](../docs/ACCOUNTS.md).

## Supported source-language workflow

New books may use English, French, Spanish, German, Italian or Polish, with Russian translations and explanations. Import confirms a separately remembered book language; supported package metadata takes precedence. Reading is available without an Apple translation pair. Historical books/backup languages outside this list remain readable and appear as existing dictionary/practice groups.

Dictionary and Practice share one remembered source-language selection. Its flag-labelled dropdown offers only languages represented by books in the library; when all books share one language, the flag and name remain visible without a dropdown. With no books, saved entry languages remain available. Counts, levels, eligible phrases, quick starts, learnt reviews and resumable rounds stay within that language. Each saved entry retains its own source language after its book is deleted. Reading knowledge is shared across books in the same canonical language and isolated across languages; dictionary phrases and reading forms remain separate metrics. Library backup carries all independent unfinished rounds and language preferences.

Local and shared account/anonymous alignment accept the six lowercase source codes and retain their six-language benchmark gate. The private operator pilot supports Polish only, up to 300 seconds, with its own three-run Polish benchmark gate. No deployment accompanies this scope change.

## Practice navigation

The main tabs are Library, Catalog, Dictionary, Activity and, on iOS, Settings. The first release ships without the Exams tab; its code stays for a later release. An empty library leads to the free Alicja w Krainie Czarów (on iOS in the Catalog tab, on Android in the built-in library), which runs a guided tour of every reader button. On iOS the ⋮ menu of a catalog book is in the reader only and holds "Show tutorial", which runs the tour again; the ⋮ menu of an own book replaces or adds its text and audio and shows its files. Text that follows the recording comes to an own book only with "Audio and text" when it is added. Practice starts from
the Dictionary's one large "Repeat N phrases" button (round setup and cooldown settings live in the round sheet);
the standalone listening exercise is hidden from the interface. The level counts under it name the levels.

## Cloud book alignment (next operator release)

The book worker scales to zero: no runnable job or live lease means no Fargate
task, and at most `bookWorkerLimit` workers run across all enabled alignment entry points (1 until the App Store
release, 5 at release). Waiting books show their place in the queue and every job shows the estimated time left. A
serverless controller wakes it from durable job state; Cloud Control pauses and
drains it around deployments. See [cloud book alignment](../docs/CLOUD_BOOK_ALIGNMENT.md)
and the [deployment plan](../docs/DOTNET_AWS_DEPLOYMENT_PLAN.md).

Library → + → Audio and text is the main way to add an own book: an account with Premium chooses one or several MP3/M4A/WAV
files and a UTF-8 TXT/EPUB (≤2 GB together), and one button uploads and starts the alignment. Archives are not accepted
from the learner. Premium has 20 audio hours a month, and a book longer than the hours left is refused once its audio is measured; an account
without Premium is led to the Premium page before files are chosen. Jobs are private per person. Audio that is the provider's untouched
recording of a prepared catalog book is recognized by the SHA-256 of its files, in the app before the upload and again in the worker;
it is not synchronized, and the app opens the book in the catalog instead.
The app displays API stages and restores its draft/current request after relaunch.
The owner-keyed DynamoDB/SQS/Fargate path uses up to `bookWorkerLimit` workers and durable leases, without the legacy
five-minute duration cap. Input tracks join into one timeline; the generated book includes SRT
and word timings and returns through the existing import wizard. This implementation needs a
new worker image/operator deployment and representative long-book quality acceptance. It has
not changed the live Polish pilot. See [workflow and boundaries](../docs/CLOUD_BOOK_ALIGNMENT.md).

## YouTube learning material

Neither app can add YouTube videos: the import was withdrawn before the first release because it broke YouTube's rules. Videos saved by
earlier development builds stay in the library and open in the embedded player above the native transcript. See
[YouTube videos](../docs/YOUTUBE_IMPORT.md) for the reasons and the conditions for a return.

## Curated audiobook library (2026-11-11)

The iOS library now supports discovering and downloading complete curated book ZIPs from private
S3 storage via the operator Cognito API. A manually supplied access token is stored in Keychain.
In both apps a download that loses the connection goes on from the received bytes, up to five times, before it fails.
Downloaded books enter the existing ZIP import workflow and become offline local books after
review and commit. Publishing packages is an operator maintenance workflow; the app has read-only
catalog/download access. See [Book library](../docs/BOOK_LIBRARY.md).

## Wolne Lektury catalog (pending deployment)

The operator-only Catalog tab adds searchable genre shelves and book details alongside
existing prepared books. Import requests fetch provider text/audio on demand, reuse a
shared job/result per source and pipeline version, and expose progress across relaunches.
Generated packages retain original audio chapters and local chapter timings. Metadata is
refreshed manually with POST /v1/catalog/refresh; no scheduled refresh is configured.
Catalog imports accept every current Wolne Lektury book (up to 2 GB of source media and 500 tracks; more
than 100 tracks are joined into at most 100 chapters); long books run on the same single worker with
bounded-memory guided alignment. Catalog population and representative
end-to-end imports require deployment of the catalog-capable API/worker first.


### Provider discovery catalog (implementation awaiting deployment)

The operator can browse a combined prepared-book and Wolne Lektury catalog from a dedicated Catalog tab, grouped by genre. Provider book imports queue shared server-side source fetching and chapter-preserving alignment, then import an offline book through the existing validated file transaction path. Metadata lives in versioned DynamoDB catalog generations; sources are fetched on demand, and completed results are reused across callers. Manual catalog refresh replaces a scheduled sync. Operator-only access remains in force; catalog imports have their own size bounds (see [catalog long books](../docs/CATALOG.md#long-books)). See [catalog implementation](../docs/CATALOG.md); these changes do not imply deployment or catalog ingestion has occurred.

## Private-first cloud rollout (2026-11-09)

The [two-stage rollout](../docs/CLOUD_ROLLOUT.md) prioritizes a private backend: an operator who signs
in with Google through Cognito and holds the `operator` group, protected API, direct translations/word explanations, audio
alignment and monitoring. A paid service is not implemented: the earlier subscription backend was removed
before release (2026-12-21) and will be designed again on the shared account backend. Stage one uses OpenAI Responses API with the app's default GPT-5 mini/minimal reasoning,
strict JSON output and a server-owned Secrets Manager key. Release v0.0.1-backend.228 is deployed
in Stockholm (2026-11-11): both stacks are UPDATE_COMPLETE. It replaces the previous Bedrock
release, whose model-specific inference quotas were zero. All six public API boundary checks
passed after deployment. The operator previously passed ten authenticated baseline checks;
post-update authenticated checks need a renewed dashboard token. Translation in context, word
explanations and sentence questions were accepted live on iOS and Android on 2026-12-25 with `gpt-6-luna`; what is left to check is in
[the production checklist](../docs/PRODUCTION_CHECKLIST.md).

The private audio pilot is Polish-only with a 300-second limit. Three native Fargate runs took
113–124 seconds, preserving 626 words with 15 timing-review flags. The user accepted this pilot
and explicitly waived manual checks; the temporary benchmark stack was deleted. CDKToolkit v32 (same-project trust and termination protection)
and the immutable worker image remain available. The app's Google and Apple sign-in goes through the operator Cognito pool; an account in the `operator`
group sees the whole built-in library, with automatically renewed Keychain sessions. Private backend translations remain separate; the new native cloud-book
alignment workflow above requires its next operator release. Broader public alignment deployments remain pending.
See [the operator guide](../docs/OPERATOR_CLOUD.md). Everything still needed for the first App Store
publication is tracked in [the production checklist](../docs/PRODUCTION_CHECKLIST.md).

Both apps name their version to the backend in the `X-Client` header. A published version older than the configured minimum is refused on every route but
purchase reports, account deletion and feedback; the app then asks for an update in place of the catalog and Premium, and the books on the device still open.
No minimum is set ([how it works](../docs/OPERATOR_CLOUD.md#app-version)). The apps have no analytics or crash SDK and send no telemetry.

## Translation request configuration

The backend chooses the model and owns the prompts for contextual translation, word explanations, listening
answer choices and sentence questions, and rejects request bodies that name a model. The app has no personal-key mode, model picker
or prompt editors; it sends these requests to the account backend. Server
token/time/admission limits remain authoritative. A refused primary OpenAI key, exhausted budget, rate limit
or unavailable model is retried once on an optional fallback key with the cheapest model; provider failures
and fallback answers raise CloudWatch alarms (`FLL/Inference`). The API is sized for 100 daily users, with alarms at 80% of its
request rate and concurrency ([capacity](../docs/OPERATOR_CLOUD.md#capacity)). A daily check of the configured models and keys warns 90 and 30 days
before OpenAI shuts one down. Ordinary Apple translation is labeled
on-device.

## Local cloud operations

`dotnet run --project tools/cloud_control/dotnet/ForeignLanguageLearner.CloudControl` opens a local-only production control panel at 127.0.0.1:8767. It uses
named AWS profiles in `eu-north-1` (Stockholm) to inspect prod stacks/releases/alarms, prepare exact verified-main CI tags, manually
deploy or redeploy older tags and run opt-in API suites. No AWS credentials enter the browser, no
deployment occurs automatically and code rollback never restores databases. Main push CI success
creates immutable backend release tags through a separate workflow. Without configured AWS identity
and test token the panel reports unavailable/incomplete status rather than simulating a healthy server.
Implementation: `tools/cloud_control/`; setup, approval and acceptance boundaries: `docs/CLOUD_CONTROL.md`.

## Local Cloud Control diagnostics

The loopback dashboard provides Swagger/manual API tests, S3 file sizes, AWS costs/credits,
retained alignment usage/timing, sync reports from the book player with local triage, user feedback with
answers written to the operator `Feedback` table, 5xx/logs and
actual prepared-deployment resource changes.
Diagnostics use the configured project's existing permissions and disclose incomplete data;
manual API submissions and deployment remain explicit operator actions. It supports the merged
queue-based book workflow. See [usage and coverage](../docs/CLOUD_CONTROL_OBSERVABILITY.md).

The page "Эвалы" measures quality on request: translations of the examples in `tools/evals` with the production prompts, judged by
`gpt-6.1-sol`, and the word timings of locally aligned books. `catalog-publish` holds back a book whose text is partly not narrated.
See [evals](../docs/EVALS.md).

## iOS CI and verified releases

Backend releases use annotated SemVer-style Git tags such as `v0.0.1-backend.123`. The three-part
core comes from `backend/VERSION`; the suffix is the successful main CI run number. Full commit and
run identity live in verified annotation metadata. Cloud Control lists/selects these versions and
keeps old `backend-<run>-<sha>` tags usable for rollback. No tag is moved or manually rewritten.

CI builds test products once, runs all discovered unit tests, and compiles device Release independently; without iOS changes these macOS jobs are skipped.
When UI is not selected, simulator boot overlaps compilation and full unit discovery/execution share
one owned device on the producer, with no separate unit artifact transfer or second runner.
Only PRs into main that change iOS app inputs, UI scenarios or `ci.yml` (it names the runner images and the Xcode: 27.2 for the device Release and the upload, 26.6 for the tests) additionally run twelve exhaustive UI shards on separate standard arm64 macOS
runners. Documentation/backend/agent-rule/release-tool-only PRs omit UI discovery
and execution; XCTest products and consumers share their architecture/toolchain. Push/merge
CI for release tagging omits UI discovery/execution while requiring backend checks and, for iOS changes, unit and Release checks. The existing `Build and test` aggregate and
full-workflow success remain required for verified main release tags. Main push CI is grouped by
commit/event so subsequent merges cannot cancel its verification; only superseded PR checks are cancelled. Test products are bound to
source/Xcode/architecture; per-shard reports expose failures and incomplete coverage. Local reproduction:
`IosCi.cs` in the .NET release tool; execution/diagnostics: `docs/IOS_CI.md`.

## Android client: the second client

The second app is a native Android client in `android/` (Kotlin 2.2, Jetpack Compose, Material 3, minSdk 26,
application id `com.rubleuskia.foreignlanguagelearner`) that copies the iOS app function for function; the phases
and the inventory are in [the implementation plan](../docs/ANDROID_IMPLEMENTATION_PLAN.md), the build and the
modules in [`android/README.md`](../android/README.md). Six Gradle modules: `core` (pure Kotlin: models, the
portable formats, the algorithms, tested against the golden fixtures in `Tests/Fixtures/` shared with the iOS unit
tests), `data` (Room `default.db` per profile, the vocabulary index, DataStore settings, `ProfileStorage`, file
transactions, import, the dictionary and learning stores, ML Kit translation, Keystore-backed secrets), `network`
(the account session with the Cognito login, the translation, catalog, cloud-alignment, built-in-library,
sync-report and feedback clients), `playback` (Media3 ExoPlayer, the media session, phrase audio), `reader` (the text engine:
pagination, vertical transcript, selection) and `app` (the Compose screens, view models, navigation, Hilt).

Shared with iOS, byte for byte: the data model and the portable formats (book package, dictionary JSON v3, library
backup, the `index-v1.sqlite` schema), the profile folder layout, the backend routes and the request bodies, the
Cognito client and callback `fll://operator/callback` with the same Google account, the user-visible strings
(generated from the iOS localizations, plural forms included, by `tools/android-strings/`, so iOS stays the single source
of text), the six
bundled covers (copied at build time), the free built-in book and the tour, the same
three interface languages, the first one taken from the device, and the same hidden Exams domain (no Exams tab).

Different by design (`DECISIONS.md`, plan section 4): ML Kit on-device translation instead of Apple Translation,
with explicit model downloads; the sign-in in a Chrome Custom Tab, which is not ephemeral, so "Switch Google account"
goes through Cognito's logout URL; Material 3 instead of Liquid Glass; Room instead of SwiftData; devices
without Google Play services get no on-device translation and cannot buy Premium. Google Play is replaced by a stand-in only in
the Debug source set and tests.

Release path: `.github/workflows/publish-android.yml` builds the signed app bundle (upload key from the `google-play`
environment, Play App Signing holds the app key) and uploads it with `mapping.txt` to a Play testing track;
production is a manual promotion in Play Console ([releasing](../docs/RELEASING.md#android)). Nothing is published on
Google Play; the owner actions (app record, upload key and secrets, service account, listing, Data safety, content
rating, account deletion link) are in [the production checklist](../docs/PRODUCTION_CHECKLIST.md#google-play-android-app).

## Standalone listening practice (hidden from the interface on both platforms since 2026-12-24)

The exercise is withdrawn from the interface until it is redesigned: iOS has had no entry point since 2026-12-22, and the Android dictionary hides its "Listen to phrases" button since 2026-12-24, so neither app adds to `learning.listening-misses.v1`. The screens, stores and tests stay in both code bases. What it does when shown:

Practice also includes an independent listening exercise: up to ten random audio-backed dictionary phrases in the active language, audio plus five target-language translations, and immediate feedback. Existing cloud configuration generates four distractors from the phrase, language pair and authoritative saved dictionary translation. For two independently meaningful elements the prompt requests a 2×2 combination of two incorrect replacements per element; single-meaning entries use four replacements. The app supplies the correct answer verbatim from the dictionary; entries without a saved translation are excluded. This exercise does not track progress or affect vocabulary levels and regular training sessions.

## Development principles

Prefer local-first, reversible, testable changes. Keep generated Xcode output and personal media out of source control. Treat timing, Unicode/UTF-16 selection ranges, file-provider imports, and accessibility as correctness concerns, not presentation details.

Practice rounds respect configurable phrase cooldowns after level changes (defaults: level 1 = 24 hours, level 2 = 72 hours, level 3 = 96 hours). Practice → Practice settings edits global intervals with an explicit Save cooldowns action; the start screen can ignore cooldown for a session. Retries within an active round remain available.

Saved phrase audio boundaries can be adjusted locally from dictionary and learning cards through the audio button's context menu, previewed, saved, or reset to automatic timing. Manual ranges survive alignment updates and dictionary backup/restore. A manual boundary stays within 10 seconds of the automatic clip of the phrase; the resolver cuts a stored range that reaches further, so a clip cannot be stretched over the track.

The dictionary shows ready-to-repeat counts per level and a readiness filter that combines with level selection. Quick start opens a preview of up to 10 ready phrases without setup. Round results highlight each phrase’s starting → current learning level alongside the existing learnt-phrase review.


New timed selections offer selected-word and whole-phrase audio modes with independent editable boundaries; legacy entries keep their existing playback. Round results are limited to that round, and four wrong attempts on an entry prevent promotion on its eventual correct answer. Settings supports an explicit API-key/model check. Library and book-reader completion percentages weight completed chapters by audio duration, independently of playback position.


Audiobook chapters are marked read automatically at natural playback completion using the same studied-vocabulary update as manual completion. The in-reader chapter chooser restarts at the beginning and resets transcript scrolling; chapter rows in the book overview resume that chapter’s saved position. Automatic dictionary audio includes up to half a second of context on each side; saved manual boundaries remain exact. The boundary editor supports two timeline handles with 0.1-second precision. Active audio playback keeps the screen awake for reading along.

## Repository map

- `App/` — SwiftUI UI, SwiftData models, playback, import, transcript, dictionary, and learning services.
- `android/` — the Android client (Gradle modules `core`, `data`, `network`, `playback`, `reader`, `app`); strings generated by `tools/android-strings/`.
- `Tests/` — unit and UI tests; `Tests/Fixtures/` are the golden fixtures shared with the Android `core` tests.
- `tools/subtitle-aligner/` — C# local TXT/audio and batch book utilities, EPUB extraction, word timings, plus direct Python alignment inference.
- `ForeignLanguageLearner.sln` — .NET 11 backend, infrastructure, tools and tests.
  Exam audio transcription runs through `ForeignLanguageLearner.ExamDigitizer`
  with a local Stable-ts/PyTorch subprocess. The release utility handles CI,
  iOS signing and Lambda packaging. Classroom/local administrative import uses
  the Exams.Admin .NET host and shared source-linked package validator.
- `backend/alignment/` — public alignment OpenAPI contract.
- `backend/dotnet/` — Exams, shared Cloud contracts (prompts, model failover, Cognito identity), Private Cloud (the account backend), Catalog and Book Alignment.
  The Alignment project contains the public, operator and paid APIs, the finalizer and the scheduled reconciliation.
  The Linux worker uses C# for S3, job state and validation and calls the local Python aligner for inference.
- `infra/dotnet/` — C# CDK assemblies and assertions for exam web, the operator (account) backend, alignment and the private benchmark.
- `infra/alignment/` — pinned CDK command-line tool and entry configuration.
- `docs/` — detailed operational and feature documentation.
- `project.yml` — XcodeGen source of truth.
- `.github/workflows/` and `fastlane/` — CI and release automation.

## Source-linked examinations (parked domain)

The exam domain is parked (`AGENTS.md`): nothing below is developed, reviewed or documented further until
the owner reopens it. The description is kept as it stood when the domain was parked.

The cloud catalog is temporarily limited to adult B1 January 2021 while its interactive
experience is refined. Other published exams are retained with active=false. Only an
explicit active=true catalog pointer is returned or permits new material/new attempts;
existing attempts retain access to their stored progress and pinned grading revisions.
New exams require explicit administrator activation after publication.

The native catalog uses level/audience groups and searchable session cards. Listening
offers saved task tabs, answer progress, per-task training audio and uninterrupted full
exam audio. The active adult B1 January 2021 exam now serves the published
`pl-b1-2021-01-adults-interactive-v1` listening revision: native choices, transport matching,
TAK/NIE statement cards, one/two-speaker selection and individual original photographs
with numbered answers. The `.289` backend student projection delivers image regions and
input limits. Reading and grammar in that published revision remain page-backed; old attempts
stay pinned to their original revision. A separately prepared November 25 local native
revision completes those sections, but has not been published or activated.

`tools/exam-digitizer/` extracts official PDF evidence, compiles reviewed examination profiles
to validated source-linked JSON import packages, marks actual audio repetitions using the
existing local aligner, and serves a loopback interactive simulation. The first adult B1
June 2024 package covers listening, reading and grammar; preserves writing alternatives for
future AI assessment; and marks missing oral tasks explicitly. Objective scoring works locally;
the web preview's grammar V/VI free-form/partial-credit evaluation remains a pending stub. This is an authoring/import
prototype for reviewing source material. The native Exams tab adds JSON-driven sections,
local answer/outbox persistence, audio recovery, timed submission and conflict review.
An authenticated loopback API provides verified atomic imports, immutable revisions,
SQLite-backed attempts and authoritative objective grading. Native grammar assessment
uses the translation settings/transport; the web authoring preview retains AI placeholders.
Cloud storage/file delivery are implemented with DynamoDB and private versioned S3;
deployment, authenticated acceptance of the deployed exam API and live assessment quality
remain separate verification steps. No production exam publication is implied by a code release.
Actual digitized profiles/packages are external to Git; synthetic examples support CI.
See [cloud import procedure](../docs/EXAM_AWS_IMPORT.md). The retained web authoring
interface and its backend transport are the foundation for a future web client.
See [the utility guide](../tools/exam-digitizer/README.md).
See [local API/app workflow](../docs/EXAMS.md).

Exams are moving to the website. The iOS Exams tab shows catalog cards only and opens
`/admin/exams/{id}` of the exam site; the native runner was removed. The private admin
site (`web/admin/`, shared renderer in `web/shared/`) reviews every digitized exam with
keys, markers for notes and data flags, drafts and publication of new revisions. It runs
locally through `Exams.Admin local … serve`; the AWS stack code exists but is not
deployed. See [admin API](../docs/EXAM_ADMIN_API.md) and [plan](../docs/EXAM_ADMIN_WEB_PLAN.md).

The archive batch prepares all 44 downloaded sets without replacing the original pilot.
The other 43 sets have source-bound PDF evidence and rough local ASR; these outputs are
not inferred exam questions. Reviewed adult B1 packages include June 2024,
February/April 2024 and February/April/June/November 2023, with official text/key review
and real occurrence alignment. Further levels/years are curated separately; the current
source-bound inventory lives in ExamSources/digitization rather than Git.
Listening/AI/source-ambiguity flags remain explicit.
The December 8 native-presentation checkpoint completes 412 previously page-backed tasks
across 28 exams. All 44 local exam IDs have a revision without structural presentation debt;
this does not certify every historical revision or establish publication. Twenty-four new
packages await UI acceptance. Youth B1 March 2022 still lacks completed audio alignment,
and the three previously truncated B2 recordings remain deferred. Original keys, scoring,
manual/AI-pending responses and source audio are retained. External immutable packages and
source-specific verification receipts remain in ExamSources; real exam content stays out of Git.
See [batch stages and resumption](../tools/exam-digitizer/BATCH.md).

Manual alignment benchmark reports are not required for deployment. Worker image compatibility
and verified-release checks remain enforced. Automated measurement and quality acceptance in
the release pipeline are deferred in [DEFERRED_DECISIONS.md](DEFERRED_DECISIONS.md).
