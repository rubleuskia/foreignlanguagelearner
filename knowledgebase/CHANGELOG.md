## 2026-12-23 — Parallel alignment workers, queue place and time left

- The number of cloud alignment workers is now a setting: CDK context `bookWorkerLimit` (1..10, default 1), Lambda env
  `BOOK_WORKER_LIMIT`, settable from Cloud Control. It stays 1 now and becomes 5 at the App Store release (production
  checklist). `BookScale` wakes one worker per runnable job up to the limit, keeps scale-to-zero, and the concurrency
  alarm follows the limit. Starvation is measured by new claims (`claimed_at`), so a long book no longer blocks launches.
- Job views (`/v1/book-alignments`, its list, the operator's catalog import status) return `queue_position`,
  `workers_busy` and `remaining_seconds`. iOS and Android show "All alignment servers are busy. Your book is #N in the
  queue." or "Waiting in queue: #N" and "About … left" next to the status, in the catalog and in Audio and text.
- `BookEstimate` holds the time model (7 s + 0.44 × audio length on 2 vCPU; 5/90/5 % stages) and simulates the queue. The
  worker stores the decoded audio length and moves aligning progress from 35 to 85 % from the engine's log lines.
- Needs a new worker image and an operator deployment; not deployed. Decision in `DECISIONS.md`; `PROJECT.md`, the cloud
  alignment doc and the production checklist are updated.

## 2026-12-23 — Free book limits and the Premium entitlement (stage 1 of the subscription)

- Signed-in accounts can browse the whole Wolne Lektury catalog on iOS and add 3 of its books for free, for life; before,
  only the operator could. They can also import 3 own books for free. Deleted books still count, retries do not.
- Adding a book now needs Google sign-in. Someone without a place sees the new Premium screen before choosing files; the same
  screen in Settings shows the places used. Premium is not on sale yet: there is no purchase, price or StoreKit code.
- Backend: `POST /v1/library/personal-books`, `library` in `GET /v1/me`, `CATALOG_BOOK_LIMIT` and `PERSONAL_BOOK_LIMIT`,
  and a Premium entitlement record that lifts the limits. Not deployed; it must be deployed before the app build.
- Catalog books are added already aligned, and cloud alignment serves own uploads only: ordinary accounts see and import only
  prepared books (`409 BOOK_NOT_PREPARED` otherwise) and never start cloud compute for the catalog.
- **Audio and text** is now the first choice when adding a book on iOS and is open to every signed-in account: choose one or several
  audio files and a TXT/EPUB, press one button, and the cloud synchronizes them. It uses the same 3 free own-book places;
  Premium has 20 audio hours a month. A failed alignment gives the place back. Uploading ZIP archives for new books is removed.
- Backend: alignment jobs belong to a person (`user-{trial key}`), with `ALIGNMENT_HOURS_LIMIT`, `ALIGNMENT_IN_PROGRESS` and
  `ALIGNMENT_DAILY_LIMIT`. It needs a new worker image. Android keeps its operator alignment screen.
- Android does not enforce the limits yet. Decision recorded in `DECISIONS.md`; `PROJECT.md` and the production checklist
  are updated.

## 2026-12-23 — Parallel text and "Ask about the sentence" on iOS, Android and the backend

- The book reader's "Aa" menu gains a **Parallel text** section replacing the session-only Auto translate
  toggle: four modes remembered per book (Off, On tap, Under the sentence, Two columns) and three device-wide
  switches (Only sentences with new words, Audio first, Translate ahead — next 3 pages, Wi‑Fi only). The page
  modes paginate with the translation heights (iOS: `ParallelTextPlan` + `ParallelTextSpacing` shared by
  `BookTextPagination` and `TranscriptLayoutManager`; Android: a plan-aware page measurer and one text block
  per sentence); "Audio first" reveals translations as the narrator reaches them and shows "…" before;
  "Translate ahead" queues the next pages' sentences after the visible ones without learning words or
  blocking turns. Contract and strings in `docs/PARALLEL_TEXT.md`.
- The selection dock shows the sentence translation as a third line and offers **Ask** for every sentence
  (translated or not): a sheet with the sentence and its audio, the chips "Why this form?" (with a selected
  phrase), Grammar, Other meanings, Say it simpler, a free question (≤ 300), "Thinking…", the answer, the
  footer "Answered by the app server · N of M questions left today", "Add to Dictionary with audio" and
  "Save answer" (appends `Q: …` / `A: …` to the entry's note). iOS: `SentenceQuestionView`,
  `SentenceQuestionService`, `AccountTranslationClient.askSentence`; Android: `SentenceQuestionSheet`,
  `SentenceQuestionGateway`, `AccountTranslationClient.askSentence`.
- Backend: `POST /v1/sentence-questions` (kind `question`, exact body with nullable `selected_text` and
  `question`, result `{"answer"}` ≤ 1500), per-person daily quota `QUESTION_DAILY_LIMIT` (CDK
  `questionDailyLimit`, default 30, Cloud Control allowlist) with an index-safe admission failure mapping,
  refund on failure and `question_quota` in the envelope; `429 QUESTION_LIMIT_REACHED` maps to "You have used
  today's questions. More tomorrow." on both clients. The route count in `CloudStackTests` is 25; the
  anonymous health probe now also covers `/v1/listening-choices`. `docs/OPERATOR_CLOUD.md` documents the
  quota; `docs/PRODUCTION_CHECKLIST.md` asks to set `questionDailyLimit` from measured cost.
- Android also fixes the reader marking words retained on the visible page as known (it now subtracts the
  coordinator's retained forms like iOS) and exposes translation text in `AutoTranslationUiState`.
- Android practice publishes the summary in the same update as the last answer: before, the last card stayed
  answerable for a moment and a second answer could be recorded (the CI failure of `LearningSessionViewModelTest`).
- Decision recorded in `DECISIONS.md` (parallel text: mode per book, options per device; question quota).
  `PROJECT.md` describes the new reader behaviour and the new backend route.

## 2026-12-23 — Local bulk alignment of the catalog

- `ForeignLanguageLearner.BookWorker` gains `catalog-export` (saves the active catalog generation) and
  `catalog-align` (aligns catalog books on this computer with the cloud worker's pipeline, resumable, parallel).
  Provider staging moved from `CatalogWorker` into `CatalogStaging`, whose S3 source cache is optional.
  See `docs/CATALOG.md#local-bulk-alignment`.
- The bulk run of the remaining catalog books moved off Fargate after 387 books; it runs locally about nine
  times faster per process. `catalog-publish` uploads finished local books to the library bucket and records
  their import jobs as succeeded without queueing them, so the app downloads them like cloud results.
- Alignment no longer fails with `INVALID_TIMINGS` on a free-standing hyphen merged into the next word by the
  engine, and text-only books whose EPUB is generated per request no longer fail with `SOURCE_CHANGED`; both fixes
  apply to the cloud worker too. Audio that does not narrate the text (sung carols, stub collection texts, other
  editions, dialect) is deferred in `docs/FUTURE_IMPROVEMENTS.md`.
- Decision recorded in `DECISIONS.md` (bulk catalog alignment runs locally).

## 2026-12-23 — Long catalog books: deployed and measured on Fargate

- v0.0.1-backend.438 (worker image `sha256:2f621f52…`) is in production. *Wesele* (3.94 h, 107 tracks, formerly
  `INPUT_TOO_LARGE`/`TRACK_LIMIT_EXCEEDED`) succeeded with review in 89 minutes: 54 chapters, word timings in
  every chapter, peak service memory about 1.4 GiB of 8 GiB. The other 159 long books are queued after the short
  ones. Measurements are in `docs/CATALOG.md#long-books`.
- No decision changed.

## 2026-12-23 — Android: the first book download of a fresh install works, and the practice answer updates atomically

- `BookDownloadService` wrote into `cacheDir/downloads`, which nothing created, so on a fresh install the built-in
  library failed with "Could not download the book. Please try again." before requesting a byte (seen on the
  emulator after the instrumented suite wiped the app data). The service now creates its folder; a regression test
  downloads into a missing folder.
- `LearningSessionViewModel.answer` published the undo of an answer and the advanced round in two updates, so an
  observer could see the new undo next to the old round; on the CI runner
  `LearningSessionViewModelTest.answersAdvanceTheRoundUndoRestoresItAndCompletionSummarisesIt` caught that
  intermediate state (`rightAttemptCount` still 0) and failed `main`. One update now carries both.
- No decision changed.

## 2026-12-23 — Android: the six open seams closed (no decision or project overview changed)

- The reader's "Report a sync issue" (⋮ menu, timed chapter in track mode) opens `SyncReportSheet` instead of a
  stand-in toast: `ReaderViewModel.reportSyncIssue` captures the moment first — the item, the active track, its
  transcript and the player's position, rate and playing state — pauses the audio, and `ReaderUiState.syncReport`
  hosts the sheet in `ReaderDialogs`, as `BookReaderView.syncReportButton` does. The thank-you alert follows a sent
  report (`onSent`); closing the sheet forgets its form, so the next report starts afresh.
- The library's "+" menu gained "Cloud alignment" (`Route.CloudAlignment`, tag `library.cloud-alignment`) in the
  iOS order between "Add book" and "YouTube video"; iOS does not gate the entry and neither does Android, the
  alignment screen asks for the account itself.
- Listening practice asks the account backend for its answer options: `PracticeModule` binds
  `ListeningChoicesGateway` to `AccountListeningChoicesGateway` over `AccountTranslationClient.listeningChoices`
  (`ListeningRequest` → `ListeningInput`), gated like the dictionary's cloud gateways — cloud analysis off is
  `missingConfiguration`, a guest is `unauthorized` before any request — and the round keeps falling back to the
  offline distractors on any `ContextAnalysisException`. `UnavailableListeningChoicesGateway` stays as a test double.
- The practice tip ("Practise your phrases", `OnboardingStep.PRACTICE`) shows under the heading of `RoundStartSheet`
  once the language has phrases, as on iOS.
- `AccountModel` refuses sign-in, "Switch account", sign-out and "Delete local data" while the active profile's
  catalog downloads (`CatalogActivity` over `CatalogModel.busy`), with the iOS message "Wait for catalog downloads
  to finish before changing the account."; the guard lifts with the download.
- One device DataStore per process: `DeviceDataStore` in `data/settings` keeps the `device.preferences_pb` store
  keyed by file, `DataModule` only wraps it in `DeviceSettings`. Instrumented tests, which get a fresh Hilt
  component per test, no longer fail with "There are multiple DataStores active for the same file"; unit tests keep
  their own stores on temporary files. The profile DataStore (`ProfileDefaults.preferences_pb`) needs the same
  guarantee, so `ProfileScopeManager` keeps one open profile per process: opening a profile closes the one another
  manager still holds (the previous test's Hilt component, whose process-wide DataStore crashed the instrumentation
  run at the tour test and cut the suite short). The instrumented suite on the emulator now runs through: 21 tests,
  20 pass, `tipsCanBeDismissedAndResetWithoutDeletingBooks` stays ignored.
- Tests: `ReaderViewModelTest` (the capture and the pause), `SyncReportViewModelTest` (a sent moment is captured
  anew, `reset`), `AccountGatewaysTest` (the listening gate and the input conversion), `AccountModelTest` (the
  catalog guard). The plan's status rows for phases 0, 6, 9 and 11 record the closures.

## 2026-12-23 — Flaky PlaybackControllerTests: pause a player that has started, close the WAV before opening it

- Tests: follow-up to the 2026-12-22 fix of `testSeekAndRateWaitForActivationThenStartAtLatestRate`, with the
  mechanism pinned down. The media server starts playback asynchronously and then reports the new rate and status
  on the main queue (`__avplayer_fpNotificationCallback_block_invoke`); those reports overwrite the zero that a
  `pause()` has meanwhile set on the client, so a pause issued before they land reads back as the old rate for
  about 40 ms (a play command queued on a still-loading `AVPlayerItem` is applied only when the item is ready,
  which widens the window to the whole load). The test paused as soon as `rate == 2`, which the client reports at
  once while the player is only `waitingToPlayAtSpecifiedRate`. A system interruption only pauses a player that is
  playing, so the test now waits until playback has progressed (`position` moved by the periodic time observer,
  which the main queue delivers after the start reports) before the simulated interruption; the relaxed assertion
  from the earlier fix stays.
- Tests: the same file's `open` helper handed the generated WAV to the player before the `AVAudioFile` that wrote
  it was released, and the file is closed (its header completed) only on release. The media server then sometimes
  read a file with an empty data chunk (`FFR_AudioFile err=-12842`): the item was `readyToPlay` with an error and
  no progress, which also set `errorMessage` in `testPauseWhileActivationWaitsKeepsUILiveAndRejectsLateStart`
  (1 run in about 100). The writer is now released before the player opens the file, as
  `ReadingVocabularyTests` already did. The class passed 40 of 40 local runs afterwards.
- Not changed: `PlaybackController`. Telling the player to play only once its item is `readyToPlay` was tried and
  rejected: on the simulator an item often stays `unknown` for seconds unless a play command is sent (the command is
  what starts its preparation), so the gate would leave a cold start hanging. Replacing `playImmediately(atRate:)`
  with the `rate` setter does not avoid the stale report either (3 of 20 runs). A user who pauses while a file is
  still opening can therefore hear the same short burst once it opens; it is AVFoundation behaviour and is left as is.
- No decision or project overview change.
## 2026-12-23 — Android core tests name every sub-case (no decision or project overview changed)

- `android/core` now runs 311 JUnit tests instead of 185: the 26 tests that looped over inputs (invalid subtitles,
  manifest bodies, archive paths, ISO-8601 shapes, manual audio ranges, dictionary and vocabulary backup mutations,
  grapheme clusters, context-analysis ranges, listening choices, golden fixtures) are `@TestFactory` methods that
  produce one dynamic test per input through the `TestCases` helper, so a report names the failing input while the
  iOS test name stays the prefix. `InterfaceLanguageTests.testResolvedKeepsSupportedLanguagesAndFallsBackToRussian`
  is ported; the Polish string coverage half stays with the app resources.
- The phase 1 row of `docs/ANDROID_IMPLEMENTATION_PLAN.md` records this and that the remaining iOS candidates
  (`ReaderSelectionTapTests`, `CrossPageSelectionTests`, `SyncReportTests`, `VocabularyIndexTests`) already live in
  `reader`, `network` and `data` next to their implementations.

## 2026-12-23 — Two Android CI flakes on main fixed

- `ContextAnalysisServiceTest.oneRunsOneWaitsAndTheThirdIsBusy` raced on the runner: one `yield()` after launching
  the second request did not guarantee it was queued, so the third request waited instead of being refused and
  the 5 s timeout surfaced as a `ClassCastException`. The service now exposes an internal `isSaturated` flag and
  the test waits for it.
- Robolectric classes (`ActivityScreenTest`, `ActivityViewModelTest`) failed when the runner could not download
  the `android-all-instrumented` image into `~/.m2` mid-run; the `android` CI job now caches
  `~/.m2/repository/org/robolectric` keyed by the version catalog.
- No decision changed.

## 2026-12-23 — Android phase 11: onboarding tips, the first-run tour, tablets, accessibility (decision recorded in DECISIONS.md)

- Android onboarding (`android/app/ui/onboarding`, the port of `OnboardingViews.swift`): the four tips with the iOS
  keys (`onboarding.v1.reading|synchronization|dictionary|practice`, `onboarding.enabled`, `onboarding.skipped`,
  `onboarding.generation` in the profile DataStore — `ProfileSettings.onboarding`, `markOnboardingCompleted`,
  `resetOnboarding`), the same order, copy and triggers: "Your first phrase" above the reader's text, "Read along
  with audio" once playback started on a timed chapter, "Your personal dictionary" at the top of the Dictionary tab
  when it has phrases. A tip is a lightbulb button that unfolds a card with "Got it" and "Skip tutorial" under it
  (inline rather than a popup window, so it scrolls with the host and keeps the TalkBack order); it opens by itself
  on a fresh profile and after "Reset tips". The practice tip (`OnboardingStep.PRACTICE`, the top
  of `RoundStartSheet` on iOS) waits for the phase 6 round-start screen. Settings gained "Help and tutorial" (the
  "Quick guide" page `Route.QuickGuide`, "Show tips", "Reset tips" with the iOS confirmation lines).
- The guided tour (`android/app/ui/tour`, the port of `GuidedTour.swift`): `GuidedTour` keeps the two stages, the
  step order, the 700 ms step delay, the shared toolbar card, Back, "Done" completing the stage at once, the keys
  `onboarding.tour.reader.v1` / `onboarding.tour.selection.v1` and the reading tips marked by the reader stage.
  Controls register through an `AnchorRegistry` (`Modifier.anchor("reader.player.rate")`, keyed by the test tags);
  the reader module exposes its "Aa" and dock buttons to the host through `LocalReaderAnchors`. `ReaderTourHost`
  wraps the reader, starts the reader stage on Mały Książę (`builtinLibraryID == saint-exupery-maly-ksiaze`),
  the selection stage after the first tapped word, and draws `TourOverlay`: a scrim with a cut-out around the
  current control and the step card under it. Android's "Mark read" and "Book files" live in the ⋮ menu, so the
  ✓ and ⋮ steps both point at it (the iOS copy is kept).
- Tablets: from 800 dp the library shows the shelf beside the book page (`LibraryScreen` two columns, the recent
  book open by default; `BookDetailScreen` now takes the item id through an assisted `BookDetailViewModel`) and
  the reader hosts the player beside the text as in landscape (`isWideWindow()` in `ui/common/WindowWidth.kt`).
  `NavigationSuiteScaffold` already switches to the rail; the Activity dashboard keeps its 800 dp wide layout.
- Accessibility: the Android-only Settings section "Accessibility" with "Differentiate without colour", which
  drives `reader.differentiate-without-color` (iOS reads the system setting). Tips and tour cards scroll when the
  font scale makes them taller than 500 dp. New test tags: `onboarding.<step>`, `onboarding.got-it`,
  `onboarding.skip`, `tour.<step>`, `tour.next`, `tour.back`, `tour.skip`, `settings.reset-tips`,
  `settings.show-tips`, `settings.quick-guide`, `settings.differentiate-without-colour`, `library.two-column`.
- `BookPagedTranscript` no longer crashes when the page count shrinks while the pager lays out (the pager reads the
  count at layout time, the content lambda held the previous list): the reading tip folding above the text
  re-paginates during the fold animation and hit it. The instrumented tips scenario
  (`tipsCanBeDismissedAndResetWithoutDeletingBooks`) is `@Ignore`d: the DataStore write and the re-pagination
  land on the main thread after Espresso reports idle, and Compose's semantics check refuses that commit while the
  test thread walks the tree; the flow is covered by the Robolectric tests and was checked by hand.
- UI-test fixtures: `onboarding` (tips and the tour allowed and reset, as `--onboarding-fixture`) and `russian-ui`
  (the interface starts in Russian, as `--test-russian-ui`); without `onboarding` UI tests see no tips.
- Tests: `ProfileSettingsOnboardingTest` (data), `GuidedTourTest` (the port of `GuidedTourTests` plus groups,
  Back and absent controls), `OnboardingStepTest`, the Compose tests `OnboardingTipTest`, `ReaderTourHostTest`,
  `SettingsSectionsTest`; the instrumented `OnboardingFlowTest` gained the tips-reset and tour scenarios of
  `OnboardingFlowTests.swift`, and `InterfaceLanguageFlowTest` is the port of `InterfaceLanguageFlowTests.swift`.
  Note for the emulator: the instrumented suite can run only one test per process, since Hilt builds a new
  component for every test and `DataModule` opens a second DataStore on `device.preferences_pb` while the first is
  still active ("There are multiple DataStores active for the same file"); run classes with `#method` until the
  device DataStore becomes process-wide. A UI-test launch now stores its fixture language (`russian-ui` → `ru`,
  otherwise `en`) in `interface.language.v1` instead of forcing it on every `onCreate`, so a language chosen in
  Settings during a test survives the activity recreation.
- Project overview unchanged.

## 2026-12-23 — Long Wolne Lektury books fit the cloud worker (decision recorded in DECISIONS.md)

- All 160 catalog books the worker used to reject (more than 100 MB of MP3, four of them also more than
  100 tracks; 1,484 h of audio, up to 50.7 h) are now within its limits. Catalog imports get their own input
  bound, `BookRepository.CatalogArchiveLimit` = 2,000,000,000 bytes (`BookInputLimits.Catalog`; expanded
  input +100 MB), and accept up to 500 source tracks; client uploads keep 100 MB. The staged catalog ZIP is
  stored, not deflated.
- A catalog book with more than 100 tracks is packaged in at most 100 chapters, the iOS/Android importer
  limit: `BookPackage.ChapterRuns` joins neighbouring tracks into equal runs and the chapter title lists their
  titles separated by " / ". Books with up to 100 tracks are packaged exactly as before.
- Guided alignment (`tools/subtitle-aligner/guided.py`) no longer holds the whole book in memory: it decodes
  the audio once to a raw 16 kHz PCM file, transcribes it in windows of at most 20 minutes and aligns each
  passage read from that file; measured locally, peak memory is about 1.7 GiB whatever the length (it used to
  grow by about 183 MiB per audio hour, about 10 GiB for 50.7 h). Passage matching over more than 20,000 words is split first at words that
  occur once in both the text and the transcription; a 460,000-word book takes about a second instead of
  not finishing in 17 minutes. Shorter books keep the exact `difflib` matching. The guidance transcription kept in
  `alignment.json` now holds only each word's text and times.
- The worker task stays at 2 vCPU / 8 GiB / 40 GiB. Estimates for running the 160 books (≈670 worker hours,
  ≈28 days, ≈$90) are in `docs/CATALOG.md#long-books`. A new worker image and a deployment are needed;
  nothing is deployed by this change. The iOS message for `TRACK_LIMIT_EXCEEDED` still says 100 chapters
  (production checklist). Project overview updated in PROJECT.md.

## 2026-12-23 — Fix the Android publish workflow that GitHub rejected on push

- `.github/workflows/publish-android.yml` set `ANDROID_UPLOAD_KEYSTORE_PATH` from `runner.temp` in the job-level `env`,
  where the `runner` context is not available; GitHub refused the file and every push to `main` produced a failed
  "Publish Android" run with no jobs. The path is now written to `GITHUB_ENV` by the first step. `actionlint` is
  the check (`brew install actionlint; actionlint .github/workflows/*.yml`) and passes for every workflow.
- No decision and no project overview changed.

## 2026-12-23 — Android: the phase seams are wired to their real implementations (no decision or project overview changed)

- `TranslationModule`: `ContextAnalysisGateway` and `WordExplanationGateway` are `AccountContextAnalysisGateway` /
  `AccountWordExplanationGateway` over the `network` module's `ContextAnalysisService` (one running request, one
  pending, `busy` for a third, the diagnostics log) and `WordExplanationService` (the 200-record cache). Cloud
  analysis off stays `missingConfiguration` from the services; a guest profile with cloud analysis on is refused as
  `unauthorized` before anything is queued (`AccountPresence`, bound in `AccountModule` over the active profile), so
  the coordinators' `needsSetup` and the reader's "Learn how" toast see the same two codes as on iOS. The
  `UnavailableContextAnalysisGateway` defaults are no longer bound.
- `LevelChangeSink` is `ActivityLevelChangeSink` in the profile component: a level set on the phrase page or by a
  practice answer becomes a `levelChange` row of the same profile's `ActivityHistoryRepository`
  (`ActivityHistory.levelChange`), which also drops the statistics cache.
- Reader: `ReaderDictionaryActions` is reshaped around `SelectionTranslationPreview` and bound to the one
  `SelectionDictionaryActions` (`ui/dictionary`) over the profile's `DictionaryStore` and `SelectionTranslationCache`:
  "Add to Dictionary" stores the phrase at once through the selection coordinator and lets the contextual result or
  the on-device fallback fill it in, "Undo" is the coordinator's `undoSave`, "In Dictionary" is `DictionaryStore.
  existing`, the quick translation under the selection is the saved one, else the ML Kit one when the pack is
  installed, replaced by the contextual result when it arrives; "Explain" is offered when cloud analysis is on and an
  account is signed in. `ReaderActivityTracking` forwards to the activity phase's `ActivityTracking` (the reader
  already switched between `startReading` and `startListening` on play/pause through the seam; playback of the
  YouTube reader did the same directly).
- "Explain" and "Sentence" open `SelectionExplanationSheet`, the Android form of `SelectionTranslationView`: the
  original, the contextual translation with the word breakdown (or the saved sentence translation), the source
  sentence, the book, "Add to Dictionary", "Retry"; a failure that signing in or enabling cloud analysis fixes shows
  "Contextual translation is not set up." (There is no separate word-explanation sheet in `ui/dictionary`; word
  explanations stay the inline rows of the phrase page, as on iOS.)
- The reader now drives `BookAutoTranslationCoordinator`: `open` with the book, `pageVisible` from the pager and on
  every transcript load (`"full"` or `"track:<id>"` as the source scope), `leavePages` when the layout is vertical,
  `refresh` on a vocabulary revision, `close` with the screen; the marked `translatedSentences` reach
  `BookPagedTranscript` / `VerticalTranscript`, `allowManualTurn` asks `requestManualTurn` and the refused turn shows
  "Translations in progress"; a status line under the top bar shows "Translating page…" or the first failure with
  "Retry". The "Auto translate" switch of the "Aa" menu is the coordinator's switch; the existing profile setting
  `reader.autoTranslate` remembers it and switches it on when the book opens (iOS keeps it per process only).
  A selection inside an auto-translated sentence carries it, so the dock offers "Sentence".
- YouTube: the separate `YouTubeDictionaryActions` seam is gone; `YouTubeReaderViewModel` owns a
  `ReaderSelectionActions` over the same `ReaderDictionaryActions` (no phrase audio, so no "Listen"), with the same
  toast, sheet and "The transcript changed" alert as the book reader. The Library "+" menu gains "YouTube video"
  (`library.youtube`, opens `Route.YouTubeImport()`), and `Route.reader(item)` sends items with `youtubeVideoID` to
  `Route.YouTubeReader` and the rest to `Route.Reader` from the shelf, the book page and the phrase page's
  "Open the book" (`ReaderView.swift`).
- Tests: `AccountGatewaysTest` (cloud off → `missingConfiguration`, guest → `unauthorized` without a request,
  signed in → result), `ActivityLevelChangeSinkTest` (a level set through `DictionaryStore` is an activity record),
  `SelectionDictionaryActionsTest` (save, undo, the quick translation order, the Explain sheet states on in-memory
  Room), `RouteTest` (the reader dispatch); `ReaderViewModelTest` runs with a real `BookAutoTranslationCoordinator`
  whose gateway is unconfigured.
- Fix found while checking on the emulator: `BookPagedTranscript` crashed with `IndexOutOfBoundsException` when the
  page list was re-paginated to more pages (leaving the reader for a tab brings the bottom bar back and shrinks the
  page), because the pager read the new page count before the `key` lambda saw the new list; the key now falls back
  to the index for a page the stale list does not have.

## 2026-12-23 — Android phase 12: the release pipeline to Google Play and the release documents (decision recorded in DECISIONS.md)

- `.github/workflows/publish-android.yml`: a manual run (`version` X.Y.Z, `version_code` or the run number, `track`
  internal/alpha/beta, `release_status` completed/draft) that executes the CI workflow on `main`, then in the
  `google-play` environment installs JDK 17 and the SDK components, decodes the upload keystore from
  `ANDROID_UPLOAD_KEYSTORE_BASE64` into the runner's temporary directory, builds `:app:bundleRelease` with
  `-PversionName/-PversionCode`, uploads `app-release.aab` and `mapping.txt` (deobfuscation file) to the track with
  `r0adkll/upload-google-play` pinned to the v1.1.5 commit and `PLAY_SERVICE_ACCOUNT_JSON`, removes the keystore in
  an always-run step and keeps the bundle and the mapping directory as the artifact `android-release-<run>-<attempt>`
  for 30 days. Missing secrets stop the run at "Validate configuration".
- `android/app/build.gradle.kts`: `versionName`/`versionCode` from the Gradle properties (`0.0.1 (1)` without them);
  the signing config `upload` exists only when `ANDROID_UPLOAD_KEYSTORE_PATH` and the three secrets are set
  (environment or `-P` properties of the same names) and the Release build otherwise uses the debug keystore, so
  `assembleRelease` in the CI job and `bundleRelease` on a developer machine work without secrets (such a build is
  debug-signed and not accepted by Play); `bundle.language.enableSplit = false` keeps ru/en/pl in the base module.
- Documents: `docs/RELEASING.md` gains the Android section (versioning, Play App Signing and the upload key, the
  `google-play` secrets, the service account, running the workflow, where `mapping.txt` goes, promotion from internal
  testing); `docs/PRODUCTION_CHECKLIST.md` "Google Play" lists the owner actions (app record, Play App Signing and the
  upload key, the GitHub secrets, the service account, the first draft upload, the target API level, listing, Data
  safety, content rating, the account-deletion web link, third-party notices) and keeps the earlier Android items;
  `knowledgebase/PROJECT.md` describes the Android client as the second client (modules, what is shared, what differs,
  the release path) and adds `android/` to the repository map; `docs/THIRD_PARTY_NOTICES.md` lists the Android
  dependencies with their licences (AppAuth and Vico from the plan are not used); `android/README.md` gains the
  Release section; the plan's status table splits phase 12 from phase 11.
- Verified: the workflow YAML parses; `./gradlew :app:assembleRelease :app:bundleRelease` without secrets (debug
  certificate, `0.0.1 (1)`) and with a throwaway keystore plus `-PversionName=0.1.0 -PversionCode=42` (the test
  certificate, `0.1.0 (42)`). `actionlint` is not installed locally.
- Not in this PR: every Play Console, Google Cloud and GitHub action (listed in the checklist); the workflow has not
  run against Play yet.

## 2026-12-23 — Android phase 6: practice rounds, listening practice and the cooldown settings (decision recorded in DECISIONS.md)

- Android `data/learning`: `LearningSessionStore` over the `core` round objects — the pool from `DictionaryStore`
  (listening misses first, then reviews, then new phrases with the preview pass), cooldowns from the practice settings
  under the iOS `learning.cooldown.level.N` keys with the 24/72/96 h defaults, the checkpoint through
  `LearningRoundCheckpoint` on `PreferenceSnapshot` under `learning.unfinished-round.v1` per source language, the
  answer written in one Room transaction (level + `levelChangedAt` on the entry, the `level` event in the activity
  history), undo within 3 s that reverts the event, listening misses cleared on answer, "add resting phrases",
  `nextReview` for the summary. `ListeningSessionStore` (up to 10 translated phrases with resolvable audio, 4 choices
  from `ListeningChoicesGateway` when cloud analysis is on, else 3 local distractors, `Unavailable` below that;
  misses recorded through `ListeningMisses`). `ListeningChoicesGateway` is a `fun interface` with `ListeningRequest`
  in `data`; the app binds `UnavailableListeningChoicesGateway` until the account client is wired (one binding).
  `PracticeSettings` (cooldown hours, draft parsing, the swipe-hint counter).
- Android `app/ui/practice`: `RoundStartSheet` (unfinished round, size picker, "add resting phrases", the ready/new
  summary and the time estimate, link to the cooldown settings), `LearningSessionScreen` (the preview of new phrases
  with I know it / Learn / next level / skip, the recall card with reveal, swipe right = right and left = wrong with
  the iOS thresholds 30/80 dp and the 1.5× horizontal ratio, the swipe hint on the first three reveals, Undo in a
  snackbar for 3 s with the level and the next-repeat time, "N of M" progress, phrase/sentence audio through
  `PhraseAudioPlayer`, the context quote with "show the whole passage", "meaning in context" with generate/use,
  the translation editor, the completion summary with level transitions, "5 more phrases", the back interception
  with a Leave/Stay dialog), `ListeningPracticeScreen` (play, four options, right/wrong feedback, next/finish, the
  summary), `PracticeSettingsSection` (hours for levels 1–3, validation, "Save cooldowns") added to the settings
  screen. `Route.Practice(resume)` and `Route.Listening` open the real screens; the placeholders are gone.
  `PracticeModule`/`ProfilePracticeModule`/`PracticeServices` in `app/di`. Android-only strings for the leave dialog
  in `strings_android.xml` (ru/en/pl).
- Tests: `LearningSessionStoreTest` (pool order and the preview split, the answer transaction with the activity
  event, resume from a fresh store, checkpoint clearing, backfill of level dates, undo and its expiry),
  `ListeningSessionStoreTest` (audio and translation gates, the 10-card cap, gateway vs local options, misses),
  `PracticeSettingsTest`, `LearningSessionViewModelTest`, `ListeningPracticeViewModelTest` and the Compose
  `LearningSessionScreenTest` (a two-card round: swipe right, undo, swipe left, finish; the Back dialog).
- Verified: `./gradlew :data:testDebugUnitTest :app:testDebugUnitTest detekt lint assembleDebug`.
- Not in this PR: the `ListeningChoicesGateway` binding to the account translation client, the audio recorder of the
  activity tracker for the practice screens, and an instrumented round on the emulator (the round runs on Robolectric).

## 2026-12-23 — Android phase 9: the Catalog tab, the cloud alignment wizard and the sync report sheet (decision recorded in DECISIONS.md)

- Android: `CatalogModel` (`android/app/src/main/kotlin/.../catalog`, the port of `CatalogService.swift`) keeps the
  free shelf and, for operators, the Wolne Lektury catalog: pages follow the cursor and a repeated cursor is refused,
  the first pages and the ready shelf show before the remaining pages finish, a forced refresh keeps the complete
  snapshot until its replacement is ready, a failed pagination is not cached, an empty refresh clears removed books.
  `CatalogCache` writes `BookCatalog/metadata.json` under the profile's caches root with the iOS keys (`version`,
  `api`, `snapshot`, dates as seconds since 2001) and treats it as fresh for one hour. Imports started from a book
  page go to `CloudAlignment/catalog-imports.json`; `CatalogPoller` asks `book-alignments/{id}` every five seconds
  while the process is in the foreground and downloads the result only for imports started in this session
  (`suspendAutomaticDownloads` when the app leaves the foreground); the downloaded `.book.zip` goes through
  `LibraryBookImporter.importPackage`. `CatalogModel.busy` is the "Wait for catalog downloads to finish before
  changing the account" guard for `AccountModel` (not wired yet).
- `CatalogScreen` (`android/app/ui/catalog`): search, genre chips, the ten shelves of `CatalogView.shelves` with up to
  twenty cards each, the genre page, the book page with excerpt, chapters, collection and the per-book import state
  ("Open book", progress, "Download and import book", "Add to library"), the import queue; guests and ordinary
  accounts see the free shelf with "Add your own book". Covers load from `https://wolnelektury.pl` only.
- `CloudAlignmentFiles` (`android/data/cloud`, the port of `CloudAlignmentFiles.swift`) stages the selected audio,
  ZIP, TXT or EPUB with the iOS checks and messages and builds `input.zip` (`audio-%04d.<ext>` in natural order or
  `audio.<ext>`, `text.txt|epub`, `input.json`) with its size and SHA-256, refusing more than 100 MB.
  `CloudAlignmentModel` (`android/app/.../cloud`) is the wizard: `draft.json` with the iOS keys survives restarts,
  the package is built once, the request is created once with the idempotency key, the PUT runs while the job is
  `awaiting_upload`, `refresh` completes a PUT that finished before a kill and lists the requests. The wizard and
  the request page are `Route.CloudAlignment` and `Route.CloudAlignmentJob`; the library's menu entry comes with the
  library screen. A finished result is imported directly (`CloudAlignmentImporter`) instead of opening the wizard.
- `SyncReportSheet(source, track, document, playback, onDismiss)` (`android/app/ui/syncreport`) captures the moment
  once when it opens, offers the five kinds, trims and clips the comment to 1000 characters and sends through
  `SyncReportService`; `SyncReport.currentClient(BuildConfig.VERSION_NAME)` names the client. The reader wires it.
- Tests: `CloudAlignmentFilesTest` (data), `CatalogCacheTest`, `CatalogModelTest` (the `CatalogLoadingTests` cases
  with a fake browser and a gate), `CloudAlignmentModelTest`, `SyncReportViewModelTest`, `CatalogViewModelTest`,
  and the Compose tests `CatalogScreenTest` and `SyncReportSheetTest`.

## 2026-12-23 — Android phase 10: YouTube import, reader and share intents (decision recorded in DECISIONS.md)

- Android `data/youtube`: `YouTubeImport`, the port of `Shared/YouTubeImport.swift` (`videoID(url)` for `youtu.be`,
  `/watch?v=`, `/shorts/`, `/embed/` on HTTPS YouTube hosts only; `validated()` with the same limits — 11-character
  id, title up to 500 characters, BCP 47 language, duration up to 24 h, up to 100 000 monotonic cues inside the
  duration and 5 MB of text; `fromCapture(json)` turns the script's `{ "error": … }` into the same message the iOS
  app shows), `YouTubeBrowserPolicy` (the allowlist `youtube.com`, `*.youtube.com`, `consent.google.com` over HTTPS),
  `YouTubeCoverService` (`maxresdefault.jpg`, then `hqdefault.jpg` from `i.ytimg.com`, re-encoded by
  `BookCoverService`; optional, 6 s timeouts), `YouTubeImportService.add` (a `youtube` item without a media file,
  the cues as its timed segments, the thumbnail as `cover.jpg`, idempotent on the capture id) and
  `YouTubeTranscriptUpdateService.replace` (same video and primary language required, optional expected revision;
  keeps the identity, position, cover and dictionary entries, resets the reading offset and completion, clears the
  entries' cue indices, new `resourceRevision`; one Room transaction).
- `YouTubeImportScreen` (`Route.YouTubeImport(url?, replacingItemID?)`): paste a link or "Open YouTube", the capture
  browser on `m.youtube.com` with `Shared/YouTubeCapture.js` injected when a page starts and run by "Get subtitles"
  (the JSON returns through `addJavascriptInterface`, capped at 10 MB), the review with "Captured subtitles: …",
  "Choose different subtitles" (as on iOS: switch the track in the player and capture again), "Add to library" or
  "Replace subtitles"; unsupported subtitle languages and the script's errors are shown with the iOS messages.
  Test tags repeat the iOS identifiers (`youtube.link`, `youtube.open`, `youtube.browse`, `youtube.capture`,
  `youtube.save`, `youtube.actions`, `youtube.update-subtitles`).
- `YouTubeReaderScreen` (`Route.YouTubeReader(itemID)`): the iframe player page (`assets/youtube_player.html`) with
  the `FllYouTube` bridge posting `{time, playing}` every 200 ms into `YouTubePlayback`'s `StateFlow`, autoplay from
  the saved position, the "Tap Play in the video…" hint when autoplay is blocked, the player error line, play/pause
  and ±10 s, the `reader` module's `VerticalTranscript` with the active cue and the selection dock; selecting pauses
  the video, the position is saved every 5 s of progress and on leave, `lastPlayedAt` when playing starts, reading
  and listening time through `ActivityTracking`. The dock's dictionary buttons call `YouTubeDictionaryActions`,
  bound to a no-op in `YouTubeModule` until the dictionary screens land. `YouTubeResourceMenu`: "Open on YouTube",
  "Update subtitles".
- Share intents instead of a share extension: `ACTION_SEND text/plain` and `ACTION_VIEW` on `youtu.be` and
  `youtube.com` links open the import screen on the video (`YouTubeIncomingLinks`, `MainActivity.onNewIntent`).
  `app/build.gradle.kts` copies `Shared/YouTubeCapture.js` into the assets at build time, so the script exists once.
- Tests: `YouTubeImportTest` (URL cases, timing and limits, capture parsing), `YouTubeBrowserPolicyTest`,
  `YouTubeCoverServiceTest` (fallback, invalid image, offline), `YouTubeLibraryServicesTest` (add with and without
  a thumbnail, the replacement rules), `YouTubePlaybackTest`, `YouTubeImportViewModelTest` (Robolectric, a fake
  capture payload) and `Tests/YouTubeAndroidPlayback.test.cjs`, the port of `YouTubePlayback.test.cjs` run by the
  existing `node --test` step of the cloud-backend job. Left for the shell: the "Add YouTube video" entry of the
  Library add menu and the `Route.Reader` dispatch to `Route.YouTubeReader` for items with `youtubeVideoID` (one
  line each, owned by the library and reader screens). Project overview unchanged.

## 2026-12-23 — Android phase 3/4: the reader screen, Room playback positions, reader settings (decision recorded in DECISIONS.md)

- Android `app/ui/reader`: `ReaderScreen` replaces the stub (`ReaderStubScreen` deleted). The port of `BookReaderView`,
  `ReaderLayoutView` and the local `ReaderView`: its own top bar (title, chapter button `reader.choose-chapter` with
  the active track's title, the "Aa" menu `reader.options`, overflow `reader.actions` with "Report a sync issue" as a
  stub alert, "Mark chapter read" / "Mark whole book read" with the iOS confirmation and word count, "Book files"),
  the active chapter's timed transcript or the full text (`ReadingMode.TRACK` / `FULL`, the "No timed transcript for
  this track" caption), active-cue highlight and follow-audio, `ReaderPlayerBar` (`reader.player`: track title,
  slider with elapsed and remaining time, speed menu, −10 / +10, play / pause), the selection dock wired to
  `ReaderDictionaryActions` with "Added" toast and undo, phrase listening and sentence listening on
  `PhraseAudioPlayer`, the chapter picker sheet keeping the play state, keep-screen-on from
  `PlaybackController.keepScreenOn`, the `POST_NOTIFICATIONS` request before the first play on API 33+, landscape
  with the player beside the text, video tracks with a Media3 `PlayerView` above the text, text-only books without a
  player. Positions and the reading offset are saved every five seconds, on a manual seek of five seconds or more,
  on `ON_STOP` and in `onCleared`; the end of a track marks the chapter read through `ReadingVocabularyStore`.
- `ReaderViewModel` holds every rule; the screen only renders `ReaderUiState`. The seams to other layers are
  `ReaderDictionaryActions` and `ReaderActivityTracking` (`ReaderServices.kt`), bound to no-ops in
  `app/di/ReaderModule.kt`; the profile services come through `ReaderEnvironment` / `ReaderPlayers` so the
  view-model tests run on in-memory Room and a fake Media3 player.
- Android `data/playback`: `RoomPlaybackPositionStore` (the playback module's `PlaybackPositionStore` on the Room
  item: last track, global position, per-track positions in one transaction so a concurrent completion is never
  lost), `ReadingProgressStore` (`readingCharacterOffset`), `TrackTranscriptLoader` (subtitles with the word-timing
  sidecar applied, an eight-entry cache). `PlaybackModule` binds the Room store instead of the in-memory one.
- `ProfileSettings.reader`: `reader.font-scale`, `reader.text-layout`, `reader.highlight-new-words` (the iOS keys) plus
  the Android-only `reader.auto-translate`, `reader.differentiate-without-color`, `reader.follow-audio`.
- Tests: `RoomPlaybackPositionStoreTest` (data), `ReaderViewModelTest` (app, Robolectric: open restores the last track
  and position, the end of a track marks it read and advances, leaving saves the offset and position, a text-only
  book has no player), `ReaderFlowTest` (instrumented: dock after a tap, play / pause toggles, no player for text).
  `app` unit tests now run under Robolectric (`isIncludeAndroidResources`).

## 2026-12-23 — Android phase 5 without the network clients: dictionary store, translation coordinators, dictionary screens (decision recorded in DECISIONS.md)

- Android `data/translation`: `OnDeviceTranslator` with the ML Kit implementation (`MlKitTranslator`: availability,
  translate, explicit model download, never an implicit download), `LanguageModelDownloads` (per-pair download state,
  Wi-Fi only unless the user allows cellular), `DictionaryTranslationCoordinator` (the port of the iOS queue: one job at a
  time, revision fence, `recover` at start, `manual`/`imported` translations are never overwritten, model missing →
  `needsDownload`, unsupported pair → `unsupported`), `SelectionTranslationCoordinator` + `SelectionTranslationCache`
  (save before the translation arrives, late result, undo of the save, on-device fallback when the cloud analysis
  fails), `ContextualTranslationCoordinator` (sentence translation of a saved phrase through the gateway),
  `BookAutoTranslationCoordinator` + `BookAutoTranslationSession` (page sentences with unknown words, cache in
  `sentence_translations`/`book_sentence_translations`, learnt forms written through `ReadingVocabularyStore`, the
  "pending" gate that blocks a manual page turn). The cloud calls go through `ContextAnalysisGateway` and
  `WordExplanationGateway`; the app binds the `Unavailable*` objects (error `missingConfiguration`) until the
  `network` clients land in their own PR. `LevelChangeSink` (`NoOpLevelChangeSink` bound) receives level changes for
  the phase 7 activity history.
- Android `data/dictionary`: `DictionaryStore` (add from a selection with the duplicate check on
  `DictionaryText.normalized`, delete with a 4 s undo window and `ListeningMisses` cleanup, set/promote/demote level
  with `levelChangedAt`, translation, meaning and note, manual audio bounds), `DictionaryListing` (language groups,
  filters, search, grouping by book, level counts, due labels, "next ready" message), `PhraseAudioBoundaryRules`
  (the 5 s window, 0.1 s steps, shift amounts), `ProfilePhraseAudioEnvironment` over `LibraryPaths`,
  `DictionaryLearningEntry`. `DictionaryEntryDao` and `SentenceTranslationDao` gained the single-row and count queries
  the store needs. `core` gained `BookSentenceRanges` (the iOS sentence splitter) with a test.
- Android `app/ui/dictionary`: `DictionaryScreen` (counters, source-language picker, "Continue round", "Review N
  phrases", "Listen to phrases", filters, search, group by book, swipe-to-delete with Undo), `DictionaryEntryScreen`
  (translation editor, translate now / download the language, context translation, breakdown with word explanations,
  meaning and note, level, audio editing entry points, delete) and `PhraseAudioEditorScreen` (range slider, zoomed
  window, boundary shift, preview, reset to automatic). Routes `Route.DictionaryEntry(entryID)`,
  `Route.PhraseAudioEditor(entryID, mode)`, `Route.Practice(resume)` and `Route.Listening`; the last two open
  placeholders until phase 6. `TranslationModule`/`ProfileTranslationModule` and `TranslationServices` in `app/di`.
  New Android-only strings in `strings_android.xml` (ru/en/pl).
- Tests: `DictionaryTranslationCoordinatorTest`, `SelectionTranslationCoordinatorTest`,
  `ContextualTranslationCoordinatorTest`, `BookAutoTranslationCoordinatorTest`, `DictionaryStoreTest`,
  `DictionaryListingTest`, `PhraseAudioBoundaryRulesTest` (Robolectric, in-memory Room with inline executors, the
  `TestScope` as the coordinator scope), `DictionaryUiStateTest` for the tab derivation, `DictionaryFlowTest`
  (Compose UI test: list, swipe-delete with Undo, phrase page edits; compiled, not run on a device in this PR).
- Verified: `./gradlew :core:test :data:testDebugUnitTest :app:testDebugUnitTest detekt lint assembleDebug
  :app:compileDebugAndroidTestKotlin` (188 + 66 + 8 tests).
- Not in this PR: the account/translation network clients and their wiring to the gateways, the "Explain" sheet in
  the reader (phase 3 owns the reader), settings, `recover()` at profile start (the dictionary view model calls it
  when the tab opens).

## 2026-12-23 — Android phase 8: accounts, profile switching and the Settings screen (decision recorded in DECISIONS.md)

- Android: `AccountModel` (`android/app/ui/account`, the port of `AccountModel.swift`) keeps the device-level account
  state: the active profile, a sign-in in flight, the one-time guest transfer and the last failure. Sign in with Google
  runs through `CognitoLoginFlow` and `AccountSession` behind the `AccountGateway` seam; a sign-in whose browser tab
  was closed is cancelled when the activity resumes (`AccountHost`); "Switch Google account" ends the hosted-UI
  session in the browser first and signs in when the redirect brings the app back; sign-out clears and revokes the
  session and returns to the guest even when revocation fails; "Delete account data from this device" (Android only)
  signs out and removes `Profiles/<id>/` under both roots (`ProfileStorage.deleteProfile`).
- Profile switching goes through the Hilt profile scope (`ProfileScopes` over `ProfileScopeManager` and
  `LibraryStartup`): the active scope closes, the guest's data moves when the learner asked (`GuestTransfer`, offered
  once, only into an empty account, all or nothing), the new profile is recorded in the device DataStore
  (`account.active-profile.v1`, the iOS JSON) and opened, and the activity relaunches so every screen and view model
  is rebuilt on the new profile. At launch `AppBootstrap` opens the stored account, else the account of a kept cloud
  session, else the guest; an account whose cloud session ended stays on screen with "Sign in again".
- Settings (`ContextualTranslationSettingsView`): the account section with avatar initials, name, e-mail, the
  operator badge, sign in / switch / sign out / delete local data and the guest-transfer and sign-out dialogs; the
  interface language; "Contextual translation" with the "Enable cloud analysis" switch (`contextAnalysis.cloudEnabled`,
  a device setting as on iOS, available once signed in) and the consent sentence. The account row opens the new
  account page (`Route.Account`: avatar, Google sign-in, busy state while the browser is open, error with Retry).
  `CloudAnalysisAvailability` is bound to that setting and `BuiltinLibraryService` now receives the `AccountSession`,
  so an `operator` group member gets the full catalog. Test tags repeat the iOS identifiers (`account.guest`,
  `account.google`, `account.signed-in`, `settings.cloud-analysis`, `settings.provider-description`).
- Tests: 14 JUnit tests of `AccountModel` with a fake cloud and fake profile scopes (restore at launch, sign-in success
  switches the profile, failure and a closed tab keep the guest, switch account, sign-out with a failed revocation,
  the transfer offered once, kept or cancelled, local deletion); `DeviceSettingsTest` and `ProfileStorageTest` cover
  the new keys and `deleteProfile`; `AccountSectionTest` (instrumented) renders the section signed out, signed in as
  an operator, with an ended cloud session and with the transfer offer. `SyncReport.currentClient(appVersion)` has no
  caller yet; the report sheet (phase 9) passes `BuildConfig.VERSION_NAME`. Project overview unchanged.

## 2026-12-23 — Android phase 7: the Activity tab, history rows, statistics cache and time recorder (decision recorded in DECISIONS.md)

- Android `data/activity`: `ActivityHistoryRepository` over the `user_activity_events` table, the port of
  `ActivityHistory`/`UserActivityEvent`: `levelChange(entry, from, origin)` through `core.activity.ActivityHistory`,
  `insert` with the iOS `ActivityRecord.isValid` check, `event(entryID, date)`, `setReverted`, `events(interval,
  language)` on the half-open period, `observe()`, and a synchronous `store: ActivityEventStore` (blocking DAO calls,
  one commit per mutation) for the `core` learning transactions and the time recorder. `ActivitySnapshotLoader` is
  `ActivitySnapshot.load`: reading words with their earliest dates (per-word rows and batches, tokenizer version
  checked), every event, the languages of books, phrases, words and events. `ActivityStatistics` wraps
  `core.activity.ActivityStatisticsCache` with the disk file at `<caches>/Activity/statistics-v1.json` in the iOS
  format and marks the snapshot stale after every repository write, so the next report reloads; pull-to-refresh still
  reloads explicitly. `ActivityTimeDriver` runs `core`'s `ActivityTimeRecorder` on Android: a 1 s tick on one
  sequential dispatcher, wall time against `SystemClock.elapsedRealtime` (≥ 2 s divergence or > 5 s gaps are
  discarded), midnight split, a save every 15 s of counted time and a forced save with a clock reset when the
  session ends or the process enters or leaves the foreground; the language is the book's. The DAO gains `between`,
  `get` and the blocking `upsertNow`/`deleteNow`/`findNow`/`setRevertedNow`/`setSecondsNow`; `LearningItemDao`
  gains the `sourceLanguageCodes()` projection.
- Android `app`: the Activity tab is `ActivityScreen`/`ActivityDashboard`, the port of `ActivityDashboardView`:
  the Day/Week/Month segmented picker, previous/next arrows with the period title and "Today", the "Updated" line,
  pull-to-refresh, the four metric cards (new reading words with the comparison subtitle, phrases advanced,
  phrases learned, time with books), the new-words bar chart on a Compose `Canvas` with a tap selection, phrase
  progress for levels 2–4, the consistency calendar with the streak, "What moved forward" with the level transitions
  and the manual-change mark, the two footnotes and the iOS empty-state texts; two columns from 800 dp unless the
  font scale is an accessibility size. `ActivityViewModel` observes the activity table and the active source language
  and prepares reports through the cache. `testTag`s are the iOS identifiers (`activity.period`, `activity.previous`,
  `activity.next`, `activity.dates`, `activity.metric.*`, `activity.card.*`, `activity.chart`, `activity.calendar`).
- Android `app/di/ActivityModule.kt`: the profile-scoped `ActivityStatistics`, `ActivityHistoryRepository` and
  `ActivityTimeDriver` with an `ActivityEntryPoint`, `ActivityServices` for the view model and the app-wide
  `ActivityTracking` (`startReading(itemID)`, `startListening(itemID)`, `stop()`) that forwards to the active
  profile's driver and feeds it the process lifecycle through `ProcessLifecycleOwner` (new `lifecycle-process`
  dependency). No reader or playback screen calls it yet; they will in their own PRs.
- Strings: every dashboard text already existed in the generated `strings.xml`; "Try again" is not localized on iOS
  and is an Android string (`android_try_again`) in ru, en and pl.
- Tests: Robolectric tests in `data` mirror `UserActivityTests` (answer, undo and failed save atomic; level change
  records the entry; validation; period fetch; the recorder's suspension, midnight split and one growing row; history
  surviving entry deletion with deduplicated words) and `ActivityStatisticsCacheTests` (frozen until refresh or a
  repository write; the disk file in the profile caches root), plus the driver's foreground gating, drift and 15 s
  saves on a virtual clock; in `app` a view-model test on an in-memory Room store and a Compose test of the dashboard
  with the `ActivityUIFixture` data (cards, chart, calendar, streak, phrase list, empty hints, the wide layout). The
  app module now runs Robolectric with Android resources for these.
- Docs: the phase 7 row of `docs/ANDROID_IMPLEMENTATION_PLAN.md`. No project overview changed.

## 2026-12-23 — Android phase 3: the reader text engine (decision recorded in DECISIONS.md)

- Android `reader`: `ReaderText` (UTF-16 offsets, cue ranges, timed or not, source indices) built from a
  `TranscriptDocument`, `BookTextPagination` (cues never straddle a page, an oversized cue gets its own scrollable
  page, untimed text is cut at `BreakIterator` sentences, 8192-unit chunks, no cut inside a grapheme cluster),
  `CrossPageSelection` with the iOS tap rules, `ReaderSelections` (expanded word, cue, prev / current / next sentence
  context with the iOS regex and 15-word limit), `TranscriptFollowLayout` (35–60 % zone, 40 % anchor), font scale
  0.75–1.75 in steps of 0.125, `ReadingTypography` (serif 21 sp, 6 sp line spacing, 680 dp column, 24 dp margins).
- Android `reader` composables: `VerticalTranscript` (one `BasicText`, decorations only for the visible window
  ± half a viewport, follow-audio scroll, reading offset save and restore, stops following on a drag) and
  `BookPagedTranscript` (pagination off the main thread with Compose's `TextMeasurer`, `HorizontalPager` ± 1 page,
  a swipe gate while a translation is pending, "‹ N / M ›" footer with the follow-audio button, turns to the active
  cue's page while following). Both draw the active cue background, dotted underlines under new words, accent dots
  inside auto-translated sentences (solid lines when "differentiate without colour" is on) and share one selection
  controller: tap selects a word, a neighbouring tap extends to the phrase, long press 0.45 s, 44 dp handles with
  drag and TalkBack "next / previous word" actions, 6 dp glyph slack, edge hold 0.55 s turns the page.
- Android `reader` chrome, callbacks only: `ReaderSelectionDock` (add / in dictionary, explain, listen, sentence, copy,
  close), `ReaderDictionaryToast` ("Added · Undo", "Learn how"), `ReaderDisplayMenu` ("Aa": size, pages / scrolling,
  new words, auto-translate), `ChapterPicker` bottom sheet, `ReaderSelectionModel` state holder. Test tags repeat the
  iOS accessibility identifiers. Strings live in the module (`reader_*`, ru / en / pl).
- Tests: 27 JUnit tests port `ReaderSelectionTapTests`, `CrossPageSelectionTests` and the pagination invariants with
  a fake measurer; `PagedTranscriptSelectionTest` lays out a real chapter, taps two neighbouring words and checks the
  dock shows the phrase — the same file runs under Robolectric (`:reader:testDebugUnitTest`) and on a device
  (`:reader:connectedDebugAndroidTest`). `ReaderDemo` in the debug source set shows both layouts with a simulated
  player. CI now runs `:reader:testDebugUnitTest`.

## 2026-12-23 — Android phases 5 and 8: the account session and the operator API in `android/network`

- Android: `android/network` now holds the Kotlin ports of `AccountSession` (credentials in the Keystore-backed
  `SessionSecrets` of `android/data`, one shared refresh for concurrent callers, the generation counter that turns
  a sign-out during a refresh into `CHANGED`, revocation after the secrets are cleared), `CognitoLogin` with PKCE,
  the strict callback check and the ID-token claims, `AccountTranslationClient` (`/v1/context-analyses`,
  `/v1/word-explanations`, `/v1/listening-choices`, the `Idempotency-Key` polling with the 30-second budget, one
  refresh after a 401, one retry of a lost connection and two of `DEADLINE_TOO_CLOSE`), `ContextAnalysisService`
  (one active and one pending request), `WordExplanationService` with the `WordExplanations-v1.json` cache,
  `DiagnosticLog` (`Diagnostics/context-log.json`, 200 entries), `SyncReportService`, the operator routes of
  `BuiltinLibraryService`, the catalog client and `CloudAlignmentClient`. 55 new JUnit tests against `MockWebServer`
  mirror `AccountSessionTests`, `AccountTranslationClientTests`, `WordExplanationTests`, `SyncReportTests`,
  `CatalogLoadingTests` and `CloudAlignmentTests`.
- Sign-in opens the Cognito hosted UI in a Custom Tab (`CognitoLoginFlow`); `CognitoCallbackActivity` in the network
  module receives `fll://operator/callback`. The Cognito client id, login and API addresses are `BuildConfig` fields
  of the module, overridable with the Gradle properties `fll.accountClientId`, `fll.accountLoginUrl` and
  `fll.accountApiUrl`.
- Hilt: `AccountNetworkModule` provides `AccountConfig`, `AccountSession`, `DiagnosticLog`,
  `AccountTranslationClient`, `WordExplanationCache`, `SyncReportService` and `CloudAlignmentClient`;
  `ContextAnalysisProviderModule` binds the account client as the `ContextAnalysisProvider`. The app still has to
  bind `CloudAnalysisAvailability` and pass the `AccountSession` into `BuiltinLibraryService`.

## 2026-12-23 — Android: `data` runs on `core`, the `TODO(phase1)` copies are gone

- Android: every placeholder `android/data` kept until phase 1 landed is deleted and the callers use the `core`
  implementation: `TranscriptParsing`/`BasicTranscriptParser` → `TranscriptParser`, `VocabularyTokenizing` →
  `VocabularyTokenizer` with `ReadingVocabularyException(error)`, the `data` `BookManifest`, `BookManifestValidator`,
  `BookPackageSupplement`, `BookImportLimits`, `BookPaths` and `WordTimingsValidating` → the `core.book` validator,
  `BookArchiveValidation` and `WordAudioTimingFile` (the sidecar is checked token by token against the subtitles and
  by SHA-256 against the audio), `BookTimeline`/`LearningPartPlanner`/`LibraryModels` → `core.library` and
  `core.dictionary` (`BookSynchronizationState` is the sealed class, `WordHelpItem.polishDictionaryResult` is the
  object, `TranslationStatus`/`TranslationOrigin` use `rawValue`), the UUID serializer → `core.json.UuidSerializer`,
  `ReadVocabularyWordEntity.key` → `ReadingVocabularyKey`.
- Android backup: `HeaderOnlyLibraryBackupService` is replaced by `ProfileLibraryBackupService`, which exports the
  real `foreign-language-learner.library` document through `core.backup.LibraryBackupService` (book fingerprints from
  the transcript and audio files, dictionary, studied words, activity, profile preferences plus the interface
  language), previews a library backup or an older dictionary JSON v3 with the `core` matching, and applies the restore
  plan in one Room transaction followed by the preference writes (`PreferenceSnapshot` adapts the profile DataStore to
  `core.util.PreferenceStore`). Word explanations are not exported yet (no table in phase 2). A Robolectric test
  round-trips a book, an entry and a studied word into a second profile.
- `core` additions, behaviour unchanged: `BookManifest.FILE_NAME`, public `BookManifestValidator.MAXIMUM_TITLE_SCALARS`,
  `MAXIMUM_LANGUAGE_BYTES`, `AUDIO_EXTENSIONS`, `SUBTITLE_EXTENSIONS` and `isLanguageTag`, with a test.
- Verified: `./gradlew :core:test :data:testDebugUnitTest :network:testDebugUnitTest :app:testDebugUnitTest detekt lint
  assembleDebug` (186 + 39 + 8 + 5 tests).
- Docs: the phase 2 row of `docs/ANDROID_IMPLEMENTATION_PLAN.md` and the `TODO(phase1)` bullet of
  `docs/CODING_RULES.md` describe the finished state. No decision in `DECISIONS.md` and no project overview changed:
  the phase 2 decision already said the phase 1 PR replaces the copies, and this is that PR.

## 2026-12-23 — Android phase 4: Media3 playback, media session, book timeline and phrase audio (decision recorded in DECISIONS.md)

- Android `playback`: `PlaybackController` on a Media3 `Player` (ExoPlayer in the app), the port of
  `PlaybackController.swift`: open at a position with an optional clip `[start, end)`, play/pause/toggle, exact
  seeks with a completion, rates 0.5×–2× through `setPlaybackSpeed`, a 200 ms position tick published as a
  `StateFlow<State>`, a clip stop 30 ms before its end with replay from the start, the play intent kept while the
  audio session activates and dropped when it fails, an error state with `retry()`, and one global "now playing"
  owner (`PlaybackController.nowPlaying`): starting a controller pauses the previous one, and audio-focus loss or
  headphone removal (`ACTION_AUDIO_BECOMING_NOISY`) pause the owner through `performRemote`. `keepScreenOn` tells
  the UI when a window should stay awake.
- Android `playback`: `PlaybackSessionService` (foreground `mediaPlayback`, declared in the module manifest) owns a
  `MediaSession` whose player, `NowPlayingPlayer`, mirrors the owner's state: title and book, elapsed time and
  duration relative to the clip, play/pause, seek and ±10 s skips on the MediaStyle notification, the lock screen
  and Bluetooth controls.
- Android `playback`: `BookPlaybackController` on the `core` `BookTimeline` (global scale, automatic advance to
  the next track, replay from the first track at the end, `seek(global)`, `seekLocal`, `skip(±10 s)`,
  `selectTrack`, `retry`), with per-track `lastPosition`, `lastTrackID` and the global position saved through
  `PlaybackPositionStore` every five seconds and on close; `InMemoryPlaybackPositionStore` is the default until the
  data layer persists them. `PhraseAudioPlayer` plays the clip a `PhraseAudioSource` resolved to and toggles the
  same clip. `PlaybackControllerFactory` builds the ExoPlayer-backed controllers for view models; the app binds
  `BookMediaLocator` to the profile's `Library/<id>/` folder.
- Android tests: 18 Robolectric tests on a `SimpleBasePlayer` fake mirror `PlaybackControllerTests.swift` (pause
  while activation waits, close and reopen, seek and rate wait for activation, activation failure and retry) and
  add the clip stop, owner switching, remote commands, player errors, track advance, position bookkeeping,
  autosave, local seeks and phrase toggling.
- Not included: the reader screens that use these controllers (built in parallel), position persistence in `data`,
  the `POST_NOTIFICATIONS` request on API 33+, video (`PlayerView`). No project overview change.

## 2026-12-22 — Android phase 1: the portable core module

- Android: `android/core` now holds the Kotlin ports of the transcript parser (SRT/WebVTT/TXT), the vocabulary
  tokenizer and text index, source languages, the book manifest validator and archive entry checks with the
  `aligner-nfc-whitespace-v1` normalisation, word and phrase audio timings with the phrase audio source resolver,
  the book timeline and part planner, the learning round, pool, cooldowns, undo, preview and checkpoint, the
  activity snapshot, periods, time recorder and statistics cache, the dictionary JSON v3 transfer format with its
  validation and import modes, the library backup v1 format with fingerprinting and matching, the context analysis
  request builder, word rows, listening choices and function words. 185 JUnit tests mirror the names and scenarios
  of `Tests/Unit`.
- Shared fixtures: `Tests/Unit/FixtureExportTests.swift` writes `Tests/Fixtures/` from the real iOS implementation
  when `FIXTURE_EXPORT_DIR` is set; the Android golden tests read the same files and write them back byte for byte.
- Decision recorded in DECISIONS.md: the Swift-compatible JSON layer and the shared fixtures are the compatibility
  contract between the two apps. No project overview change.

## 2026-12-22 — Android app, phase 2: storage, library, import, built-in library (decisions recorded in DECISIONS.md)

- Android: the Room schema of the seven iOS record types (`learning_items`, `dictionary_entries`,
  `read_vocabulary_words`, `read_vocabulary_batches`, `sentence_translations`, `book_sentence_translations`,
  `user_activity_events`) in `default.db` version 2 with exported schemas, JSON columns through typed
  `@Serializable` models and DAOs that expose `Flow`; the `profile_metadata` table of phase 0 is gone.
- Android: the reading-vocabulary index `VocabularyIndex/index-v1.sqlite` with the iOS tables and digests,
  `ReadingVocabularyStore` (start, migration of `readingVocabularyMigrationVersion`, completion of a book, track or
  part, learned forms from translations, per-book summaries) and `ReadingCompletionService`.
- Android: file transactions with the iOS folders (`ImportStaging/<tx>/`, `ImportJournals/<tx>.json`, `LibraryTrash`,
  `DeleteJournals`, `ResourceJournals`, `resource-updates/<journal>/`) and `LibraryRecoveryService`, run at startup
  by `LibraryStartup` before the vocabulary loads; a delete rolls back when the records cannot be removed.
- Android: `BookImportService` (ZIP packages and loose files through Apache Commons Compress, natural entry order,
  manifest validation, transcript candidates, cover extraction, prepare / move / complete / rollback),
  `MediaImportService` (audio or video with SRT, VTT or TXT, parts through `LearningPartPlanner`),
  `BookResourceUpdateService` (replace text, audio or synchronization under a resource journal) and
  `BookCoverService` (EXIF orientation, 1200 px JPEG at quality 75); durations through `MediaMetadataRetriever`.
- Android `network`: `BookDownloadService` (S3 host allowlist, HTTPS only, redirects re-checked, streamed SHA-256 and
  size check, 4 GiB cap, 3600 s timeout) and the anonymous `BuiltinLibraryService` (`GET /v1/library/free-books`,
  `/free-books/{id}/download`) with the bundled `BookLibraryMetadata.json` as fallback metadata;
  `BuiltinLibraryIdentity` recognises an already imported library book by id or content fingerprint.
- Android screens: the library shelf (search, All / In progress / Read, Recent / Title, "Continue reading", covers,
  progress, new-words badge, phrase count, ⋮ resource menu, swipe to delete with the phrase-count warning), "About
  book" (cover, word statistics, provenance, chapters with Original order / Unread first), "Book files", the two-step
  import wizard with the six bundled covers, the ZIP cover or an uploaded image and ▲▼ track order, "Add material",
  the built-in library (Mały Książę first with the tour caption, download with progress and cancel, then the book
  goes straight into the library and opens, as on iOS since today; "Open book" for imported books), the empty-library state, the vocabulary status banner and the Backup menu (export
  `library-backup-YYYY-MM-DD.json`, import with preview, dictionary JSON modes). The reader destination is a stub that
  shows the book title until phase 3.
- Android tests: Robolectric tests of the database, the index, the store, recovery, import and covers; MockWebServer
  tests of the download and catalog services; Compose instrumented tests (`app/src/androidTest`) that replay the
  library, onboarding and built-in-library scenarios of the iOS UI tests through intent-extra fixtures
  (`UiTestFixtures`). The instrumented tests run on the `pixel7Api35` managed device or a connected emulator, not in
  CI; CI now also runs `:network:testDebugUnitTest` and `:app:testDebugUnitTest`.
- Temporary: the transcript parser, tokenizer, manifest model and validator, word-timings validator, timeline, UUID
  serializer and the library-backup models live in `data` marked `TODO(phase1)` until the shared `core` of phase 1
  lands; backup export and restore throw until then, the import preview reads the header only.
- Not included: operator routes and accounts (phase 8–9), the reader (phase 3), Undo after delete (iOS has none
  either: the alert is the confirmation), drag-to-reorder of tracks (▲▼ buttons instead), the tutorial tips.

## 2026-12-22 — Stabilise the playback rate unit test on slow simulators

- Tests: `PlaybackControllerTests.testSeekAndRateWaitForActivationThenStartAtLatestRate` failed intermittently on CI
  (`XCTAssertEqual failed: ("2.0") is not equal to ("0.0")`, run 51119084693) and locally on a busy simulator (3 of 15
  runs). After a direct `AVPlayer.pause()` the player republishes `rate` asynchronously from the media layer, so the
  earlier 2.0 from `playImmediately(atRate:)` can reappear for a moment. The test now asserts that a rate change made
  while activation is pending does not apply the new rate (0.5) instead of expecting an instantaneous 0; the controller
  is unchanged. Verified with 25 consecutive runs on the simulator that reproduced the failure.

## 2026-12-22 — New user flow: first-run blockers and rough edges (decisions recorded in DECISIONS.md)

Found by walking the whole first run on a clean simulator as a guest (`docs/NEW_USER_FLOW_REVIEW.md`).

- Fix: after "Add book" the wizard's "Start reading" link did not react: the form's edit mode stayed active on
  the result screen, which disables navigation links.
- Change: downloading a free book from the built-in library adds it to the library in one step, as Catalog does,
  and opens the reader; the import wizard is only for the learner's own files. The row shows "Downloading and
  verifying…" then "Adding to library…".
- Change: Catalog no longer asks the operator catalog as a guest or ordinary account (it answered only with
  "sign in" errors). Those accounts see the free shelf with a short note and "Add your own book"; genre chips
  and the operator error are operator-only. `CatalogModel` takes an `operatorAccess` check (tests inject it).
- Change: the six bundled covers are now original generated illustrations (bookshelf, lined page, leather binding,
  night sky, lattice medallion, sunrise) instead of watermarked Unsplash+ previews; filenames are unchanged, so
  saved books keep their cover. The picker's selection colour follows the theme accent.
- Fix: the guided tour's last "Done" finishes the stage at once instead of 700 ms later, so a word tapped right
  after it starts the selection stage; the "Now tap a word" popover is anchored near the top of the text and is
  no longer cut by the screen bottom.
- Change: Play from the start of a chapter jumps to the first timed sentence when the recording opens with more
  than three seconds of untimed narration (Mały Książę: 40 s of credits), so the highlight appears at once.
- Change: `resourceStatus` no longer says "Synchronization needs review" / "needs review" to the learner; the review
  flag stays in Book files (⋮ menu), and the player's sync report button is the learner's action.
- Change: the practice card says what is asked ("Recall the original … then press Check"), the hidden half is an
  accent-washed area, Check is the primary button, and a tap anywhere on the page reveals the answer. The
  translation and the original are set in a serif sized by their length (`Theme.phraseSerif`), so a saved sentence
  no longer fills half the screen or breaks words; the saved passage shows three lines with "Show the whole
  passage". The progress line runs the full width under the toolbar. After an answer the toast says what happened
  ("Right · level 2 → 3 · repeat in 2 d") instead of "Answer saved". A guest's "Generate context translation"
  leads to the translation help instead of a red configuration error.
- Change (Dictionary): "Listen to phrases" is hidden from the interface (`ListeningPracticeView` stays in the code);
  "Repeat N phrases" is one large accent button with the reason under it when nothing is due ("Nothing to repeat
  now. Next phrase in 2 h."); the level counts carry the level names (New, Learning, Familiar, Learnt) so the dots
  are explained; the per-row status reads "to repeat" instead of "ready", and a learnt phrase whose check is due
  says "check is due". The "Ready N" filter became "To repeat N".
- Change: a "How to get translations" screen (sign in with Google and switch cloud analysis on, Apple language pack,
  your own translation) replaces the trips to Settings from the toast after saving a phrase, from Explain and from
  a phrase without a translation. An unsupported Apple pair no longer offers "Translate now".
- Android: `tools/android-strings` regenerated for the changed strings (no Android code change).
- Tests: unit tests for the synchronous tour finish and the guest catalog; a UI test for the guest catalog shelf;
  the catalog loading tests inject operator access. All 345 unit tests pass. UI suites run on the simulator: onboarding, built-in library,
  library, account, catalog, selection-audio, native-design, activity, interface-language and word-explanation
  (one native-design test failed once while another simulator was under load and passed twice on its own).

## 2026-12-22 — Android app, phase 0: Gradle skeleton, shell, strings, profiles, CI (decision recorded in DECISIONS.md)

- Android: new `android/` Gradle project (Kotlin 2.2, AGP 8.13, Hilt, Compose BOM with Material 3, Navigation
  Compose, Room, DataStore, kotlinx.serialization, detekt) with modules `core` (pure JVM), `data`, `network`,
  `playback`, `reader`, `app`; application id `com.rubleuskia.foreignlanguagelearner`, minSdk 26, targetSdk 35,
  `allowBackup="false"` with data extraction rules that keep learning data on the device.
- Android: the shell with the four tabs Library / Catalog / Dictionary / Activity (`NavigationSuiteScaffold`: bottom
  bar on phones, rail on tablets), placeholder screens, the editorial palette of the iOS app in light and dark Material 3
  schemes with serif headings, and a temporary Settings screen that switches the interface language
  (Русский / English / Polski) through `AppCompatDelegate.setApplicationLocales`; the choice is stored under
  `interface.language.v1`, Russian by default.
- Android: `tools/android-strings/convert_strings.py` converts the three iOS `Localizable.strings` files into
  `values/`, `values-en/`, `values-pl/` with deterministic resource names, positional format arguments and
  `keys.json` (iOS key → Android name); 933 strings generated. CI checks that the generated files are current.
- Android: `ProfileStorage` with the iOS folder layout (guest at the root, accounts in `Profiles/<id>/`), the
  one-time all-or-nothing guest transfer (`GuestTransfer`, `account.guest-transferred.v1`), device and profile
  DataStores, Keystore-backed `SessionSecrets` for the future account session, and the Hilt `ProfileComponent` with a Room
  `default.db` per profile (only a `profile_metadata` key/value table until phase 2). Secrets use the Android Keystore
  directly: Jetpack `EncryptedSharedPreferences` is deprecated since security-crypto 1.1.0. Unit tests cover the layout, the move, the rollback and the one-time rule.
- CI: new `android` job (Ubuntu, JDK 17, Gradle cache: `:core:test :data:testDebugUnitTest detekt lint assembleRelease`)
  selected only when `android/`, `Tests/Fixtures/` or `tools/android-strings/` change; `Tests/Fixtures/` also selects
  the iOS simulator unit tests; the `Build and test` gate requires the Android job when selected.
- Docs: `android/README.md` (SDK install, build, run), a Kotlin section in `docs/CODING_RULES.md`, a Google Play section
  in `docs/PRODUCTION_CHECKLIST.md`.
- Project overview: `knowledgebase/PROJECT.md` now describes the Android client as the second app.
- Not included: the export of shared fixtures to `Tests/Fixtures/` (a separate PR per the plan) and the launcher icon,
  which is a placeholder.

## 2026-12-22 — Plan for an Android app that is a full copy of the iOS app

- Docs: added `docs/ANDROID_IMPLEMENTATION_PLAN.md` — an inventory of every iOS screen, data model, portable
  format, algorithm and backend route the Android app must reproduce (Exams excluded), the proposed stack
  (Kotlin, Compose, Room, Media3, ML Kit on-device translation, AppAuth against the same Cognito client and
  `fll://operator/callback`), the deliberate deviations (ML Kit instead of Apple Translation, a share intent
  instead of the Safari share extension, Material 3 styling), twelve phases with estimates, and open questions.
- No product decision changes yet: the plan records candidate decisions (translation origin value, minSdk,
  ML Kit dependency) to be taken when the corresponding phase starts.
- No project overview change: the Android client is not started; `knowledgebase/PROJECT.md` is updated when
  the `android/` skeleton lands.

## 2026-12-21 — Activity no longer has its own source-language switcher

- Change: removed the Polish / English picker from the Activity toolbar. Activity shows the source language that
  is active in Dictionary; switch it there.
- No product decision or project overview change.

## 2026-12-21 — Dictionary header is no longer clipped; catalog spinner is centred

- Fix: the phrase count, level dots and language name at the top of Dictionary were cut by the rounded corners of
  their list row; the row now has side insets.
- Fix: the "Loading catalog…" indicator is centred in Catalog and in the built-in library.
- No product decision or project overview change.

## 2026-12-21 — Remove the subscription backend and the app's subscription client (decision recorded in DECISIONS.md)

- Backend: deleted the never-deployed `Translation` and `Billing` projects and tests, the subscription policy
  (`policy.example.json`, `CloudPolicy`, products and allowances), Apple identity and webhook code and the paid
  alignment routes (`/v2`, reservations, settlement). Shared code used by the account backend stays in `Cloud`
  (prompts, `TranslationProtocol`, OpenAI failover, Cognito identity); its tests moved to `Cloud.Tests`.
- Infra: deleted the `CloudFoundation`, `CloudTranslation`, `CloudBilling` stacks and `CloudAssembly`; alignment
  keeps the operator and public modes; the exam assessment routes moved to the operator stack.
- Tools: Release drops `package-billing`, `package-translation` and `configure-cloud-ios`; Cloud Control deploys
  only the operator stacks (`deployment_mode` accepts only `operator`, `openaiSecretArn` is required).
- App: deleted the subscription route, StoreKit purchases, Apple cloud sign-in, cloud request ledger and the
  cloud account screens. Cognito sign-in moved to `CognitoLogin.swift` (`CognitoPKCE`, `CognitoLoginError`) and
  keeps the empty-fragment fix. Word explanation cache version is `word-explanation-v4`.
- Docs: removed `PAID_CLOUD_BACKEND_PLAN.md` and `PAID_CLOUD_OPERATIONS.md`; stage 2 in `CLOUD_ROLLOUT.md` and
  the paid-service checklist item now say the paid service is to be designed again.
- Verification: the solution builds without warnings; .NET tests pass with DynamoDB Local (ExamDigitizer's two
  `pdfinfo` tests need poppler, unrelated); iOS unit tests and the cloud settings, library, account and word
  explanation UI suites pass on the simulator; the device Debug build compiles. Nothing deployed.

## 2026-12-21 — Polish interface language

- App: Settings → Interface language now offers Polski next to Русский and English. `pl.lproj` covers every
  string of the Russian localization (previously only the parked exam strings); built-in author descriptions
  already had Polish text and now show it. Dictionary translations still target Russian: only the interface changes.
- App: the Google account block at the top of Settings and the cloud account block kept the previous language
  after a switch (seen when switching to Polish). They read strings through `AppLanguage.text`, which SwiftUI
  does not track; they now observe the interface language key and re-render.
- App: an unknown stored language still falls back to Russian; backups accept `pl` as the interface language.
- Tests: a unit test requires every Russian string to exist in Polish with the same format arguments; the
  interface language UI test switches through Russian, English and Polish and checks the account block.
- No decision or project overview changed.

## 2026-12-21 — Sign in with Google once a year instead of once a month (decision recorded in DECISIONS.md)

- Infrastructure: the operator pool's app client, which is now the app's only sign-in, keeps refresh tokens for
  365 days instead of 30. Access and ID tokens stay at 15 minutes. Cognito counts the refresh token from sign-in
  and the client has no rotation, so before this a learner had to sign in again every 30 days even when using the
  app daily (`docs/ACCOUNTS.md` wrongly said "30 days without use").
- Takes effect after `OperatorStack` is deployed; tokens issued earlier keep 30 days (release checklist item).
- The Cloud Control session file from `operator-login --session-output` now also lasts a year.
- Verification: infrastructure tests pass; not deployed.

## 2026-12-21 — The app sends model requests only through the account backend; personal OpenAI key removed

- App: personal-key (BYOK) mode, the OpenAI providers, the Keychain key store, model and reasoning choice and
  prompt editors are removed. Contextual translation, word explanations and listening choices go to the account
  backend (`v1/context-analyses`, `v1/word-explanations`, `v1/listening-choices`) with an idempotency key,
  polling `v1/requests/by-key/{key}` while running; the route is `.account` (default) or `.subscription`.
- App: `403 TRIAL_EXHAUSTED` shows that the free requests are used up; other 403s say the account has no access.
- App: backups no longer carry model or prompt fields (older backups still restore); diagnostics record the
  server error code instead of the model.
- Not yet: a trial counter in Settings, context shortening on oversized input, listening choices in the
  subscription route. An old key stays in the Keychain of devices that had one (pre-release, no migration).
- Verification: unit tests and the cloud settings, library, word explanation and account UI suites pass on the
  iOS 26.5 iPhone 17 Pro simulator; not checked against the live backend.

## 2026-12-21 — Fix Google sign-in on the device: accept the empty fragment of Cognito's redirect

- App: Cognito ends its redirect to `fll://operator/callback` with an empty `#`. The callback check required no
  fragment at all, so every sign-in on a phone was refused before the code exchange, and the account showed
  "The Google session has ended" with "The cloud service is temporarily unavailable". An empty fragment is now
  accepted; a fragment with content is still refused.
- App: an `error` from the provider in the redirect is shown with its description instead of the generic message;
  the reason a callback is refused, the token endpoint status and a failed sign-in are logged (never the code,
  state or tokens).
- Verification: unit tests for the empty fragment, a non-empty fragment and a provider error; sign-in completed
  on an iPhone against the production pool (token exchange 200).

## 2026-12-21 — One account backend for everyone: roles by Cognito group, free trial of 100 requests (decision recorded in DECISIONS.md)

- Backend: the operator API now admits every signed-in Google user. The Cognito group `operator` is a role,
  not the entry condition: users get `/v1/me`, translation, word explanation and listening requests; library,
  exams, sync reports and alignment stay operator-only (`403 OPERATOR_REQUIRED`).
- Backend: a free trial of 100 model requests per person for life on `gpt-5-nano`, counted atomically with
  admission and given back on failure or unknown outcome. The counter is keyed by a hash of the linked Google
  identity and never expires, so a recreated account gets no new trial. Used up: `403 TRIAL_EXHAUSTED`.
  `GET /v1/me` returns `role` and `trial {limit, used, remaining}`; a daily cap applies to all trial users together.
- Infra: `trialRequests`, `trialDailyLimit`, `trialModel` context values (defaults 100, 1000, `gpt-5-nano`).
- Not yet: the app's trial counter and exhaustion screen, the BYOK removal in the app, and deleting the
  undeployed subscription backend (Translation and Billing), which the shared backend replaces.
- Verification: the solution builds; PrivateCloud tests pass, including the trial test against DynamoDB Local;
  Translation and infrastructure tests pass. Not deployed.

## 2026-12-21 — Production release checklist

- New `docs/PRODUCTION_CHECKLIST.md` collects what must be done before the first App Store publication: publishing
  the Google consent screen of the pool's OAuth client (in Testing only listed test users can sign in), Sign in with
  Apple, in-app account deletion, Apple/App Store setup, legal pages, paid-service and catalog items deferred before
  release, and recording the publication date.
- `AGENTS.md` now requires every change that leaves a release action to add it to the checklist in the same PR
  (decision recorded in DECISIONS.md).

## 2026-12-21 — Backend owns the model and prompts, listening choices route, OpenAI fallback key and provider alarms (decision recorded in DECISIONS.md)

- First part of removing the OpenAI key and prompts from the app; the app change follows separately.
- Backend: the server chooses the model and owns all prompts; translation bodies with `model` or
  `reasoning_effort` are rejected. New `POST /v1/listening-choices` (operator API) generates the four wrong
  answers for listening practice, validated to be distinct and different from the dictionary answer.
- Backend: OpenAI failures are classified (unauthorized, quota exhausted, rate limited, model unavailable,
  rejected, provider error, invalid output). A refused key, an exhausted budget, a rate limit or a missing model
  is retried once on `fallback_api_key` from the same secret with `fallback_model` (default `gpt-5-nano`).
- Backend: each failed attempt and each fallback answer is written as a CloudWatch embedded metric
  (`FLL/Inference`); seven alarms per stack report a revoked key, exhausted credits, an unavailable model, an
  unreadable secret, sustained rate limiting, a failing fallback key and requests served by the fallback.
- Needs an operator release; add `fallback_api_key` (a second OpenAI project) to the secret to enable the
  fallback.

## 2026-12-21 — One Google sign-in: the separate operator library login is gone (decision recorded in DECISIONS.md)

- Settings no longer has the **Built-in library** section with its own Google sign-in. **Account → Sign in with
  Google** now signs in through the operator Cognito pool; an account in the `operator` group sees the whole
  library and can use cloud alignment and sync reports, every other account and the guest get the free books.
- Profiles stay keyed on the Google subject (from the ID token's `identities`), so existing account data is found
  again. Accounts signed in before this change show **Sign in again** until they sign in once more.
- Removed: the direct Google OAuth flow and its iOS client ID (`GOOGLE_OAUTH_CLIENT_ID`), the leftover manual
  operator token store and the unused operator token/library-login strings. No backend or infrastructure change.

## 2026-12-21 — Cloud Control: no more "Нет доступа к AWS: 429" after the sign-in session renews

- Fix: every 15 minutes, when `aws login` credentials expired, each of the panel's parallel AWS CLI calls
  refreshed them on its own and the sign-in service throttled the burst with 429, so Обзор showed
  "Нет доступа к AWS: 429. Проверьте вход в локальный профиль." AWS CLI calls (`AwsCommand`) now resolve the
  profile once with `aws configure export-credentials`, serialized and reused until 3 minutes before expiry,
  and pass the credentials to each call; a throttled resolution is retried, a rejected token or a new sign-in
  drops the cached credentials.
- No decision or project overview changed.

## 2026-12-21 — Cloud Control: sign in to AWS from the panel; plans accept the free-book routes

- **Войти в AWS** in Cloud Control (sidebar and Обзор, shown when the panel has no AWS access) runs `aws login`
  (or `aws sso login` for an IAM Identity Center profile) for the configured profile on this computer; the CLI
  opens the browser and keeps the credentials, the panel shows the state and rechecks access after success.
- Fix: preparing a plan for v0.0.1-backend.362 failed with "План содержит незащищённый API-маршрут." because the
  plan check allowed only webhooks without JWT. It now also allows exactly the two anonymous free-book routes,
  and the error names the offending route.
- No decision or project overview changed.

## 2026-12-20 — First run starts with Mały Książę and a guided tour; no Exams tab; free books without sign-in (decision recorded in DECISIONS.md)

- The English "A new day" example is removed. The empty library offers **Open the library** (and **Add your own
  book**): the built-in library opens with Mały Książę first, marked "Start here".
- Backend: anonymous `GET /v1/library/free-books` and `/v1/library/free-books/{id}/download` serve only the
  whitelisted books (`FREE_LIBRARY_BOOKS`, default `saint-exupery-maly-ksiaze`). Signed out, the app lists and
  downloads these; signed in, it sees the whole library as before. Needs an operator release to go live.
- Opening the tutorial book starts a step-by-step tour as native popovers on the controls themselves: play and
  ±10 s, position, chapters, speed, display/translation, mark read, book files, then "tap a word". After the
  first tapped word a second stage covers the dock: add, explain, listen, sentence, copy, close. Missing
  controls are skipped; Back/Next/Skip tutorial; Reset tips replays it.
- The Exams tab is hidden from the tab bar for the first release; exam code is kept.

## 2026-12-20 — Cloud Control: "Получить теги" no longer fails with "Unexpected end of JSON input"

- Root cause: `POST /api/refresh|prepare|deploy|tests` was an expression-bodied async lambda over `HttpContext`, which ASP.NET Core
  binds as a `RequestDelegate` and so discarded the returned result. The operation started, but the page received `200` with an
  empty body and showed the JSON parse error. The handler now returns `202` with the queued operation.
- The page also explains empty or cut-off answers (with HTTP status and endpoint), a lost connection to a stopped or restarting
  panel, and a rejected action after a restart (reload for the new token), instead of the browser's JSON parse error.
- No decision or project overview changed.

## 2026-12-20 — Report out-of-sync moments from the book player (decision recorded in DECISIONS.md)

- The book player shows a "Report a sync issue" button while a timed transcript follows the audio. Pressing it
  captures that moment (pausing playback): book and track, position, speed, up to seven cues around it with
  timings, up to 40 word timings, alignment status, app version, device, OS and locale. The user picks the
  problem (highlight early, late, wrong text, stuck, other), may add a comment and sends it.
- New operator route `POST /v1/sync-reports` validates the body (16 KiB, strict fields and limits) and stores it in
  a new retained DynamoDB table `SyncReports` with a 180-day TTL. The client-generated `report_id` makes resending
  idempotent; a different body with the same id is a conflict. Needs a backend deploy of the operator stack.
- Cloud Control has a new "Рассинхрон" section: KPIs, a filterable list and a detail drawer with the cues, word
  timings and the press marker. Triage status and notes are kept locally in `.cloud-control/sync-reports.json`.

## 2026-12-20 — Operator signs in with Google; the operator role is a Cognito group (decisions recorded in DECISIONS.md)

- The operator pool has no password any more: Google is its only sign-in, through the Cognito hosted login
  with PKCE. Membership in the Cognito group `operator` grants the role; the backend checks the group in the
  access token instead of comparing the username, and the first-login subject pin is gone. Operator data
  starts clean under the new Google user.
- App: Settings → Built-in library now has "Sign in with Google" instead of username and password. An account
  without the role is refused, its session revoked and nothing saved. The session moved to a new Keychain
  entry, so the library needs one fresh sign-in.
- `operator-login` opens the browser, receives the code on `http://localhost:53180/callback` and saves an
  access token or a session file (`client_id`, `login_url`, `refresh_token`); Cloud Control refreshes it
  through the Cognito token endpoint.
- Cloud Control: the operator setup takes the Google OAuth web client ID and its secret ARN instead of the
  operator username; overview outputs show the hosted login URL and the operator group.
- `AGENTS.md`: the exam domain is out of scope for now.

## 2026-12-20 — "Move to account" now signs in and moves guest data

- Choosing "Move to account" (or "Keep with guest") closed the dialog and did nothing: dismissing the dialog
  cleared the pending account before the button's action ran, so the app stayed signed out. The dialog now
  passes the account to its buttons directly.
- New UI test `AccountFlowTests` signs in with a DEBUG fixture identity (`--account-fixture`, on-disk profiles
  under a throwaway root), moves guest data, signs out and signs in again without a second offer. The
  settings UI test now expects the Google button, since the client ID is configured.
- No decision or project overview changed.

## 2026-12-20 — Cloud Control dashboard redesign with live operation progress (decision recorded in DECISIONS.md)

- The panel is reorganised around the release workflow: an overview with an overall verdict, KPI cards
  (stacks, deployed version vs newest tag, API checks, CloudWatch alarms), a five-step release cycle
  (tags → version → plan → deploy → checks) with the next action, recent operations, 5xx/alignment activity
  and copyable client outputs; a Releases page with step cards, update/rollback comparison and plan summary
  (+add ~modify −remove, time left); an Operations page with filters; and the existing diagnostics pages.
- Operations show their progress everywhere: a sticky activity bar with the current stage, elapsed time and an
  estimate from the median of recent successful runs; a drawer with the stage timeline, per-stack
  CloudFormation progress, report, resource changes and a filterable, auto-following log; the browser tab
  title (`▶ 5/7 Деплой`); a toast and an optional browser notification when an operation ends.
- Server: every prepare/deploy/tests/refresh step writes a stage mark into the operation record's `phases`,
  and command output (CDK synth/diff/deploy) is streamed into the log about once a second instead of only
  after the command exits, so a 6-minute deployment is visible while it runs. Workflow, confirmations and
  safety checks are unchanged. Records written before this change show no stage list.
- Costs are still fetched only on request (Cost Explorer calls are paid); the overview shows them only once
  fetched.
## 2026-12-20 — Library backup no longer freezes the app; Google client ID configured

- "Backup Library" used to build the whole backup on the main thread (save, fetch every record, hash book
  text and audio, encode and re-validate the JSON), freezing the app for 10+ seconds on a large library.
  It now saves pending edits, builds the backup on a separate SwiftData context in the background and shows
  a spinner in place of the backup icon until the save sheet opens.
- The Google iOS OAuth client ID is set in `project.yml` (it missed the merge of the sign-in PR), so normal
  builds show Sign in with Google.
- No decision or project overview changed.

## 2026-12-20 — Cloud Control frontend visible in the solution

- The CloudControl project links the dashboard frontend (`tools/cloud_control/web`, without `vendor/`)
  under a `web` folder, so it shows in the IDE. The files are still served from the checkout by
  `Program.cs` and are not copied to the build output; new files are picked up without editing the `.sln`.
## 2026-12-20 — Book queue: one pointer per queued job instead of one per minute (decision recorded in DECISIONS.md)

- Root cause of the duplicate pointers behind the 2026-12-19 `BooksQueueAge` incident: the once-per-minute
  recovery replay re-sent a pointer for every queued job until the worker claimed it (dozens behind an
  80-minute import), and on a cold start the stream dispatch and recovery both sent one.
- Every send now takes a conditional dispatch reservation on the job (`ready_at` = now + 30 minutes); only
  the winner sends, so stream and recovery send one pointer between them, and recovery sends another only
  after the window. An 80-minute import ahead of a queued job now costs 2 extra pointers, not ~80.
- A failed send and a pointer dropped by a paused worker give the reservation back, so recovery re-sends
  within a minute; scaling decisions are unchanged and still never read SQS.
- Infra: the dispatcher gets `dynamodb:UpdateItem` on the jobs table; both stream consumers (dispatcher and
  `BookScale`) now filter on real transitions into `queued` (queued INSERT, or MODIFY from another status),
  so a reservation write wakes neither. Needs a normal Cloud Control deploy; no data migration.

## 2026-12-20 — Flaky UI tests: Activity tab and the library import picker (decision recorded in DECISIONS.md)

- `ActivityDashboardFlowTests.testPeriodsNavigationAndLanguageIsolation` failed in CI with the
  Activity tab never opened: the snapshot after the tap still had Library selected, and finding
  the tab took 23 s because the app's startup work kept the main thread busy. Tests now wait for
  the startup task to finish (`waitForLibraryStartup`: the library backup button becomes enabled)
  and switch tabs with `selectTab`, which checks that the tab really became selected. Period and
  language switches wait for the new card value instead of reading the label at once.
- `LibraryFlowTests.testBackupMenuLivesOnLibraryAndOpensImportPicker` failed in two ways: the
  system file picker sheet stayed blank for over 30 s (no Browse button), or Browse was found but
  the picker's Cancel button was missing from the snapshot. The picker is a remote view from a
  separate process. The test now checks the app side (`assertFileImporterPresented`: the menu
  closed, a sheet covers the tab bar and stays, no alert) and checks the Dictionary tab before
  opening the picker, so it never has to close it. `WordAudioTimingFlowTests` had the same Browse
  wait and uses the same check.
- App code is unchanged; PROJECT.md is unchanged.

## 2026-12-20 — Google sign-in and per-account storage

- Settings → Account: Sign in with Google, Switch Google account, Sign out. Google OAuth with PKCE in the
  system sheet, no SDK or client secret, checked on the device; no Google tokens are stored. Configure with
  `GOOGLE_OAUTH_CLIENT_ID` in `project.yml`; empty means guest only.
- Each account has its own store, book files, vocabulary index, caches and learning preferences on the device;
  the guest keeps the original layout, so existing data stays guest data.
- On the first sign-in to an account without data, if the guest has learning data and no transfer happened on
  the device yet, the app offers once to move guest data into the account (all-or-nothing).
- Decision recorded in DECISIONS.md; PROJECT.md updated. See docs/ACCOUNTS.md.

## 2026-12-20 — Book queue: the idle controller deletes pointers to finished jobs (decision recorded in DECISIONS.md)

- Prod incident: from 2026-12-19 10:24 UTC the `BooksQueueAge` alarm stayed in ALARM with one
  visible message and the worker at 0. The message was a duplicate pointer to a catalog import
  that had already finished (`succeeded_with_review`): on a cold start both the stream dispatch
  and the once-per-minute recovery replay send a pointer for a queued job before the worker
  claims it (SQS showed 2 sent, 1 received at 09:22). The import ran 80 minutes; a maintenance
  pause from 09:44 to 10:50 kept the finished worker from polling, so it was scaled in with the
  copy unread. Terminal jobs are not demand, so nothing woke the worker and the copy would have
  stayed for the 14-day retention.
- `BookScale` now sweeps the book queue when no worker task exists or is wanted and no job is
  runnable or leased: it receives up to 10 messages without waiting, deletes pointers to
  terminal jobs (no Fargate start, no inference) and releases every other message at once. A
  malformed pointer keeps counting receives until the redrive policy moves it to the DLQ, where
  the DLQ alarm reports it. The controller log line gains `drained`.
- IAM: the controller gets consume rights (receive, change visibility, delete) on the book queue
  only; it still never sends messages, and scaling decisions still never read SQS.
- After deploying, the stale message in prod is deleted by the first idle reconciliation; no
  manual queue cleanup is needed.
## 2026-12-19 — Dictionary and exercises redesigned (decision recorded in DECISIONS.md)

- Dictionary: search, a filter (All / Learning / Ready / Learnt), phrases grouped
  by book with level dots and a short due word, level counts in the header.
  Practice starts from one "Repeat N phrases" row (`dictionary.repeat`); the
  Listening row and an unfinished-round row (`dictionary.resume`, resumes at once)
  sit next to it. The separate Practice screen is removed.
- Delete is a swipe with an Undo toast (`dictionary.undo-delete`); the phrase is
  removed for good about four seconds later.
- The phrase opens as a pushed page: phrase in serif with ▶, translation edited
  in place, the quote with the phrase underlined, "Open the book" (opens the
  book at the saved position, not at the phrase), a folded context breakdown,
  autosaved meaning and note, four-segment progress. Rare actions are in "•••"
  (translate again, set level, mark learnt, start again, share, delete). A
  phrase without a translation shows "Translate now" / "Enter my own".
- Round start is a sheet: summary, unfinished round, size 5 / 10 / 20 / All,
  "Add resting phrases" (old ignore-cooldown switch), Start, Repeat intervals.
- Rounds mix levels: listening misses first, then levels 2–3, about a third new
  phrases, up to two learnt phrases due for their 30-day check. Only new phrases
  get the introduction card, with "I know it" / "Learn"; "Move to next level"
  and "Skip" are in "•••". Progress is one thin bar in the navigation bar.
- Closing a round needs no confirmation; Undo is a toast.
- Results: "N of M remembered on the first try", time spent and the next repeat,
  then "Back to these" and "Moved on" lists with level dots, "5 more phrases" /
  "Done".
- Listening: warm answer colours with a mark and a word, slower playback, the
  phrase shown after answering, and offline answer options from other
  dictionary phrases when contextual analysis is not configured or fails. A
  wrong answer puts the phrase at the start of the next round; levels are
  unchanged.
- Learnt phrases come back for a check every 30 days; a right answer keeps
  level 4 and restarts the 30 days.
- Russian strings for every new text. Unit and UI tests updated.
## 2026-12-19 — Worker image no longer contains the operator API and exams

- `alignment-image` failed in `dotnet publish` (CS0234 for
  `ForeignLanguageLearner.Exams.Authoring` / `.Packages`): the image published the
  whole operator Lambda project, which references exams since #126.
- Book code moved from `PrivateCloud/Books` to the new `ForeignLanguageLearner.Books`
  library; the image now publishes the new `ForeignLanguageLearner.BookWorker`
  console project (`worker`, `worker-contract`, `benchmark-local`,
  `benchmark-aws`). The operator Lambda keeps its handlers and references Books.
  Book job ids keep the same SHA-256 `owner:key` form, pinned by a test.
- New image entry point `/opt/book-worker/ForeignLanguageLearner.BookWorker`.
  Cloud Control accepts it and the previous one, and recognises .NET book
  worker releases by either source path.
- A Release test requires the worker Dockerfile and `.dockerignore` to contain
  exactly the BookWorker reference closure, without exams or PrivateCloud.
- Decision recorded in DECISIONS.md; PROJECT.md unchanged.

## 2026-12-19 — Reader top bar is one row with an "Aa" menu

- The row under the reader's navigation bar (Auto translate switch, new-words
  marker, layout icon) is gone. Above the text there is now one row: back,
  title, "Aa", Complete and the ⋮ menu.
- "Aa" (`reader.options`) holds text size, Book pages / Vertical scrolling,
  New words and Auto translate. Auto translate stays disabled in vertical
  scrolling. The YouTube reader's "Aa" has text size only.
- A spinner next to "Aa" shows while a page is being translated; the
  translation error strip with Retry and the "Translations in progress" alert
  are unchanged.
- No decision or project overview changed: this implements the top-bar part of
  the 2026-12-19 reader decision. The single player/selection dock is not done.

## 2026-12-19 — All .NET projects follow the coding rules (decision recorded in DECISIONS.md)

- Second pass of `docs/CODING_RULES.md` over Cloud, Translation, Billing,
  PrivateCloud (operator, books, catalog), the alignment pipeline, all Exams
  projects, Release, CloudControl, ExamDigitizer, AlignmentTools and every CDK
  stack. JSON is read and written through typed models; each repository works
  with typed entities and enums (translation, billing, operator, book, catalog
  and exam tables); every stack is composed from builders that keep resources
  in the stack scope.
- Wire formats, stored items, CLI and report output and all synthesized
  templates were compared with the previous code and match, except for edge
  cases on malformed data: stored items with an unknown enum value, a missing
  required attribute or a wrongly typed attribute now fail to read instead of
  passing through; some JSON objects (assessment provenance, book narration,
  book result) now have a fixed key order; malformed provider, config or tool
  input gives a clear error instead of an unhandled exception.
- Untyped JSON remains only where a contract needs an open or hashed shape
  (exam packages and assessment contracts, canonical fingerprints, policy
  pass-through, LLM output, operation journals); each place is commented.
  The old untyped helpers in `ForeignLanguageLearner.Cloud` and the alignment
  pipeline's `JsonObject` adapters are removed.
- Bug fixes found during the refactor: a second "delete account" in a warm
  Lambda no longer fails with 503 (the Apple client-secret key is no longer
  cached after disposal); exam requests with a non-string `section_id` or a lone
  UTF-16 surrogate now return 400 `INVALID_EXAM_REQUEST` instead of 500.
- The exam admin website code from #126 (admin service, index, drafts, site
  database stores, cloud package source, publication) follows the rules too:
  typed notes, drafts, audit entries, index and summaries, typed admin records
  in DynamoDB and SQLite, typed revision rows. Its HTTP output and stored items
  match #126; a draft edit that leaves an uncompilable `ai_assessment` is now
  saved and reported by validation instead of failing with 500.

## 2026-12-19 — Alignment code follows the coding rules (no behaviour change)

- The alignment backend reads and writes JSON through typed models: the job
  record (`AlignmentJob` with a `JobStatus` enum), idempotency, capability,
  counter and paid-reservation entities, HTTP requests and responses, the Step
  Functions input, worker manifests, outcomes and exit lines.
  `AlignmentRepository` hides keys, attribute names and update expressions
  behind typed methods.
- `AlignmentStack` is composed from builders (storage, network, worker task,
  Lambda factory, finalizer, workflow, functions, HTTP routes, monitoring). They
  create resources in the stack scope, so CloudFormation logical IDs and the
  synthesized templates are unchanged in public, paid and operator modes.
- `worker-image` writes its build-provenance report from a typed
  `WorkerBuildReport` and parses the image's `worker-contract` output as a
  typed `WorkerContractReport`.
- Wire formats, DynamoDB items and templates were checked against the previous
  code and match. No decision or project overview changed (the rules live in
  `docs/CODING_RULES.md`).

## 2026-12-19 — Editorial theme on iOS

- One set of semantic colour tokens (`App/Views/Theme.swift`): background,
  surface, divider, primary/secondary/reading text, accent, on-accent,
  selection and muted warm answer colours, each with a dark (#15130f page,
  #e8b36a accent) and a warm-paper light variant. Increase Contrast strengthens
  secondary text and dividers. The accent asset and app-wide tint use it.
- The app follows the system appearance: the forced dark mode in Library, Book
  details, Built-in library, Catalog, Import and Activity is removed.
- Serif (system New York) for large navigation titles, book titles, the reading
  text and practice phrases; interface text stays sans serif.
- Library opens with the book being read: language and length, a large serif
  title, where the reader stopped, a thin progress line and an accent
  "Continue reading" button. Book rows use hairline dividers and muted badges.
- Reader: warm page and reading text, accent selection and handles, themed
  selection dock and "Added" toast. New words are marked with a dotted
  secondary underline instead of yellow text; new words in an automatically
  translated sentence get accent dots; with Differentiate Without Color new
  words get a solid line. Words being learned are not underlined yet: the
  reader has no per-word learning state to draw from.
- Practice: serif phrase and context, a thin progress line, and equal-weight
  muted warm Wrong/Right buttons. Translate in Context, Dictionary, Settings
  and Activity take colours from the tokens without layout changes.
- PROJECT.md's Library description is updated. No decision changed: this
  implements direction 3 recorded on 2026-12-19.

## 2026-12-19 — Training answers match swipe sides; book deletion asks first

- Practice swipes now match the answer buttons: swipe right = Right
  (remembered), swipe left = Wrong. The swipe hint says so and appears only on
  the first three revealed cards (always shown under `--uitesting`).
- The reveal button and the Wrong/Right buttons are pinned to the bottom of the
  practice screen, so long context explanations no longer push them off-screen.
  Wrong and Right are equal 64 pt tinted buttons.
- Deleting a book from the library asks for confirmation and says how many
  dictionary phrases will be deleted with it.
- No decision or project overview changed: these implement the accepted P0
  items from `docs/MOBILE_UX_REDESIGN.md`.

## 2026-12-19 — Reader selection dock

- A short tap on a word selects it with handles and opens nothing. Taps on
  neighbouring words extend the phrase, a tap on its first or last word shrinks
  it, and a tap on empty space or the close button clears it. Whitespace and the
  gap between paragraphs never become a selection. Page turns stay on swipes.
- A bottom dock replaces the icon strip and the vertical-mode edit menu: the
  selected text, a free quick translation, Add to Dictionary, Explain, Listen,
  Sentence (when the sentence is auto-translated) and Copy. It covers the paused
  player while a selection exists.
- Add to Dictionary saves at once and shows "Added to Dictionary · Undo". Saving
  no longer waits for or depends on contextual translation; when it is not set
  up, the toast says so once and offers Settings.
- The Translate in Context sheet: the title follows the action, Add is pinned to
  the bottom, the provider line and Diagnostics are gone, and translation errors
  are shown inline instead of an alert.
- The selection tint is brighter in dark mode.

## 2026-12-19 — Mobile UX review, redesign options and UI playbook

- Added `docs/MOBILE_UX_REDESIGN.md`: a per-screen ergonomics review of the iOS
  app (reader selection and translation, dictionary, practice, onboarding),
  three visual directions, reader-selection variants and a prioritised backlog.
  Key findings: the paged reader's selection actions are three unlabeled icons at
  the bottom of the page next to the player; learning swipes are inverted
  relative to the Wrong/Right button order; answer buttons scroll off-screen.
- Added `docs/UI_PLAYBOOK.md`: manual UI scenarios from first launch through
  adding to the dictionary and practice, with accessibility identifiers,
  fixtures and an ergonomics checklist.
- Verified on the iOS simulator and recorded the decisions: reader selection
  separated from actions (select, extend, then act), editorial visual direction,
  accepted training and first-run proposals. Documentation only: no app
  behaviour changed.
## 2026-12-19 — Exam admin website (code only, not deployed)

- New private admin site under `/admin/` of the exam website: a dashboard of all
  exams with review state, flags, open notes and publication state; an exam screen
  that renders tasks as students see them, with keys, `?`/`i`/`!` markers, notes,
  drafts with JSON, illustration-region and audio-boundary editing, the original PDF
  page, diff, dry-run and explicit publication of a new revision, and a student view.
- Admin API `/v1/admin/*` runs in the local `Exams.Admin serve` host and in the
  exam-web Lambda; access requires the `exam-admins` Cognito group.
- The digitizer preview and the admin site share one renderer (`web/shared/`).
- iOS Exams tab keeps only catalog cards; a card opens the exam on the website in
  Safari View Controller. The native exam runner is removed.
- `ExamWebStack` describes the admin site, routes and group; nothing is deployed.

## 2026-12-19 — Catalog no longer shows "cancelled" as an error

- A catalog screen showed the system text for a cancelled request
  ("anulowane", "cancelled") in red when SwiftUI cancelled its polling.
  URLSession cancellation is now treated like task cancellation.

## 2026-12-19 — Catalog refreshes itself

- The Wolne Lektury catalog refreshes every Monday at 03:00 UTC instead of only on
  an operator request.
- A catalog import that fails because the source is gone or changed queues a
  refresh (at most once per six hours), so a provider media move heals itself.

## 2026-12-19 — Catalog refresh survives DynamoDB throttling

- The first catalog refresh after the media-host fix failed twice while
  publishing: every record of a generation shares one partition key, so the
  batch writes hit the single-partition limit and DynamoDB rejected whole
  `BatchWriteItem` requests (`WriteThrottleEvents` at both failures). The
  worker only retried unprocessed items, so the whole 1565-book walk restarted.
- Publishing now retries throttled requests and unprocessed items with
  backoff (up to 5 s, about two minutes in total) before giving up.
- `book_worker_retry` log lines now name the exception type and AWS or cloud
  error code (never the message), so the next failure is diagnosable.

## 2026-12-18 — Cloud Control keeps a 30-day operator session

- `operator-login --session-output` saves the operator client ID and refresh
  token (mode 600). Cloud Control accepts that file as its access token file
  and exchanges it for a 15-minute access token when tests run, so smoke checks
  no longer need a password sign-in before every deploy.
- The operator Cognito client's refresh token validity rises from 1 day to
  30 days; access and ID tokens stay at 15 minutes. This also lengthens
  operator app sessions.
## 2026-12-18 — Catalog accepts Wolne Lektury audio from object storage

- Wolne Lektury moved audio media (mp3/ogg/daisy) to its OVH Object Storage
  bucket `https://wolnelektury.s3.waw.io.cloud.ovh.net/book/` on 2026-11-25
  (upstream fnp/wolnelektury fc8859ef); the old `/media/book/mp3/` URLs now
  return 404 without a redirect. Book imports failed with SOURCE_UNAVAILABLE.
- The source URL check now accepts that bucket prefix for media only; text,
  EPUB, covers and the API stay on `https://wolnelektury.pl`. Existing catalog
  entries keep the old URLs until the next catalog refresh.

## 2026-12-18 — Release tool accepts `aws login` profiles

- `alignment-image --publish` failed with a missing `AWSSDK.Signin` assembly when
  the AWS profile was created by `aws login` (`login_session`). The Release tool
  now references `AWSSDK.Signin`, so the default profile resolves directly.
## 2026-12-18 — Cloud Control state endpoint lists release tags again

- `/api/state` failed with `InvalidOperationException` because the cached release
  tag array was attached to a second JSON object. Tags are now copied first.
## 2026-12-18 — Book worker alarms receive controller metrics

- The capacity controller now publishes WorkerTasks, IdleCompute and StarvedDemand
  with PutMetricData (permission limited to the FLL/BookWorker namespace). The
  previous JSON metric filters never matched, because Lambda prefixes text log
  lines with a timestamp and request ID, so the controller alarms were blind and
  ControllerSilent stayed in ALARM after the first production deployment.
- No decision or project overview changed.

## 2026-12-18 — Book worker scales to zero

- The book alignment Fargate service now deploys and idles at zero tasks. A
  serialized `BookScale` Lambda sets it to exactly 0 or 1 from durable job and
  lease state; the queue-only scale-out policy and its minimum of one are removed.
- The worker holds ECS task scale-in protection while it can receive or process
  work, honours a durable maintenance pause, and never claims a job after its
  third attempt; the controller fails such jobs without starting compute.
- Cloud Control pauses admission, waits for zero worker tasks before `cdk deploy`,
  forces the service back to zero after a rollback and resumes only after a
  verified deployment. The operator one-shot alignment workflow stays closed to
  new jobs so no second route bypasses the one-worker limit.
- New alarms: idle compute, starved demand, worker concurrency and a silent
  controller. Plan: docs/DOTNET_AWS_DEPLOYMENT_PLAN.md. Not yet deployed or
  accepted in AWS.

## 2026-12-18 — Local exams, audio tooling and CI in .NET

- Share complete exam package validation between authoring and administrative
  import. Migrate the durable local exam API, SQLite storage and explicit
  cloud publication/visibility commands to C#.
- Verify source-linked synthetic parity, local HTTP access, range requests,
  import replay, attempts, and cloud publication against DynamoDB Local and
  isolated S3. Import a real B1 package into temporary local storage.
- Move model process management, subtitle generation, batch alignment,
  EPUB extraction and archive/word-timing tooling to C#. Preserve direct
  Stable-ts/PyTorch inference and guided alignment in Python.
- Migrate XCTest shard planning and simulator orchestration, signing-profile
  validation and CI gating to the .NET release utility.
- Remove legacy Python backend, tool and orchestration implementations.
  Update the shared package and ML decisions and repository map.
- Verify all 26 solution projects build on .NET 11 with zero warnings, 214
  .NET tests pass with local DynamoDB, and direct language-model tests pass.
  Linux x86_64 Billing has 31 passing tests; its DynamoDB transaction test
  also passes in the full local integration suite. The pinned Whisper Base
  model aligned an eight-word synthetic speech sample offline in Linux.
- Synthesize all five CDK entry points and compare the eight existing stack
  templates with matching baseline context. Preserve all 500 logical IDs
  and resource types. AWS was not deployed.

## 2026-12-18 — Cloud Control .NET server

- Replace the Python loopback panel with an ASP.NET Core service. Preserve its
  configuration, explicit release preparation and deployment confirmation,
  archived-tag packaging, diagnostic reads and manual API requests.
- Use the configured AWS CLI profile for live resource inspection and verify
  immutable worker image descriptors and source revisions.
- Exercise the local panel with simulated AWS responses. No AWS deployment occurred.

## 2026-12-17 — Exam package tooling and CI release verification in .NET

- Move PDF extraction, resumable evidence batches, package builds and validation,
  local preview, native presentation auditing and numbered-gap curation to .NET.
- Move listening anchor search, forced-alignment orchestration and repeated-passage
  waveform checks to C#. Preserve the original audio coordinates and evidence hashes.
- Check the new presentation audit against 258 local revisions for 44 exam IDs.
  Compare the nine listening occurrences of a real exam with the prior locator.
- Use the .NET release utility to check annotated CI release tags and their successful
  main runs in Cloud Control.

## 2026-12-17 — .NET operator cloud and audio processing

- Move the operator API, book catalog, queue dispatcher and book worker to C#.
  Keep DynamoDB leases, versioned artifacts, chapter subtitle timings and
  atomic catalog publication.
- Move public and paid Alignment API, finalization, repair and worker processing
  to C#. Preserve capability and account boundaries, pinned inputs and quota
  settlement. Grant the reconciler scoped read access to execution and task status.
- Move worker image packaging, benchmark orchestration, operator login and
  book-library catalog preparation to the .NET release utility.
- Build the Linux worker and check its startup locally. Update the project map
  and record the inference boundary in DECISIONS.md. AWS was not deployed.

## 2026-12-17 — .NET 11 Lambda packages, Translation and C# infrastructure

- Target .NET 11 across the solution. Package .NET 11.0.1 and app-local ICU
  for the Lambda custom runtime on Amazon Linux 2023.
- Port Translation requests, dispatch, inference and reconciliation to C#.
  Preserve quotas, idempotency, exam assessment contracts and repository keys.
- Move AWS CDK stack definitions and assertions from TypeScript to C# for
  subscription, operator, alignment and benchmark infrastructure.
- Move Lambda asset building, public iOS cloud configuration and the DynamoDB
  Local test runner into the .NET release tool.
- Update the architecture decisions and repository map. No AWS resources were deployed.

## 2026-12-17 — Move Billing verification and handlers to .NET

- Package Billing Lambda handlers separately from the other cloud workloads.
- Verify App Store signatures and the two non-root certificate statuses online
  against the existing reviewed Apple trust anchors. Keep existing application,
  product, subscription ownership, idempotency and allowance rules.
- Use the C# account, purchase, notification, event and reconciliation handlers
  in cloud templates. Grant PurchaseSync scoped reading of the Usage table for
  its entitlement response. No AWS resources were deployed.
- Record the trust and packaging decisions in DECISIONS.md.

## 2026-12-17 — Add the .NET backend solution

- Add the root Visual Studio solution with all five existing .NET exam projects
  and source links to the Python alignment entry point and guided alignment module.
- Select the .NET 11 SDK from the repository root. Keep NuGet Audit enabled in
  the two local exam parity and smoke test build paths.
- Use `AWSSDK.Core` 4.0.3.3 in the exam AWS host to resolve GHSA-9cvc-h2w8-phrp.
- Move exam audio single-file and batch transcription orchestration to C#. Retain
  Stable-ts/PyTorch inference, original time coordinates and source-bound artifacts.
- Move the isolated exam website CDK stack and its Lambda package builder to C#.
  The synthesized template matched the TypeScript template with the same input asset.
- Run iOS test selection and verified-main tag creation through the .NET release
  tool. Keep the existing scope rules and strict annotated tag format.
- Record the audio runtime boundary in DECISIONS.md and the solution and current
  tooling entry points in PROJECT.md.

## 2026-12-08 — Complete local native exam presentation curation

- Replace the remaining 412 page-backed listening, reading and grammar tasks across 28
  exams with task-specific interactive content. Preserve source examples, official keys,
  scores, response capacities and audio; crop genuine illustrations individually.
- Support multiple source underlines and mixed letter-gap/word-choice passages in iOS
  and the web preview. Keep the existing single `underlined_text` string contract.
- Add structural presentation auditing, `build/validate --require-native`, and conservative
  numbered-gap candidates requiring separate source review. The final archive inventory
  covers 44 exams / 258 immutable revisions with zero minimum presentation debt.
- Store exam content and review evidence only in the external ExamSources checkpoint.
  Of 412 curated tasks, 77 have manual source review and 335 have independent source
  extraction/geometry verification; this is not blanket visual acceptance. Twenty-four
  new packages still await UI acceptance. Youth B1 March 2022 lacks completed audio
  alignment; the three previously truncated B2 recordings remain deferred.
- Validate with 87 digitizer tests, 22 backend service tests, web rendering/grading checks,
  source-specific score comparisons and actual Swift Codable round trips. No simulator,
  paid inference, cloud publication, activation or deployment was performed. Update
  DECISIONS.md and PROJECT.md to separate presentation completion from import acceptance.

## 2026-11-20 — Serve the curated January 2021 listening revision

- Publish the external `pl-b1-2021-01-adults-interactive-v1` package and move the
  sole active catalog pointer from the old page-backed January 2021 revision to
  `07d655fa61d3b04f91bb12b6781ba0b7205f7899fb0f9e37e1c33be04b8dd189`.
- Deliver the five listening tasks as 41 scored interactive responses with original
  choices/examples, one/two-speaker limits and 11 individually cropped photographs.
  Reading and grammar are unchanged and still require separate curation for this exam.
- Deploy the verified `.289` backend release through the prepared Cloud Control plan
  so the student projection includes illustration regions and public input limits.
  Retain the other 32 published exams as inactive and preserve all prior revisions.
- Validate the real cloud catalog and student projection through the SDK. End-user
  authenticated HTTP acceptance remains separate. Store release/publication receipts
  in the external ExamSources archive. Architectural decisions unchanged; update PROJECT.md
  to distinguish the published revision from its former locally prepared state.

## 2026-11-20 — Recover exam sessions after temporary Keychain unavailability

- Skip periodic identity reads while the app is in the background or protected data
  is unavailable. Defer synchronization while locked and retain local timer/checkpoint work.
- Preserve the loaded exam, catalog, attempt and saved answers after a temporary
  credential-read failure; suspend editing until identity is verified again. Clear
  in-memory owner data only on definitive sign-out/account invalidation.
- Separate authentication errors from operation errors, clear the authentication
  banner after successful revalidation and retry pending synchronization on recovery.
- Obtain exam identity from one actor-owned credential snapshot instead of two
  independent Keychain reads. Log Keychain operation/OSStatus without credentials.
- Record the recovery/security decision in DECISIONS.md; project overview unchanged.
  This is an iOS fix requiring a new app build, with no backend/data deployment.

## 2026-11-20 — Limit the cloud exam catalog to one active B1 exam

- Store mutable availability as an explicit boolean on the DynamoDB catalog pointer.
  Return only active examinations, deny hidden material/download/new-attempt requests
  with 404, and retain existing revisions and saved attempts.
- Publish new exams inactive; retain visibility through new revisions, including a
  concurrent administrator deactivation. Add an administrator-only set-active CLI.
- In AWS eu-north-1, keep January 2021 adult B1 active and mark the other 32 published
  exams inactive. Apply the catalog/filter change as a one-file operator Lambda hotfix;
  retain the original archive and before/after catalog snapshots outside Git.
- Update DECISIONS.md and PROJECT.md for the single-exam refinement phase. No packages,
  attempts or AWS resources are deleted and no exam content revision is switched.
- Validation: 53 backend examination tests passed. Verify the live table/catalog and
  material/new-attempt restrictions separately from end-user HTTP authentication.

## 2026-11-20 — Interactive listening and grouped examination catalog

- Replace the flat examination list with adaptive cards grouped by CEFR level and
  adults / children and teenagers, newest sessions first within each group, with search.
- Present listening one task at a time with saved task navigation, answer counts,
  previous/next controls and existing task audio in training / full recording in exam mode.
- Curate the first chronological adult B1 January 2021 listening package externally:
  I has a/b/c choices, II transport matching, III TAK/NIE statement cards, IV one/two
  speaker selection, V individual original photographs with numbered answer buttons.
  Preserve all 41 scored responses, 30 points, official keys and the original audio.
- Remove task-header PDF links from listening. Add validated, normalized illustration
  regions linked to individual questions, rendered from the verified source PDF in iOS
  and as clipped original page images in the retained web preview. Other examinations
  still need individual content conversion; do not hide their essential source material.
- Forward public input slot limits and illustration metadata through the student projection,
  while retaining the exclusion of grading keys and private contracts.
- Update DECISIONS.md and the examination workflow in PROJECT.md. The new immutable
  source package is prepared locally; cloud publication and backend deployment are separate.

## 2026-11-20 — Reject overlapping audio-anchor matches and repair grouped-token duplicates

- Treat overlapping anchor candidates as one spoken occurrence even when their starts
  are more than 20 seconds apart. A weak match cannot borrow words from the next
  reading and count that same reading twice. Preserve pauses around worked examples.
- Require every search anchor to be an actual source prefix/suffix; reject interior
  hints and changed boundary words before alignment. Only explicitly declared
  printed-number search expansions can change search spelling, without rewriting
  source text or recognition timestamps.
- Compare source tokens across grouped engine timing records when removing extra
  adjacent duplicates. Remove only entire surplus records when the resulting text
  exactly matches the source; retain intentional repetitions and all measured times.
- Real examination data and acoustic evidence remain in the external ExamSources
  archive. Project overview unchanged. Record the CI coverage decision in DECISIONS.md:
  server/tooling-only PR and main diffs skip simulator jobs while retaining backend
  contracts and device Release compilation; iOS input changes keep selected unit/UI tests.
- Add the physical-iPhone manual acceptance checklist for remaining acoustic, UI,
  offline/recovery, timer and mixed AI/manual grading cases. Live authenticated API
  acceptance passed; it does not certify those manual cases. Simulator checks excluded.
- Validation: 71 digitizer tests and 39 subtitle-aligner/worker tests passed;
  synthetic regressions cover overlapping matches, preserved pauses, grouped
  punctuation and intentional repetitions. Existing 28 package bounds were
  independently recomputed without changes.

## 2026-11-19 — Preserve long examination audio passages

- Accept source listening passages longer than six minutes, including C2 news blocks,
  while rejecting measured anchors outside the original recording. Preserve the full
  source task rather than imposing a fixed duration cap.
- Require end anchors to match the final source word as well as the full phrase;
  a high phrase score cannot accept a truncated ending. Retain exact concatenated
  word matches for ASR token splits and the existing bounded typo tolerance.
- Keep standalone dialogue punctuation with the following guided alignment chunk,
  preventing repeated words at a chunk boundary without dropping source tokens.
- Validation: all 65 digitizer tests passed, including long-passage preservation,
  missing final-word rejection, exact word splits and out-of-recording anchors.
  All 37 subtitle-aligner/worker tests passed, and the real failing dialogue excerpt
  aligned with exact source text after the punctuation fix. Four local playback
  controller tests passed after a single CI test failed; CI still needs confirmation.
- Record the user's decision to withhold an entire exam when its required official
  recording is incomplete; retain all local documents and diagnostics. Update the
  import guide for the deployed operator backend .277. Project overview unchanged.

## 2026-11-19 — Cloud examinations, external source archive and retained web prototype

- Add durable DynamoDB attempts/catalog and private, version-pinned S3 examination
  packages, authenticated operator/subscription routes and an administrator publication CLI.
  Validate locally before AWS initialization, verify immutable uploads and publish catalog,
  revision and idempotency receipt atomically. No live resources or exam data are deployed by this PR.
- Download native PDF/audio directly from signed S3 URLs without API credentials, verify
  their size/hash, and retain explicit draft recovery after definitive update rejection.
- Render examination illustration blocks from their referenced page in the verified local
  original PDF; retain the source page link and never fetch arbitrary image addresses.
- Keep unresolved manual-review fields pending even when AI fields in the same task have
  a result; exclude manual work from AI requests and avoid inferring task identity from prefixes.
- Extend source-declared partial credit to numeric and letter tokens; compile bounded
  free-text assessment contracts from task rubrics rather than grammar task numbers,
  including cross-response distinct-answer rules. Writing stays inactive.
- Keep actual profiles/packages/originals in external ExamSources; remove the previously
  tracked pilot profiles from the current tree and use synthetic exam fixtures in CI.
  Preserve the local web authoring interface and add a tested transport for its future
  authenticated backend client; hosted student UI remains future work.
- Document publication, versioning, access boundaries, interruption recovery and receipts
  in docs/EXAM_AWS_IMPORT.md. Update DECISIONS.md and PROJECT.md for cloud storage and
  the separation of code releases from examination data publication.
- Validation: all 181 backend contracts/integration tests, 62 digitizer tests, Node web
  checks and CDK synthesis assertions passed. The iOS simulator build and eight exam tests
  passed; deployed authenticated flows, real two-device recovery and live AI quality
  remain unverified.

## 2026-11-18 — Archive batch preparation and additional B1 packages

- Add resumable, source-bound PDF evidence extraction and sequential cached-model ASR
  with atomic output, locks, integrity checks, progress records and explicit review states.
- Complete evidence and rough recognition for the other 43 archive sets: 1,690 PDF pages
  and 22.649 hours of audio. Independently audit original and derived hashes; extracted
  evidence and recognition remain distinct from reviewed interactive exam imports.
- Curate adult B1 February/April 2024 and June/November 2023 with their actual item counts,
  slot limits, examples, official keys and literal publisher inconsistencies. Run the
  existing aligner on all nine recorded occurrences for each set, retaining acoustic flags.
- Make assessment ambiguity notes depend on actual unresolved rubrics instead of a June
  task number. New packages use the generic source-bound assessment contract. Handle typo/split-word ASR anchors
  with recorded match evidence and retain review-image subdirectories without collisions.
- Update DECISIONS.md with stage/provenance boundaries and PROJECT.md with batch coverage.
  No cloud exam publication, live grading or claim of human acoustic acceptance is made.
- Validation: 56 digitizer tests and 24 backend assessment/import tests passed; five
  source-linked packages, including the original pilot, passed full package validation.

## 2026-11-18 — Native exams and persistent local backend pilot

- Add a separate Exams tab with JSON-driven listening, reading and grammar layouts,
  training/exam audio, interruption recovery and automatic timed submission.
- Add local-first attempts/outbox, authenticated synchronization, explicit conflict review
  and retained/exportable local drafts. Keep accounts/provider scopes separate.
- Add immutable package dry-run/commit, persistent SQLite attempts, deterministic server
  grading, student projections without keys and an authenticated loopback pilot API.
- Connect grammar V/VI assessments to translation settings, personal-key transport and the
  existing subscription request ledger/provider. Preserve strict score/rationale validation
  and explicit pending/unknown outcomes; the web emulator still uses AI placeholders.
- Place the verified package in ExamSources/generated and import its first revision into
  ExamSources/backend-pilot. No production deployment or live model assessment is claimed.
- Record storage/authentication/deadline decisions in DECISIONS.md and the supported exam
  workflow in PROJECT.md. See docs/EXAMS.md for local commands and current boundaries.
- Validation: 159 backend tests passed (2 skipped), 31 digitizer tests passed, real-profile
  web checks passed, and actual server JSON decoded/round-tripped through the native models.
  The final iOS simulator build and all six new unit tests passed. Manual exam UI flows,
  two-device UI recovery, system-call interruption and live AI grading remain unverified.

## 2026-11-17 — Source-linked examination imports and local simulation

- Add reusable PDF evidence extraction, reviewed-profile compilation, JSON Schema and
  semantic validation for backend exam import packages. Retain originals, stable item IDs,
  physical-page references, official keys, alternative writing sets and assessment rubrics.
- Digitize adult B1, 22–23 June 2024: 125 listening/reading/grammar response fields plus six
  writing prompts. Preserve speaking as source_missing because oral tasks are not supplied.
- Add local JSON-driven simulation with persistent responses/timers, objective scoring,
  explicit pending AI placeholders, original-page links and byte-range audio playback.
- Match PDF layouts with statement/matching tables, inline fields and visible clickable
  word choices. Preserve original answer identities when displaying reading IV as numbers.
- Score listening V's numeric partial answers deterministically with deduplication and
  original slot limits. Prepare strict score/rationale AI contracts for grammar V/VI.
- Select training/exam before starting; provide bounded task players in training and one
  full original recording without manual pause/seek in exam mode, with interruption resume.
  Keep writing in the import only. Document planned local-first/cross-device synchronization.
- Add source-hash-bound audio transcription, occurrence matching and reuse of the existing
  aligner: five tasks/nine actual playbacks. Retain timing/repetition review flags rather
  than interpreting successful alignment as completed acoustic review.
- Record the import/assessment boundary in DECISIONS.md and the local authoring workflow in
  PROJECT.md. No backend deployment, production database import or iOS screen is included.

## 2026-11-17 — Import catalog source and attribution resources in strict book packages

- Fix catalog ZIP import rejecting `provenance.json` as an unreferenced file before reaching
  existing source/attribution extraction. Define optional root-level `provenance.json` and
  `source.epub` once for strict admission, size checks and extraction.
- Preserve both files verbatim through prepare/retry and library move; retain the 2 MB/10 MB
  limits and rejection of other unknown files. No backend change or reprocessing is needed.
- Record the package-resource decision and contract. PROJECT.md purpose/workflows are unchanged.
- Validation: all 336 local iOS unit tests passed, including three package-resource
  regressions; generic iOS Release build passed with signing disabled.

## 2026-11-17 — Stable navigation from catalog import requests

- Use one typed catalog navigation stack for requests, genres and book details. Routes
  identify books by stable IDs rather than mixing destination-view and value-based pushes.
- Keep selected book details open while request statuses update, and preserve the return
  path through the requests list. Add a UI regression for two books across polling updates.
- Record the routing decision in DECISIONS.md. PROJECT.md purpose and workflows are unchanged.
- Validation: simulator UI regression passed across two book selections and background
  status updates; generic iOS Release build passed with signing disabled.

## 2026-11-17 — Show cached catalog immediately and load first pages progressively

- Persist complete catalog and ready-library metadata on device. Restore it when opening
  the catalog, refresh after one hour, and let explicit Refresh bypass the interval.
- Display pages as they arrive on the first load and load ready books independently.
  Previously the client waited for every sequential 100-book page, followed by the library
  request, before completing the initial catalog load.
- Preserve complete cached data on network failures; never persist a partial page sequence
  as a complete catalog. Document the cache boundary in DECISIONS.md and CATALOG.md.
  Project purpose and supported workflows in PROJECT.md are unchanged. No backend changes.
- Validation: 333 local iOS unit tests passed, including 8 cache/loading regressions;
  generic iOS Release build passed with signing disabled. Device timing remains unmeasured.

## 2026-11-17 — Explicit pre-release development policy

- AGENTS.md now records that the app is unpublished in the App Store; the first publication
  date will be recorded separately. Until then, breaking changes and replacement of obsolete
  code are acceptable. Prefer root-cause fixes and coherent redesigns over temporary
  workarounds or compatibility solely for old test versions.
- Record this development decision in DECISIONS.md. Project purpose and supported workflows
  in PROJECT.md are unchanged.

## 2026-11-17 — Shared client download pipeline for synchronized and library books

- Fix ready catalog books failing with “Invalid artifact address.” when the API returns
  a valid global S3 signed URL. Accept global, Stockholm regional and dual-stack S3 URLs
  in virtual-hosted and path-style forms without rewriting signed paths or query strings.
- Share ZIP downloads, size/SHA-256 verification, cancellation and temporary-file cleanup
  between the built-in library and cloud/catalog results. Validate redirect destinations
  and reject non-S3 hosts, other Regions, URL credentials, fragments and nonstandard ports.
- Record the shared transfer boundary in DECISIONS.md. PROJECT.md workflow and project
  purpose are unchanged. This client fix requires a new iOS build; backend code is unchanged.
- Validation: 325 local unit tests passed; the shared Swift downloader fetched the
  existing 32,804,096-byte Antek artifact from its global S3 signed URL and matched
  the published SHA-256. Physical-device installation remains unverified.

## 2026-11-17 — Include catalog modules in the deployed operator Lambda package

- Fix authenticated catalog routes returning `INFRASTRUCTURE_FAILURE`: the operator
  Lambda builder omitted `backend/catalog` although the book API imports it at runtime.
- Package the catalog API, repository, provider source and processing modules; keep tests
  excluded. Extend the asset packaging regression to require all catalog source modules.
- Validation: all 33 CI tests passed; a real hash-locked Linux Lambda asset was built,
  and catalog API/processing imported from that asset in an isolated Python process.
- No architectural/product decision or project overview changed; DECISIONS.md and
  PROJECT.md remain unchanged. Deployment does not imply a real-book alignment test.

## 2026-11-17 — Defer manual alignment benchmark deployment gate

- Remove mandatory image-matched benchmark reports from Cloud Control readiness, plan
  preparation and operator/subscription CDK synthesis. Remove the dashboard report field.
- Keep immutable worker digest/contract checks, verified CI releases, authentication,
  deployment review and existing runtime admission limits unchanged.
- Preserve saved legacy configuration and optional existing report forwarding for old tags.
- Validation: 75 existing/updated Cloud Control and benchmark-driver tests, an additional
  full audio-plan preparation regression and all CDK type/infrastructure assertions passed.
- Record the decision in DECISIONS.md, workflow in PROJECT.md and the future pipeline
  integration work in DEFERRED_DECISIONS.md. Project purpose is unchanged.

## 2026-11-16 — Catalog integration regression fixes

- Keep the standalone Practice tab removed while exposing the existing practice screen,
  listening mode and cooldown settings from the Dictionary toolbar.
- Update navigation, language, accessibility, activity and practice UI scenarios to use
  Dictionary → Practice. Check that Catalog replaces the former Practice tab.
- Run backend test discovery with the repository as its import root (`-t .`) so catalog
  downloader mocks target the same modules as the worker code.
- Record the navigation decision in DECISIONS.md and workflow in PROJECT.md;
  project purpose and cloud deployment boundaries are unchanged.
- Validation: 132 backend tests without skips, 316 iOS unit tests, all 11 previously
  failing UI scenarios, 33 CI tests and device Release compilation passed. The other
  53 UI scenarios passed in the preceding complete run; see docs/CATALOG.md for scope.

## 2026-11-16 — Wolne Lektury catalog and shared imports

- Add an operator-only Catalog tab with dark genre shelves, search, book details,
  existing ready books and persistent import progress. Remove the separate Practice tab;
  dictionary practice remains available.
- Add manual catalog refresh and on-demand source downloads to S3. Concurrent requests
  for the same source/pipeline version share one durable job and its progress.
- Preserve audio chapters and chapter-local timings in generated packages; retain source
  attribution and reuse prepared results. Keep one worker and explicit size validation.
- Record architecture in DECISIONS.md, workflow in PROJECT.md and pre-release follow-ups
  in DEFERRED_DECISIONS.md. No live deployment or catalog population performed by this PR.
- Validation before the user requested stopping tests: catalog/API, worker and CDK checks
  passed in focused runs. Full iOS build was blocked by package/network/cache sandbox
  restrictions; three HTTP tests could not bind a local port. Further tests skipped at
  the user's request. Full build and end-to-end import remain release requirements.

## 2026-11-16 — Wolne Lektury discovery and shared on-demand imports (implementation, not deployed)

- Add a dark genre-shelf Catalog tab with search, book details, prepared library titles, and persistent import requests. Remove the dedicated Practice tab; dictionary learning remains available.
- Add operator-authenticated DynamoDB catalog snapshots and a manual refresh API. Source media is fetched only for requested books and cached in S3.
- Share one leased alignment job/progress/result per source version and pipeline; preserve chapters and local word timings in output packages. Keep one processing worker.
- Keep the current 100 MB input and 100 output-chapter validation limits. Larger-book paid entitlements and measured limits are release blockers in docs/FUTURE_IMPROVEMENTS.md.
- Architectural/product decisions and project workflow changed; see DECISIONS.md and PROJECT.md.
- Not deployed or seeded in AWS. Full iOS build was blocked by host sandbox/SwiftPM restrictions; further tests deferred at user request. See docs/CATALOG.md for validation and remaining acceptance work.

## 2026-11-16 — YouTube browsing, covers, subtitle replacement and playback resume

- Add **Open YouTube** for searching in the embedded homepage without pasting a link.
- Save the public video thumbnail as a bounded local JPEG cover, with standard-quality
  fallback and optional failure; unavailable artwork does not block caption import.
- Mark YouTube items visibly, persist their source link, and add source/open and subtitle
  update actions to the library, details and reader. Replace captions in the same item,
  preserving video position/cover and historical dictionary languages. Show the captured
  language; switching requires recapturing the chosen YouTube caption track, including
  correct language reporting for YouTube-translated tracks.
- Request autoplay at the saved position, persist progress periodically/on exit, and ignore
  unready timing samples so reopening/loading cannot erase the saved position.
- Record these behavior/storage decisions in DECISIONS.md and supported workflow in
  PROJECT.md. Project purpose is unchanged.

## 2026-11-15 — Cloud Control request loading indicators

- Show an accessible header spinner for foreground reads, tab navigation and manual actions;
  add busy indicators to refresh, pagination, readiness and save buttons. Clear indicators after
  success or failure and keep shared indicators active while overlapping requests finish.
- Keep scheduled background polling silent and reuse in-flight state/status reads when the
  user refreshes or changes tabs. Add delayed/failed offline responses for browser verification.
- Architecture/product decisions and the project overview are unchanged; DECISIONS.md and
  PROJECT.md need no update. No AWS resource or permission changes.

## 2026-11-15 — Strict sentence translation and word-sized dotted markers

- Split automatic translation strictly at sentence-ending punctuation, including
  ellipsis/mixed punctuation clusters and closing quotes. Ignore subtitle/line/page
  breaks when locating the complete sentence. Send only that sentence as selection
  and request context, with original source offsets preserved.
- Draw translated dots only under currently yellow new words, using the exact glyph
  ranges instead of full-line enclosing rectangles. Hide dots when highlighting is
  disabled or words lose yellow after leaving the page; saved translations remain.
- Ignore legacy anchors that span multiple strict sentences, preserving valid cache,
  dictionary and studied vocabulary. Add Polish dialogue, stale-cache and pixel
  regression coverage. Update DECISIONS.md, PROJECT.md and the feature specification
  for the corrected behavior; project purpose is unchanged.
- Validation: all 312 iOS unit tests and 14 reader UI scenarios pass; unsigned
  device Release builds. Visually verify the Polish dialogue screenshot and
  one-sentence preview; the marker pixel test also passes in an explicit light
  appearance. Provider answers are fixtures; no backend deployment is needed.

## 2026-11-15 — Block legacy worker images from book-queue deployments

- Fix Cloud Control accepting an existing pilot image for the book ECS service, which then
  crashed on missing ALIGNMENT_INPUT. Require digest-verified ECR image configuration with
  book-queue-v1 support, Linux/amd64, the expected entrypoint and source revision during readiness,
  preparation and deployment; keep legacy-only rollback releases compatible.
- Stamp new image contracts/revision and run an offline entrypoint/import smoke check before
  publication. Require clean source when publishing; keep exact-image benchmark requirements.
- Document mixed-stack rollback recovery. DECISIONS.md records the image compatibility contract;
  the project purpose and major boundaries are unchanged, so PROJECT.md needs no update.

## 2026-11-14 — Weekly and monthly API error filters

- Add 7-day and 30-day periods to Cloud Control's API errors/logs view alongside 1/24 hours.
  Apply the same time range to CloudWatch request/5xx metrics and paginated error logs; disclose
  log-retention limits. No AWS retention or resource settings change.
- Architecture/product decisions and the project overview are unchanged; DECISIONS.md and
  PROJECT.md need no update.

## 2026-11-14 — Automatic sentence translation on book pages

- Add a compact top strip to local book readers with session-only per-book auto
  translation, new-word highlighting and layout controls. Translate complete
  sentences containing the page-entry snapshot of new forms, without word analysis.
- Persist shared case-insensitive, language-paired results and source-text anchors
  separately from DictionaryEntry. Dotted clickable underlines survive reopening
  and repagination; saved translations remain available in vertical layout/offline.
  Whole-sentence dictionary insertion is explicit and reuses the saved translation.
- Save translation, anchor and studied forms atomically. Keep yellow highlights
  through the page visit; block manual arrows/swipes while that page has pending
  work, allow audio following, and cancel unfinished work with late-response fencing
  when disabled. Errors release the page lock and support explicit retry.
- Extend only phrase-only requests to 1400/2800 UTF-16 input/output units. The
  cloud contract change needs a normal backend release; no infrastructure changes,
  deployment or live model inference are included. Portable library backups retain
  studied vocabulary but do not export this local translation cache/anchors.
- Update DECISIONS.md, PROJECT.md and the agreed specification for the implemented
  workflow and boundaries. Project purpose is unchanged.
- Validation: 308 iOS unit tests and 13 iPhone Simulator UI scenarios pass, as does
  unsigned device Release. The shared translation/operator backend suite passes
  45 tests with two optional local-DynamoDB concurrency skips. UI/provider tests
  use fixtures; no live paid inference, device signing or deployment was performed.

## 2026-11-14 — Cloud Control diagnostics and manual API tests

- Add local Swagger/manual relay, scoped S3 browsing, AWS cost/credit summaries, retained
  alignment usage metrics, 5xx/error-log views and structured prepared-deployment resource changes.
- Reconcile with merged queue-based alignment/library changes, validate SDK pagination, test
  scoped/partial telemetry, relay guards and stale plans, and exercise diagnostic/Swagger screens
  in desktop/mobile browser layouts. Cache tag discovery to avoid repeated Git scans per poll.
  See docs/CLOUD_CONTROL_OBSERVABILITY.md for permissions and metric/validation boundaries.
- Record local-only/read-only diagnostics and relay decisions in DECISIONS.md; update PROJECT.md
  with the supported workflow. No AWS deployment, IAM change, release tag or image publication.

## 2026-11-13 — Agree paged-reader automatic translation requirements

- Add [the agreed feature specification](../docs/AUTO_TRANSLATION_REQUIREMENTS.md)
  for sentence-only automatic translation on pages with new words, a compact top
  control strip, session-only per-book opt-in, persistent shared results/text
  anchors, optional whole-sentence dictionary capture and delayed yellow-highlight removal.
- Specify blocking manual page turns while translations are pending, toggle-off
  cancellation with late-response rejection, continuing audio following, error
  recovery, vertical-layout boundaries and acceptance scenarios.
- Record planned product/data-lifecycle decisions in DECISIONS.md. This is a
  documentation-only agreement, not an implemented feature. Project purpose,
  currently supported workflows and major boundaries are unchanged; PROJECT.md
  needs no update until implementation.

## 2026-11-13 — S3 library identity and presentation

- S3 book library now uses the main library's cover-led dark rows, shows author/language/chapter count/archive size, and offers sourced author biographies for the initial nine books. Reading progress, duration and word statistics are omitted from this catalog.
- Persist the permanent catalog ID on imported books and in backups. Already imported books open from the catalog; a final import check prevents another copy and preserves existing progress. Exact text/track fingerprints recognize older renamed imports. Existing duplicate copies remain intact; deleting a book permits reimport.
- Catalog preparation preserves IDs across archive updates and emits author metadata, chapter counts and content fingerprints. Bundled metadata supports the existing API without an AWS deployment.
- DECISIONS.md records catalog identity and editorial metadata. The project purpose and major boundaries are unchanged; PROJECT.md needs no update.

## 2026-11-13 — Queue-based cloud book alignment

- Add the native three-step alignment wizard for audio/audio ZIP plus UTF-8 TXT or EPUB, local
  validation, client-built ZIP ≤100 MB, direct signed S3 upload, separate queue submission,
  API-driven progress, durable draft/request recovery and verified book download/import.
- Add owner-keyed DynamoDB requests/history, stream outbox + scheduled lease recovery, SQS and
  a serial Fargate book worker. Recheck actual pinned input size/hash; prepare EPUB and joined
  audio, align without the legacy five-minute duration cap, and publish subtitles/word timings.
- Replace operator pilot HTTP routes with queue-only book routes. Keep legacy resources during
  migration; public-test/paid APIs are unchanged. Record architecture/workflow changes in
  DECISIONS.md, PROJECT.md and docs/CLOUD_BOOK_ALIGNMENT.md. A new image and normal deployment
  are required; local tests do not establish long-book acoustic quality or live AWS acceptance.
- Local validation after syncing main: 291 iOS unit tests and the wizard relaunch UI test pass;
  unsigned device Release builds. Backend: 120 tests (2 optional skips); aligner: 31 tests; new book worker:
  7 tests including a 306-second fake-engine pipeline, S3 publication and lease-loss fencing.
  All CDK assertions, 46 Cloud Control/benchmark tests and 32 CI/asset-packaging tests pass.

## 2026-11-13 — Forward model/reasoning choices and show translation routing

- Snapshot the selected provider mode, model and supported reasoning effort at the start of
  contextual translation/word explanation. Pass model and reasoning through both cloud payloads;
  expose those settings in subscription mode while keeping personal prompts/key private.
- Accept optional paired `model`/`reasoning_effort` fields in both backend assemblies, validate an
  app-aligned allowlist before admission, retain them through subscription queue execution and
  forward them unchanged to OpenAI. Preserve old-client defaults, server output/time caps,
  admission controls, and no automatic paid retries. Settings participate in idempotency hashes.
- Label active contextual requests in preview/dictionary/learning/word disclosure as direct
  OpenAI or cloud backend with model/effort; label Apple translation on-device. Labels use the
  same captured settings as the request, including when preferences change while it is running.
- Update architecture decisions, project workflow and API/setup docs. No deployment, live model
  inference, or operator translation-mode wiring is claimed by this change.

## 2026-11-11 — YouTube import with synchronized transcripts

- Add YouTube URL import and a Safari Share Extension with confirmation before library insertion.
  Store cue text/times locally and stream video through the embedded YouTube player. Reuse
  native reading, vocabulary indexing, translation and dictionary selection.
- Report missing/inaccessible captions; preserve cue timing without inventing word timing or
  offline phrase audio. Simulator Debug and paid-team Release use App Group handoff;
  Personal Team device Debug retains in-app URL import and empty entitlements.
- Update architectural decisions, project workflow and docs/YOUTUBE_IMPORT.md. No Apple
  provisioning changes, release publication or deployment are included.
- Verify both real Safari Share and in-app URL import on iPhone 17 Pro / iOS 26.5 with
  six English cues from `jNQXAC9IVRw`, including library insertion and online playback
  with native cue highlighting. All 283 unit tests, four extractor tests and 31 CI tests
  pass; unsigned device Release compiles. Broader content coverage and paid-team device
  signing remain unverified.

## 2026-11-11 — Automatically renew the built-in library session

- Replace manual access-token pasting with operator username/password sign-in in library settings.
  Confirm the backend operator profile before saving access/refresh tokens in device-only Keychain;
  never persist the password or export session credentials in library backups.
- Refresh before expiry and retry a library GET once after 401. Share concurrent refreshes, retain
  credentials on transient network errors, clear revoked sessions, and prevent late refresh/login
  responses from restoring a signed-out session. Sign-out clears locally and revokes the refresh token.
- Existing access-only installations need one password sign-in; their old manually pasted token
  cannot be converted into a refresh token. No backend redeployment or token lifetime change.
- Record deployed operator release 228 and its six passing public boundary checks; authenticated
  post-deployment/model checks remain pending. Update decisions and project workflow for native
  private-operator library login. Apple subscription
  sessions and personal OpenAI keys remain separate.

## 2026-11-11 — Personal Team device signing

- Debug builds now use an empty entitlement file so local device provisioning does not request the unsupported Sign in with Apple capability. Release builds retain the native capability.
- Documented the paid-team requirement for Release and native Apple reauthentication/recovery testing.
- Signing configuration decision recorded in DECISIONS.md; project purpose and boundaries are unchanged, so PROJECT.md is unchanged.

## 2026-11-11 — Prepare private backend migration from Bedrock to OpenAI

- Replace the operator Qwen Converse provider with the existing OpenAI Responses integration,
  defaulting to GPT-5 mini/minimal reasoning like the app, strict JSON and server validation.
- Preserve one-submission idempotency/unknown outcomes and the 2048-token cap; use an 18-second
  operator timeout without changing the subscription worker's 45-second default.
- Add a same-project Stockholm Secrets Manager ARN to CDK/dashboard configuration, scope key
  read permission to the translation handler, and replace Bedrock readiness with secret metadata.
  Health/login/audio do not fetch the provider key. No secret enters source or browser settings.
- Update rollout/setup instructions, architecture decisions and project status. Live OpenAI
  acceptance and deployment require a configured secret and a new verified release; neither is
  claimed by this implementation. Existing unknown Bedrock requests are not retried.

## 2026-11-11 — Curated downloadable book library

- Added an operator-authenticated catalog and short-lived S3 download links, a native library
  screen, and a separate Keychain access-token setting. Downloaded ZIPs are size/hash checked
  and passed to the existing complete-book import wizard.
- Added retained private storage infrastructure and a CRC/SHA-256 catalog preparation helper
  for complete audiobook packages. See [publishing guide](../docs/BOOK_LIBRARY.md).
- Decisions and project overview updated for the curated-library workflow.

# Project changelog


## 2026-11-11 — Recover the dashboard after the first operator deployment

- Confirm release v0.0.1-backend.216 deployed both operator stacks successfully. The post-deployment
  warning came from selecting an empty, undeployed subscription foundation before the operator API.
  Skip undeployed/empty endpoints while retaining HTTPS, Region and hostname validation.
- Treat only UUID-named JSON files as operation records. CDK's `<id>.outputs.json` remains available
  as evidence but no longer breaks startup recovery or `/api/state` sorting after deployment.
- Validation: all 42 control-panel tests pass, including both regressions. The live dashboard is
  restored and six safe HTTPS smoke checks pass. Both stacks are CREATE_COMPLETE; unauthenticated
  `/v1/health` and `/v1/me` return 401. The console-created operator does not yet exist; authenticated
  application functionality remains unverified. No repeat deployment is needed for these panel fixes.
- No architectural decision changed. PROJECT.md records the deployed private pilot and preserves
  the undeployed subscription/public-test and unconnected iOS boundaries.

## 2026-11-11 — Complete CDK bootstrap and accept standard manifest stack names

- After explicit approval of the persistent AdministratorAccess execution role, create Stockholm
  CDKToolkit v32 with same-project trust, AWS-managed key choice and termination protection.
  Bootstrap must run from a neutral directory so the default alignment app is not synthesized first.
- Fix plan validation for real CDK manifests that omit `properties.stackName`: use the artifact ID,
  matching the pinned CDK cloud-assembly API. Keep explicit stack-name and project/Region checks.
- Retain complete first-deployment diffs up to 500 KB with a bounded 750 KB operation log; continue
  rejecting larger truncated plans. Keep JWT/AWS-key redaction before persistence.
- Validation: 40 control-panel tests pass, including complete initial diffs, oversized rejection,
  redaction, absent-name preparation and rejection of an
  explicit unexpected stack or foreign environment. Live toolkit status is CREATE_COMPLETE and
  all readiness checks passed after bootstrap. The final live plan retry was blocked by an expired
  AWS login session; no ready plan or application deployment is claimed.
- No architectural decision changed; PROJECT.md updates operational readiness and the guide records
  the tested bootstrap invocation.


## 2026-11-10 — Explain missing CDK bootstrap during plan preparation

- Reuse the same missing-CDKToolkit check in readiness and first-stage preparation, replacing the
  opaque `Operation unavailable: ValidationError` with a one-time bootstrap instruction and guide link.
  Other validation/authorization errors retain their own classification; no bootstrap is automatic.
- Validation: 37 control-panel tests pass, including missing-stack handling, unrelated service errors
  and stopping preparation before asset building. No architecture or project overview changed.
- Reviewed the pinned CLI bootstrap template for Stockholm. Execution was rejected by automatic
  approval review because its persistent CloudFormation role uses AdministratorAccess without
  explicit approval of that IAM change. CDKToolkit remains absent; no bootstrap creation is claimed.


## 2026-11-10 — Execute and retain the private Polish audio benchmark

- Run the published pilot image on native Stockholm Fargate: one strict failure, then three
  successful cold runs in the existing keep-untimed-words mode (113–124 seconds per 300-second audio).
  Preserve all 626 words, 15 untimed-word flags and identical SRTs. Conservative peak memory is
  1,173.69 MiB; calculated task/IPv4 cost across all four attempts is $0.02748, excluding other services.
- Keep actual inputs/provenance/raw results/video outside Git; generate an image-matched report.
  Record the user's acceptance and explicit manual-check waiver without claiming listening review.
  Point Cloud Control at that report and image; both readiness checks pass after restart.
- Confirm temporary stack DELETE_COMPLETE and retain ECR. Add the stack Purpose tag to the CLI
  deployment example and expose the existing review-required mode explicitly in measurement helpers.
- Validation: live native runs, report validation, teardown/ECR checks, harness regressions and
  workflow lint. DECISIONS.md records scoped user acceptance; PROJECT.md records readiness boundaries.
  Application bootstrap/API deployment have not been performed.


## 2026-11-10 — Limit first-stage audio to a Polish five-minute pilot

- Restrict operator audio admission to Polish and enforce actual ≤300-second audio in the worker
  and cue validation. CDK applies the same pilot scope to alignment functions and worker tasks.
- Require an image-matched three-run, 300-second Polish report in both Cloud Control and CDK;
  retain reviewed quality, runtime, memory and cost gates. Stage-two requirements remain unchanged.
- Explain the scope and missing-evidence requirements in the dashboard and operational guides.
  DECISIONS.md and PROJECT.md record the narrower initial release boundary.
- Add an independent bootstrap-free private Fargate benchmark plan, real engine driver/controller,
  input/driver checksums, failure-evidence preservation, per-task time limits and guarded cleanup.
  This provisions no API/service and does not bypass the application benchmark gate.
- Validation: boundary/language/report tests, failure/privacy harness regression, all four CDK suites
  and CloudFormation ValidateTemplate pass. Native cloud execution/listening acceptance remain pending.
  The ARM-host x86 local experiment was stopped after 26.1 audio seconds took 213 seconds; it is not
  a completed performance/cost benchmark. No accepted report or API deployment is claimed.

## 2026-11-10 — Complete the Linux audio worker dependency lock

- Pin Whisper's Linux/x86_64 Triton dependency to 3.3.1 with the official CPython 3.12 wheel hash.
  This fixes strict Docker builds failing on unpinned `triton>=2`; CPU-only PyTorch and hash enforcement remain unchanged.
- Add a real Linux dependency-resolution/hash check to backend CI, with pip caching for the worker
  and billing locks. It performs a dry run so worker versions do not replace backend test dependencies.
- Validation: strict Linux/amd64 Docker build succeeds; pip check reports no broken requirements.
  Offline runtime checks pass as UID 65532: CPU-only PyTorch/torchaudio, multilingual Whisper base
  loading, model checksum and worker import. Three worker-adapter tests, workflow lint and diff checks pass.
  This is a runtime smoke check, not the real-audio quality/cost benchmark.
- No architectural decision or project overview changed.

## 2026-11-09 — Reuse one simulator for exhaustive unit-only CI

- Main push and other runs without UI coverage now overlap simulator boot with compilation, then
  discover and execute the complete frozen unit suite on that same runner/device. Remove the
  duplicate unit consumer boot and artifact handoff. UI-selected PRs retain all matrix shards.
- Preserve exact discovered-method/count checks, revision/Xcode/architecture binding, diagnostics,
  25-minute budgets, one discovery-infrastructure retry and no automatic actual-test retries.
  The aggregate accepts a skipped matrix only after successful combined unit execution and Release.
- Evidence: main CI 42710302925 spent 128 s compiling and 561 s booting/discovering before a second
  consumer boot. Local combined execution passes all 273 unit tests with zero skips; 31 CI regression
  tests cover reuse, retry boundaries, count enforcement and required-gate failure cases. Hosted
  speed improvement remains to be measured; no fixed completion-time claim.
- DECISIONS.md records the unit lifecycle change; PROJECT.md and the CI runbook describe the new path.

## 2026-11-09 — Readable versioned backend releases

- Produce annotated backend versions such as `v0.0.1-backend.123`, using tracked backend/VERSION and
  the successful main CI run number. Keep the full tested SHA and CI run URL in immutable metadata.
- Update Cloud Control fetching/listing/verification and version labels while retaining legacy tag
  rollback and first-stage operator compatibility. No old tag is moved, renamed or deleted.
- Add disposable local-origin coverage for valid refspec fetching, metadata/source binding,
  successful-main CI verification, immutable reruns, invalid versions and legacy rollback.
- Validation: all 34 control-panel/local-Git tests pass, including real fetch refspecs and producer
  reruns; shell/JavaScript syntax and diff checks pass. No remote release tags are minted by tests.
- DECISIONS.md records the naming and verification contract; PROJECT.md and publication guides
  describe version selection. No AWS resource, deployment behavior or iOS product behavior changes.

## 2026-11-09 — Publish the private first stage through Cloud Control

- Implement an independent operator CDK assembly with console-created Cognito password/SRP login,
  JWT/live-session checks and permanent subject binding. Add direct regional Qwen3 translations/
  word explanations, bounded inference without SDK retries, transactional daily admission and
  24-hour idempotent result recovery; no Apple, subscription or SQS inference dependency.
- Protect reused alignment routes with operator authentication; retain private S3, Fargate workflow,
  admission/recovery logic and real image/benchmark gates. Pin verified availability zones for
  lookup-free assembly. Add one-week logs, token/latency/error metrics and SNS-linked alarms.
- Add first/second-stage dashboard settings, compatible-tag filtering, real readiness checks and
  post-deployment Cognito/API outputs. Build an Apple-free hash-locked Linux asset; provide local
  password-login and explicit worker-image build/publish helpers with a restricted Docker context.
- Document publication and remaining prerequisites in OPERATOR_CLOUD.md. Existing tags cannot publish
  the new assembly; bootstrap, an actual worker image and reviewed measurements remain absent.
  No bootstrap, worker publishing, cloud deployment or successful paid inference is claimed.
- Validation: all 99 backend tests pass with real local DynamoDB, including concurrent replay;
  25 dashboard tests and all three CDK assertion suites pass. Full two-stack CLI synthesis runs
  without lookups; AWS ValidateTemplate accepts both templates (audio in equivalent compact JSON).
  Browser checks confirm first-stage settings save, Apple fields are hidden, incompatible tags are
  explained, and real readiness shows the missing bootstrap/image/measurements. No iOS behavior changed.
- DECISIONS.md records operator authorization and direct-call recovery; PROJECT.md describes the
  implemented publication mode and remaining release prerequisites.

## 2026-11-09 — Bedrock model selected for Polish/Russian

- Select regional Bedrock Qwen3 235B A22B Instruct 2507 for stage-one translation/explanation;
  document model ID, language rationale, IAM-based access and Stockholm Standard pricing.
- Read-only access checks pass; live evaluation is blocked by AWS project verification. Do not
  claim measured quality, schema compliance, latency or deployed provider integration.
- Update rollout, DECISIONS.md and PROJECT.md; runtime migration remains to be implemented.

## 2026-11-09 — Two-stage cloud rollout plan

- Document a private single-operator backend first: manual Cognito username/password user, protected
  API, direct model calls without SQS, authenticated alignment and monitoring. Move Apple identity,
  purchases, customer isolation and subscription accounting to stage two.
- Record the 30-second HTTP API deadline, minimal idempotency recovery, retained alignment image/
  measurement gates and required new assembly/dashboard mode. No deployment or runtime change.
- Inspect the live eu-north-1 Bedrock catalogue/profiles and document regional candidates, access
  caveats and a six-language evaluation. No inference or provider migration performed.
- DECISIONS.md records the new rollout boundary; PROJECT.md reflects its planned status. Link the
  superseded paid-backend plan and current dashboard runbook to the new plan.

## 2026-11-09 — Cloud dashboard release selection and setup errors

- Replace hidden release-tag autocomplete suggestions with an explicit dropdown and a visible count of fetched tags. Preserve the selected release during status polling.
- Validation: JavaScript syntax and diff checks pass; live dashboard shows the fetched tag and retains its selection during polling.
- Preparation with account/profile-only settings now reports missing deployment parameters and the settings section instead of KeyError. A regression test confirms validation stops before GitHub/AWS work; all 21 control-panel tests pass.
- No architectural decision or project overview changed.

## 2026-11-02 — Restore ARM XCTest execution after Intel discovery timeouts

- Restore matching macos-26 arm64 producer/consumer runners. In main CI 41528072926 the Intel simulator reached ready state, but both unit-discovery attempts exceeded 240 seconds; PR #77 UI discovery also timed out before its producer job was cancelled. More memory did not establish a working Intel path.
- Preserve all event/path-selected coverage, eight UI groups, 25-minute execution budgets, artifact integrity and the full successful-main tag gate. No actual test is retried or skipped to bypass the failure.
- Validation: workflow lint and diff checks pass; earlier full local arm64 execution passed all 273 unit tests. Hosted ARM CI 41532537900 passed backend contracts, all 273 unit tests, device Release and the strict aggregate; UI was intentionally not selected for the CI-only diff. DECISIONS.md supersedes the Intel capacity trial, PROJECT.md and the CI runbook reflect restored architecture. No deployment or manual tag.

## 2026-11-02 — Preserve main CI for verified tags

- Give each non-PR CI revision an event/SHA-scoped concurrency group; only updated PR checks cancel their predecessors. A new main merge can no longer cancel the previous commit's in-progress or pending release-verification CI.
- Diagnosis: the main push for 8daf14b was cancelled, followed by a skipped tag workflow; the newer 3b28773 CI was still running. Tag creation correctly requires full successful push CI, has explicit contents:write, and no repository tag rulesets were reported. Preserve the success gate and immutable/idempotent tag script; do not manually create tags.
- Validation: workflow lint and diff checks pass. DECISIONS.md records release concurrency; PROJECT.md and CI/operator runbooks describe the per-commit verification workflow. Live tag creation remains pending successful main CI.

## 2026-11-02 — UI tests only for iOS-changing PRs

- Select UI discovery/execution only for PRs into main whose merge-base diff changes App code/resources, UI scenarios, project/dependency inputs or the iOS bootstrap. Documentation, backend, agent setup, CI tooling and unit-only PRs keep unit/backend/Release checks without scheduling UI groups; this includes the Toolkit PR.
- Resolve scope from full Git history with both sides of renames. Invalid/missing history blocks CI instead of producing a false successful UI omission. Preserve the strict aggregate and verified-main tag gate.
- Validation: 23 CI-helper/scope tests and workflow lint pass, including real Git merge-base and rename cases. DECISIONS.md and PROJECT.md record the changed coverage policy; CI/operator runbooks are updated. No deployment or manual tag.

## 2026-11-02 — AWS Agent Toolkit setup

- Add AWS new-experience guidance for Codex, Claude Code, Cursor and Gemini CLI while preserving existing project instructions. The selected project Region is `eu-north-1`; local toolkit connections use the `default` CLI profile and the toolkit service in `us-east-1`.
- Point Claude/Gemini/Cursor to the existing AGENTS.md contribution rules; keep AWS-specific blocks consistent. Ignore the local `typescript` terminal recording without publishing or deleting it.
- This configures development tools only; no application resources are deployed. No architectural/product decision or project overview changed; DECISIONS.md and PROJECT.md are unchanged.

## 2026-11-02 — Hosted XCTest capacity and timing fixes

- Split all 59 PR-only UI methods into eight 7–8-case groups instead of four 14–15-case groups, with a 25-minute per-job budget for boot, Xcode launch, tests and diagnostics. The previous hosted ui-3 run was cancelled while its last scenario was still executing; no case is omitted or retried automatically.
- Use matching standard macos-26-intel producer/consumer runners with 14 GB RAM for XCTest, retaining an independent device Release build. This provides resource headroom for the observed first-app launch timeout; hosted validation remains necessary and no claim of a proven memory-exhaustion cause is made.
- Extend the screen-awake audio fixture from two to sixty seconds so natural completion cannot race intermediate pause/interruption assertions; preserve explicit near-end completion and close checks with bounded state waits. Wait for the actual chapter row before selecting it in both book and legacy reader regressions.
- Validation: 17 CI-helper regression tests and workflow lint pass; the screen-awake integration and both book/legacy chapter-progress UI scenarios pass locally. Clean x86_64 XCTest build-for-testing succeeds; hosted execution on the new runner remains pending.
- DECISIONS.md records the capacity/timing contract; PROJECT.md and CI/operator runbooks reflect eight PR-only UI groups. Main still requires backend, all unit tests and Release without UI discovery/execution. No deployment or manual tag.

## 2026-11-02 — Document-picker UI coverage across tabs

- Fix the remaining hosted ui-3 failure: the file dialog opened in Recents, which does not expose the Browse-only internal container expected by the test. Identify the document navigation bar by its Cancel/More actions and explicitly exercise both Recents and Browse while opening/cancelling media and subtitle selection.
- Validation: the targeted iOS regression passes locally with explicit Recents/Browse navigation and both open/cancel/return paths.
- Preserve both picker checks and all event-selected CI coverage. The PR-only UI policy and main unit/backend/Release tagging gate remain unchanged; no project overview change or deployment is involved. DECISIONS.md records the test-selection contract.

## 2026-11-02 — UI coverage on PRs into main only

- Run all UI methods only for pull requests targeting main. Post-merge main CI, manual runs and reusable publishing runs discover/run all unit tests without launching UI discovery or scheduling UI shards.
- Keep backend contracts and device Release compilation required for successful main CI and automatic verified tags. The aggregate requires every event-selected shard to pass; failures/cancellations cannot become successful skips.
- Validation: 17 CI-helper regression tests and workflow lint pass; real local XCTest unit-only discovery produces exactly one shard containing all 273 unit tests, without UI discovery.
- Add explicit unit-only planning/discovery coverage and update IOS_CI/CLOUD_CONTROL runbooks. DECISIONS.md records this release policy; PROJECT.md reflects the revised supported workflow. No deployment or manual tag accompanies this change.

## 2026-11-02 — Reliable XCTest discovery bootstrap

- Fix the failed build-once CI discovery: Xcode returned success after the UI runner lost testmanagerd, leaving only unit methods plus a UI-bundle placeholder. Keep rejecting this partial coverage.
- Prewarm isolated fresh simulators, enumerate unit/UI bundles separately, and allow one bounded retry only for discovery bootstrap loss/timeout. Actual test methods still execute once; unknown discovery errors remain fatal. User-selected simulators are never deleted.
- Separate compile/discovery/archive workflow steps and retain both discovery manifests and xcresults. Invalidate stale plans on failed discovery; require matching revision/toolchain before packaging.
- Give hosted first-boot system migration a separate 600-second readiness budget: observed 180-second failures were still inside CoreLocation migration. Do not restart migration on a new device after a readiness timeout; retain retries only for XCTest discovery after readiness.
- Make the back/reopen progress scenario seek with the exact +10-second transport action. Hosted XCTest dragged the slider to 11.182 seconds and correctly restored that position, so the hard-coded 0:10 slider expectation was flaky; preserve exact resume/reset assertions for both readers.
- Use one stable file-import presenter for legacy media/subtitle selection and exercise opening/cancelling both choices in the same form. Hosted failure snapshots showed the form still visible without a picker. Wait for dictionary row disappearance and the empty section after deletion; the recording showed successful deletion before the stale immediate existence assertion failed.
- Check the complete compiled test-target catalogue before target-specific filtering, so adding a new target cannot silently omit its tests from CI.
- DECISIONS.md records the bootstrap contract; the existing PROJECT.md CI workflow/boundaries remain unchanged.

## 2026-11-01 — Exhaustive iOS CI shards

- Replace the monolithic timed-out iOS job with one portable test build, one unit shard, four UI shards on separate runners, and an independent device Release build. Keep the required `Build and test` aggregate and require every job for successful main tagging.
- Discover compiled XCTest identifiers, assign every method exactly once, bind the artifact to commit/Xcode/architecture, preserve file permissions with tar, and reject empty/incomplete result counts. Bound individual test duration and save per-shard diagnostics without automatic retries or omitted tests.
- Update UI scenarios for the longer settings form, Book actions/New words and library completion counts, preserving cancellation and completion coverage after removal of older reader controls.
- Record CI/artifact/tagging decisions in DECISIONS.md and the supported operator workflow in PROJECT.md. See docs/IOS_CI.md for reproduction and diagnostics; no deployment or manual release tag is performed.

## 2026-11-01 — Stockholm cloud deployment region

- Switch cloud foundation/billing/translation and alignment assemblies, local dashboard, regional endpoint/secret validation and setup examples to `eu-north-1` (Stockholm), matching the operator's AWS profile. Reject the previous Frankfurt target and cross-region secret/API inputs before deployment.
- Update alignment benchmark/cost instructions for Stockholm; measured quality, runtime and regional pricing approval remain pending. No resources are deployed or moved by changing this target.
- Read-only AWS template validation confirms `AWS::Budgets::Budget` is unsupported in Stockholm. Omit that resource from regional alignment templates and require separately configured account-level budget alerts in the launch runbook; admission caps/quotas/operational alarms remain intact.
- Validation: 20 control-panel tests, CDK type/dev/prod/alignment assertions, full prod CLI synthesis, three live AWS ValidateTemplate checks, and live dashboard reads in Stockholm pass. All prod stacks report NOT_DEPLOYED; no bootstrap, deployment or paid API request was run.
- DECISIONS.md records the superseding region choice; PROJECT.md reflects the operator workflow. Local profile/dashboard configuration is updated separately and remains outside Git.

## 2026-11-01 — Local AWS production control panel

- Add a loopback Russian-language dashboard for real prod stack/release/CloudWatch status, CI tags, reviewed deployment plans, manual deploy/rollback and local history. AWS profiles stay on the computer; startup does not deploy infrastructure.
- Tag successful main push CI runs as immutable annotated `backend-<CI run number>-<short SHA>` releases through a separate post-CI workflow. Failed/PR/publishing runs cannot tag; no automatic deployment follows.
- Build exact tagged source into a single-use assembly; enforce account/region, successful main CI, baseline/file/config freshness, serialized operations and explicit target confirmation. Rollback deploys an old code tag with reviewed current configuration, without restoring data.
- Add real production smoke/authenticated/opt-in inference suites. Missing tokens are skipped coverage; UUIDs persist before submission and lost responses recover without automatic retries. No live AWS deployment, prod probe or paid call was performed during implementation.
- Validation: 20 isolated control-panel tests, JavaScript/Python/shell checks and browser QA pass. After merging current main, 272 iOS unit tests and two selection/audio UI scenarios pass. No AWS deployment or paid probes were run.
- DECISIONS.md records local control/deployment/tag choices; PROJECT.md adds the operator workflow. Setup and acceptance limits are in docs/CLOUD_CONTROL.md.

## 2026-11-01 — Complete undeployed paid-cloud workflows

- Add durable context/word translation admission, atomic monthly allowance and global/frequency/concurrency limits, stream/SQS dispatch, one-attempt provider submission, failure/unknown-outcome settlement and independent content cleanup. Effective policy IDs bind model, prompts, schemas and limits; unapproved products/admissions remain disabled.
- Add iOS Apple/Cognito login with PKCE, device-only session refresh/sign-out, StoreKit purchase/restore/unfinished recovery and subscription settings; persist request keys before submission and recover by owner/key after relaunch. Keep personal API key/model/prompts as a separate mode, with no fallback after subscription errors. Local reading and saved dictionary remain independent.
- Add verified Apple identity revocation/deletion events, durable session floors and fresh-login recovery. Cloud account deletion supports native Apple revocation and an explicit manual fallback when Apple is unavailable; deletion does not cancel subscriptions.
- Add scoped account-only `/v2/alignments`, separate job allowance, transactional start/settlement, deletion-aware cleanup and a pinned-image/six-language benchmark gate. Preserve existing media/version/worker/global limits. Fix the shared cancellation transaction's unused placeholder, rejected by real DynamoDB for started jobs.
- Add isolated AWS/cryptographic/client/UI tests, DynamoDB Local concurrency coverage in CI, public iOS configuration generation and the no-deployment operations/TestFlight/production acceptance runbook. Actual Apple/AWS acceptance, publishing, operating-policy approval and real alignment benchmarks remain unexecuted release gates.
- Validation: 86 backend tests with DynamoDB Local (including concurrent admission), 26 existing aligner tests, 269 iOS unit tests, four targeted UI flows and an unsigned iOS device Release build pass. Dev/prod CDK assertions and full CLI synthesis, the hash-locked Linux asset build, packaged-source comparison and public configuration generation pass. Real Apple/AWS/provider acceptance remains external.
- DECISIONS.md records identity, allowance, uncertain outcomes, caching, retention and independent paid alignment boundaries. PROJECT.md reflects the configuration-gated workflow; no deployment or endpoint is added to a normal build.


## 2026-11-01 — Paid cloud account and subscription foundation (undeployed)

- Add independent dev/prod Cognito + Sign in with Apple and billing infrastructure, account-issued StoreKit tokens, subscription sync/status and account tombstones. Keep personal-key translation as a separate existing mode.
- Verify Apple signatures through the official SDK, reconcile live subscription state, bind purchase chains atomically to one account, and handle expiry, grace and revocation. Persist verified notification metadata before acknowledgment, with stream retries, dead letters and scheduled reconciliation.
- Add backend and CDK acceptance tests, CI installation, a hash-locked Linux Lambda build and an operator runbook. No deployment, iOS subscription UI, inference or approved tariff/quota is included; compute entitlements remain disabled.
- Validation: 44 backend tests, 26 local-aligner regression tests, dev/prod CDK assertions, hash-locked Linux x86_64 asset build and development CLI synthesis pass. Real Apple sandbox and AWS runtime acceptance remain outstanding.
- DECISIONS.md records the adopted server boundaries and development freshness settings. PROJECT.md adds the undeployed foundation to the repository map; shipped local/BYOK workflows remain unchanged.


## 2026-11-01 — Selection across book pages

- Add a chapter-wide selection overlay to book pages. Long press a word, then drag either handle to the left/right edge and hold briefly to continue selecting on adjacent pages, in either direction.
- Preserve one source-character range across transitions, highlight its visible portion, and offer translation, dictionary saving and copying from a compact selection toolbar. Dictionary context and audio resolve against the entire original chapter, including every selected cue.
- Selection pauses audio and suspends following; following again or leaving the reader clears selection. Vertical layout keeps its native selection. Handle adjustments are available to VoiceOver.
- DECISIONS.md records global selection ownership and edge transitions; PROJECT.md includes the cross-page selection workflow.

## 2026-10-31 — Compact reader controls

- Add a saved Text layout choice in ⋯: Book pages or Vertical scrolling. Both readers preserve the current document offset when switching; bottom Follow remains available in either layout.

- Remove the Full text / Track transcript picker and select synchronized track text automatically when available, falling back to full text otherwise.
- Remove the reading-vocabulary disclosure from the reader. Move New words highlighting into the ⋯ resource menu with a shared saved preference.
- Remove the reading percentage from the player and reduce player padding, spacing, page-navigation height and bottom text inset to give more room to the book.
- DECISIONS.md records automatic text selection and the saved highlighting preference; PROJECT.md reflects the simplified reading controls.

## 2026-10-31 — Stable page turns and whole audio phrases

- Replace the rebuilding SwiftUI page window with a native scrolling page controller that retains neighboring pages and defers content refreshes until transitions settle. Manual gestures, cancelled swipes and audio-driven page changes share the same controller lifecycle.
- Keep timed subtitle cues whole on a page so audio always selects the page containing the entire phrase. Untimed text uses sentence boundaries. A phrase larger than the viewport occupies one page with vertical overflow instead of being split or clipped.
- Return Follow audio to the bottom reader controls, with stable footer geometry and a compact horizontal arrangement in landscape. Update the pagination decision and supported reading workflow.

## 2026-10-31 — Model choice and configurable reasoning

Settings adds GPT-6.1 Terra and GPT-6.1 Sol, and uses full names for GPT-5 mini, GPT-5 nano and GPT-6 Luna. A reasoning-effort picker offers only levels supported by the selected model. The setting applies to contextual translations, word explanations, listening distractors and API-key checks. Explanation caches separate reasoning settings, and portable library backups include the optional preference while accepting older backups. Requests with reasoning get larger bounded output budgets and timeouts. Architectural decisions are recorded in DECISIONS; project purpose and workflow boundaries are unchanged.
## 2026-10-31 — Dictionary-grounded listening answers

Listening uses the saved dictionary translation verbatim as its correct answer and only samples entries with a translation and audio. The model generates only distractors, guided by the saved answer. The prompt analyzes the entire phrase, picks its two hardest independent meaning-bearing elements, and combines two incorrect meanings for each into four 2×2 variants; single-word/indivisible expressions use four single-element variants. Decisions and the project workflow were updated; levels and progress tracking remain unchanged.


## 2026-10-30 — Standalone listening practice

Practice now offers up to ten random dictionary phrases with available selected-fragment audio in the active source language, regardless of level or cooldown. Cards show only playback and five target-language translations, with immediate correct-answer feedback. Requests contain only the saved phrase and source/target languages; the existing configured cloud provider generates one correct answer and four semantic distractors. Selected-fragment playback retains automatic 0.5-second padding and manual overrides. Sessions are memory-only and never change levels, cooldowns, regular checkpoints or activity history. Decisions and project workflow are updated below in their respective documents.

## 2026-10-30 — Book-style reader pagination

- Replace the unwrapped horizontal transcript with horizontally swiped book pages in both readers. Text wraps within each page; timed subtitle line breaks become spaces so cue boundaries no longer fragment prose. Untimed books retain their paragraphs.
- Recalculate page boundaries for the available viewport and font size, preserving the reading position. Audio following selects the page containing the current cue; manual page turns suspend following. Page-local selections map back to the original chapter for contextual translation and phrase audio.
- DECISIONS.md records pagination and offset preservation; PROJECT.md reflects the paginated reading workflow.

## 2026-10-30 — Paid cloud backend implementation plan

- Add [the paid cloud backend plan](../docs/PAID_CLOUD_BACKEND_PLAN.md) covering account identity, Apple subscription verification, server-operated translations, durable request/usage accounting and later integration with the existing alignment backend.
- Record proposed API/data boundaries, rollout order, failure/recovery cases and unresolved tariff, quota, BYOK and retention choices. Link the plan from the alignment architecture and future-work backlog.
- Documentation only: no implementation, deployment, subscription configuration or tariff approval. DECISIONS.md indexes the proposal without replacing current decisions. No adopted architectural/product decision, shipped workflow or project overview changed; PROJECT.md is unchanged.


## 2026-10-30 — Horizontal transcript scrolling

- Timed transcript lines in the playback reader remain on one line and can be scrolled horizontally; playback follow keeps the active cue's beginning visible. Full-text reading keeps its existing wrapping.
- No architectural/product decision or project-overview change was required.

## 2026-10-29 — Responsive audio during selection translation

- Move synchronous audio-session setup and teardown off the UI executor so tapping Play in a selection's dictionary/translation popup cannot block translation rendering and other interface actions while the media server responds. Playback starts only after session activation; pause, close and source replacement invalidate pending starts and errors. Rate changes and seek completions cannot bypass activation.
- Enqueue player time, end and seek callbacks on the UI executor before reading or changing playback state, retaining stale-event checks and safe chapter transitions. Repeated play requests coalesce while activation is pending; explicit Play still resumes after a system interruption.
- Add a delayed translation UI fixture and cover selecting text, adding to the dictionary, playing audio before translation completes, saving the result, closing the popup and resuming the reader. Unit coverage holds audio activation open and verifies responsive pause/close, stale-result rejection, failure/retry and seek/rate gating.
- Verification: all 241 unit tests and the selection translation/audio and natural chapter-transition UI scenarios pass on the iOS 26.5 iPhone 17 Pro simulator after integrating the current Now Playing controls. Audio-boundary editing UI also passed before integration. The original physical-device stall has not been measured or reproduced with a device stack trace.
- DECISIONS.md records audio-session execution and callback handling. No project purpose, supported workflow or major boundary changed, so PROJECT.md is unchanged.

## 2026-10-29 — System audio controls and easier reading/practice

- Publish book/chapter and phrase playback to iOS Now Playing for the Lock Screen, Control Center and supported Dynamic Island media surfaces. System play/pause, ten-second skips and scrubbing control the current player; chapter commands use the book coordinator and phrase timelines stay relative to their clip. Only one app player owns the session. Interruptions and disconnected headphones pause playback.
- Tap the practice card to reveal the answer and tap its translation to hide it again. Show a hand/tap hint before reveal and explicit left=Right, right=Wrong swipe hints afterward; answer buttons and undo remain available.
- Use compact landscape playback panels in both readers, reduce the book mode selector spacing and hide secondary vocabulary/tutorial chrome in compact height. Add a persistent Aa text-size menu in both readers, retaining Dynamic Type, selection and audio following.
- Verification: all 237 unit tests and 16 targeted UI scenarios pass across simulator runs on iOS 26.5 / iPhone 17 Pro, including system metadata, clip-relative remote seeking, playback ownership, interruptions, card tap/swipe/undo, both landscape readers, persistent font size and Russian accessibility text. Dynamic Island presentation and third-party media widgets still need a physical-device check.
- DECISIONS.md records the playback ownership and reader preference policies. No project purpose, supported workflow or major boundary changed, so PROJECT.md is unchanged.

## 2026-10-28 — Audit repeated work across interactive screens

- Dictionary translation/meaning/note editing, selection translation, practice audio and boundary sliders no longer read/parse transcripts or resolve aligned audio inside view rendering. Resolve immutable source snapshots on a worker and reuse results until actual audio inputs change, including manual bounds, resource replacement or new timing sidecars. Boundary drags also skip repeated audio-session teardown once the preview is closed. Playback positions and unrelated edits do not invalidate them; cancelled loads cannot install stale controls.
- Build legacy reader documents once per chapter and move both book-reader text/subtitle loads off the UI executor. Cache prepared word-explanation rows across disclosure changes. Isolate library search from dictionary-wide phrase grouping.
- Bound saved-selection regex searches to the original cue and enough subsequent words for cross-cue phrases, retaining whitespace, repeated-phrase and legacy-padding behavior.
- Verification: all 235 unit tests and eight targeted UI scenarios pass on the iOS 26.5 iPhone 17 Pro simulator. A 30,000-cue chapter resolves 100 saved selections in about 10 ms in the synthetic benchmark. Physical-device hang durations have not been measured.
- DECISIONS.md records the execution and invalidation policy. No project purpose, supported workflow or major boundary changed, so PROJECT.md is unchanged.

## 2026-10-28 — Responsive practice translation editing

- Give the practice translation editor its own draft and presentation state. Opening it and typing no longer invalidate the entire practice card, which synchronously resolves phrase audio and loads/decodes source transcripts. Skip audio teardown when no audio is open.
- Preserve Save/Cancel behavior in preview and active rounds; display save failures inside the editor and retain the draft for retry. The editor can expand to a large sheet above the keyboard.
- Verification: 32 learning unit tests and two UI scenarios pass on the iOS 26.5 iPhone 17 Pro simulator, including typing, cancelling, reopening, saving and continuing a round on a card with audio. Physical-device hang durations have not been measured.
- No architectural/product decision or project overview changed.

## 2026-10-28 — Cached activity statistics with manual refresh

- Stop the Activity screen’s 15-second polling and foreground-triggered database reloads. Reuse a persistent derived snapshot across launches and prepared in-memory reports across navigation. With no usable cache, build the initial snapshot once. A long pull down from the top explicitly refreshes the statistics; a timestamp and gesture hint explain when the displayed snapshot was captured.
- Move language collection, database reads, decoding, aggregation, chart buckets, level counts, recent-phrase selection, calendar days and streak preparation off the UI executor. The screen renders bounded ready-to-display values without scanning managed dictionary entries or the activity history on each redraw.
- Preserve the displayed results during refresh and after refresh failures. Coalesce concurrent loads, invalidate prepared reports after a successful explicit refresh and fall back to rebuilding an unavailable/corrupt cache. Canonicalize each source language once during word deduplication instead of once per word.
- Verification: seven cache tests and twelve existing activity-history tests pass; dashboard UI coverage verifies frozen results after practice and updates after a long pull. Other day/week/month, language, empty-state and accessibility scenarios pass, as does the Russian iPad dashboard. A 30,000-event fixture exercises 100 prepared-cache reads without re-aggregation.
- DECISIONS.md records the derived-cache and manual-refresh policy; PROJECT.md describes the supported refresh gesture.

## 2026-10-28 — Center the library Continue action

- Move the Continue button below the featured book’s cover and metadata so it spans the full row, with its label and saved-position caption centered. This removes the offset caused by placing the button inside the right-hand metadata column. An explicit icon/text group also avoids the inherited List label layout shifting the caption.
- No architectural/product decision or project overview changed.

## 2026-10-28 — User activity dashboard

- Added a dark native Activity tab with day/week/month navigation, language selection, new reading words, distinct phrases advanced, phrases reaching level 4, time with books, interactive word charts, a monthly activity calendar, a current streak and recent phrase transitions. iPad uses a two-column layout; Russian/English and accessibility text sizes are supported.
- Word counts reuse earliest recorded reading-form dates, deduplicated by canonical source language. Phrase history starts with this update and records practice, preview and manual level changes atomically; cancelled answers do not count. Each phrase appears once at its highest attained level, alongside the number of promotion events.
- Time records wall time with an open foreground reader or actual background audio, counting simultaneous reading/listening once and excluding suspended intervals. No past time or level history is inferred.
- Independent local activity records survive deleting books/phrases and travel in optional library-backup history. Repeated restores merge stable identities, growing session time and undo tombstones. Old backups remain readable; dictionary-only exports retain their existing scope.
- Verification: 221 unit tests and five Activity UI scenarios passed on iPhone; existing tab-navigation regression passed. Twelve activity unit tests and the Russian day/week/month dashboard UI scenario passed on iPad, including screenshots.
- DECISIONS.md records counting, retention, timing and backup rules; PROJECT.md includes the new supported workflow.

## 2026-10-28 — Book library redesign and local covers

- Replaced library rows with image-led dark layouts, blue primary actions and filters, green reading-progress bars, title search and recent/title sorting. Library, Dictionary and Practice remain available.
- Opening a book now presents its overview, word statistics and ordered chapters/virtual parts. Continue uses the existing saved reader position and explicit-Play recency policy. Chapter rows display completed/in-progress/not-started states, local saved time and inherited book artwork; selecting one resumes its own saved position without marking it read. The in-reader chapter chooser keeps its existing restart behavior.
- Added new/studied unique-word counts, saved-phrase counts and distinct read/unread unique forms from completed text. Phrase bars show the book’s share of saved phrases in the same language; no arbitrary learning target or likes were introduced.
- Import offers six bundled offline covers (about 1.24 MiB combined), custom image upload and automatic case-insensitive `cover` image detection in raw and strict ZIP packages. Covers are validated, bounded to 16 MiB input, downsampled to 1,200 pixels and staged with book resources. Existing records use the supplied books-on-table placeholder.
- Defaulted cover metadata preserves existing SwiftData stores; optional built-in-cover metadata round-trips through library-state backups. Custom cover image bytes remain book assets and are not embedded in state backups.
- Added import/image-boundary and chapter-presentation unit tests, navigation/import/accessibility UI coverage, and Russian/English strings. Updated DECISIONS and PROJECT for the new entry workflow and cover policy.


## 2026-10-27 — Russian and English interface languages

- Use Russian as the default interface language and add an immediate Russian/English switch in Settings. Localize navigation, import, reading, dictionary, practice, backup and configuration screens without changing book text or the fixed Russian translation target.
- Center Quick start text in Dictionary and Practice at both interface languages and large text sizes.
- Order listening-screen toolbar actions as Complete, optional source language, then the rightmost ⋮ menu. Full audio replacement remains in ⋮; move the separate phrase-audio timing update there too, removing its standalone toolbar button.
- Show Translate in Context, Add to Dictionary and Copy as matching icon-and-text actions in the text-selection menu, without grouped dividers. Copy keeps the exact highlighted text.
- Choose Continue Reading from the unfinished book whose Play button was pressed most recently, even when it has no saved progress yet. Existing libraries use their saved-progress order until the first Play tap.
- Show each chapter's audio duration in the chapter picker, including virtual parts of older single-file books.
- Show a horizontal progress bar and numeric percentage for each book in Library and its Continue Reading card, replacing the text progress label.
- Preserve the chosen interface language on this device and in new library-state backups. Older backups without the setting keep the device's current choice.
- DECISIONS.md records the interface-language boundary; PROJECT.md describes the updated workflow.


## 2026-10-27 — Book-based language filter with flags

- Show country flags beside source languages in Dictionary and Practice. Offer only languages present in the library's books; a single-language library shows a fixed labelled flag instead of a picker. When the library is empty, retain access to dictionary entries by their saved language.
- Automatically select an available language when books are added or removed. No new architecture or project boundary changed; DECISIONS.md records the selector's book-based availability rule and PROJECT.md reflects the workflow.
- Verification: targeted language-group unit test and Dictionary/Practice UI checks on iPhone Simulator pass; `git diff --check` passes.


## 2026-10-27 — Six source languages and isolated learning groups

- Support English, French, Spanish, German, Italian and Polish for new books with Russian translations. Import uses one registry independent of Apple pair availability, confirms a separately remembered language, honors supported package metadata and rejects unsupported new packages explicitly.
- Add a shared persisted Dictionary/Practice language dropdown. Lists, level/readiness totals, quick starts, previews, retries, learnt reviews and results stay within the entry's own source language; historical groups remain available. An open round keeps its original language.
- Keep independent unfinished rounds per language with conservative legacy migration and recovery messages. Library backups round-trip all valid checkpoints and typed language preferences, preserve orphan-entry and regional metadata, retain unrelated local rounds, and reject cross-language book matches.
- Group supported regional reading-history tags without rewriting old exports or changing tokenizer/timing versions. Retain same-language knowledge sharing and cross-language isolation. Add Italian function-word handling, neutral mandatory prompt text (v5), source hints for selection tokenization, and explicit rollback for book language changes.
- Align backend/OpenAPI/local tools on the six lowercase source codes. Pin language through idempotency, worker input and new result manifests; reject output-language mismatches and English-only local models for other languages. Quotas, authorization and deployment gate are unchanged.
- Verification: 204 Swift unit tests pass; the new dropdown synchronization/empty-group UI check passes on iPhone 17 Pro Max and iPad Pro 13-inch (M5). Unsigned iOS Release build passes. Backend 15 tests, local aligner 26 tests, worker 3 tests and TypeScript/CDK assertions pass. The full existing UI suite was interrupted during development; only the focused new UI checks are claimed here.
- Real-audio quality benchmarks were not run for any of the six release-matrix languages: no matching fixtures/model weights were present. `docs/ALIGNMENT_BENCHMARKS.md` records provenance, measurement and listening requirements; no deployment or merge occurred.
- DECISIONS.md records language normalization, checkpoint/backup compatibility and alignment contracts; PROJECT.md and affected workflow docs describe the expanded supported workflow. Project purpose and local/cloud boundaries are unchanged.


## 2026-10-27 — Multilingual source implementation plan (documentation only)

- Add `docs/MULTILINGUAL_SOURCE_IMPLEMENTATION_PLAN.md` for six book source languages with Russian translations, shared Dictionary/Practice language filtering, isolated counts and training progress, backup compatibility and local/cloud alignment scope.
- This records the approved implementation scope, not shipped behavior. No implemented architectural decision or current supported workflow changes in this documentation step; DECISIONS.md and PROJECT.md will be updated with the implementation.

## 2026-10-26 — Progressive book import and first-use onboarding

- Add a unified book wizard for text, audio, audio ZIP with optional TXT and complete synchronized packages. Text-only books can be read; audio-only books can be played; unsynchronized books open full text directly.
- Add a vertical book resource menu in library rows and both readers. Missing text/audio can be attached to the same book; replacements preview their consequences. Journaled resource generations, explicit rollback snapshots and startup recovery protect existing files and dictionary data. Compatible synchronization packages verify current text and exact audio bytes.
- Keep independent full-text reading positions. Preserve card text, translations, learning levels and historical studied forms on resource replacement while clearing unsafe old audio links.
- Keep partial books compatible with library-state backups: audio-only identities use recording hashes, and optional reading-anchor/language-lock fields preserve text-only progress without changing older JSON decoding.
- Add contextual first-use tips, a help guide, a tutorial toggle/reset, and an optional original locally narrated example. Existing audio/video with SRT/VTT import remains available.
- Verification: 196 unit tests, iPhone onboarding/import UI checks, iPad wizard/text-only reader checks and unsigned iOS Release build pass. Tutorial dismissal is also verified at the largest accessibility text size.
- DECISIONS.md records resource identity, recovery and tutorial policies; PROJECT.md and README describe the expanded workflow. Project purpose and local/cloud boundaries are unchanged.

## 2026-10-25 — Onboarding implementation plan (documentation only)

- Add `docs/ONBOARDING_IMPLEMENTATION_PLAN.md` with the proposed import wizard, partial-book states, safe resource updates, contextual onboarding, implementation sequence and acceptance checks.
- This is a future implementation plan, not a shipped feature. No architectural/product decision or project overview changed; DECISIONS.md and PROJECT.md remain unchanged. Implementation PRs must record the decisions and supported workflows they actually introduce.

## 2026-10-26 — Portable library state backup

- Move the dictionary transfer toolbar menu to Library as Backup Library / Import Library. Keep older dictionary JSON restore, merge and translation-only imports accessible from Library.
- Export a versioned library JSON backup containing dictionary details and learning levels, studied reading vocabulary, book/chapter/part completion and playback positions, an unfinished training round, settings, both prompts and the bounded detailed-word explanation cache. Book text, audio, subtitles and alignments are excluded; the device-only Keychain API credential and rebuildable indexes are not exported.
- On a new phone, import the same book packages first, then import the library backup. Match by normalized source text plus ordered track IDs/durations, independently of titles and local UUIDs. Restore saved states and reconnect dictionary phrase-audio references to the new local book IDs without moving book files.
- Preview missing, ambiguous or incompatible books and conflicting dictionary identities before restoring. Block application until these are resolved; recheck matches at Apply time. Existing unrelated books, entries and studied words are retained. Model changes save atomically and a failed save restores the previous cache and progress.
- DECISIONS.md records the format and matching policy; PROJECT.md and the backup guide describe the new cross-device workflow. Project purpose and major boundaries are unchanged.

## 2026-10-26 — Preserve chapter progress when leaving the reader

- Ignore progress callbacks after playback closes so Back and reopening resume the current chapter instead of saving the teardown position or stale track snapshots. Apply the same live-player guard to the single-file reader.
- Stop the audiobook position observer when its sleep is cancelled; do not refresh from a closed player. Explicit chapter selection continues to start at zero.
- Add regressions for closed snapshots, cancelled observation, and Back/reopen in both readers, followed by explicit chapter selection. This restores the existing progress contract; no architectural/product decision or supported workflow changed, so DECISIONS.md and PROJECT.md need no update.

## 2026-10-25 — Editable word explanation prompt

- Settings now offers a separate Word explanation prompt editor with save, validation and reset to the default. It applies to detailed explanations opened by tapping a word in Meaning in context.
- Default examples are complete sentences (aiming for 8–20 words) in independent situations, with full translations. They must not quote, paraphrase or reuse the source situation or its characters and events.
- Cache keys include the effective word prompt and its version so changing the prompt avoids previous-prompt results on new requests. Structured output and input safety rules remain mandatory.
- DECISIONS.md records the prompt customization policy. Project purpose, supported workflow and major boundaries are unchanged; PROJECT.md needs no update.

## 2026-10-25 — Dedicated practice settings

- Move phrase cooldown intervals out of general Settings into a dedicated Practice settings screen opened from the Practice tab. General Settings retains contextual translation, API configuration, prompt and diagnostics.
- Preserve saved cooldown values, validation and explicit Save cooldowns behavior; update the round-setup guidance to point to Practice settings.
- Update DECISIONS.md and PROJECT.md for the new settings entry point. Project purpose and major boundaries are unchanged.

## 2026-10-25 — Practice preview text and audio actions

- Replace the practice card’s phrase-actions menu with a larger icon-only translation edit action at the right of the translation, and a vertically centered copy action at the right of the revealed original. Remove translation copying and context copying from practice cards.
- Place playback below the original in a dedicated audio panel. Replace the full-width word/phrase segmented control with a compact fragment menu and simplify the playback-speed control. A visible Edit audio action opens the existing validated boundary editor without a long press. Dictionary audio controls remain unchanged.
- Add UI coverage for text-action alignment, answer hiding, copying, fragment switching and explicit editing of independent word/phrase ranges. DECISIONS.md records the updated practice-card interaction. Project purpose, supported workflows and major boundaries are unchanged; PROJECT.md requires no update.


## 2026-10-25 — Native Glass interface and editorial reading

- Introduce permanent Library, Dictionary and Practice tabs, a featured in-progress book, explicit empty-library import actions and a dedicated practice home with quick start and saved-round access.
- Unify primary and secondary actions, grouped form surfaces and chapter states. Use system Liquid Glass controls and floating playback panels on iOS 26, retaining native iOS 18 fallbacks.
- Give both readers serif typography, Dynamic Type-scaled line/paragraph spacing and a comfortable iPad text measure. Preserve transcript text, UTF-16 selection ranges, paint-only word/cue highlighting and follow-audio behavior.
- Move learning copy/edit commands into a phrase menu; source copying is available only while the original is visible. At accessibility text sizes, preview actions scroll with content instead of covering the phrase.
- Move reading completion into the reading-actions menu, reading vocabulary into a disclosure, and advanced prompt/diagnostic tools into disclosures. Keep explicit confirmations, translation settings, audio-boundary precision and learning rules.
- DECISIONS.md records the visual system and navigation; PROJECT.md updates the supported navigation and reading workflow. Project purpose and major data/service boundaries are unchanged.

## 2026-10-25 — Chapter completion and audio boundary controls

- Natural audiobook track completion marks the finished chapter read through the reading-vocabulary transaction, including the final chapter. Manual selection does not mark chapters read and opens the selected chapter at the beginning with the transcript scrolled to the top.
- Automatic dictionary audio gains 0.5 seconds on either side, clamped to its media track. Stored alignment metadata stays exact; manual overrides play exactly as edited and reset restores padded automatic playback.
- Boundary editing offers two handles on one timeline with 0.1-second adjustments, a phrase-focused scale, whole-track view, preview, and existing numeric shifts in a collapsible section.
- The screen stays awake while an app player is playing; pause, completion, interruption and closing playback restore normal auto-lock when no other player is playing.
- DECISIONS.md records these policies; PROJECT.md updates the supported workflow. Project purpose and major boundaries are unchanged.

## 2026-10-25 — Remove unreachable translation and definition services

- Remove the old Apple word-by-word branch from contextual translation and the unreachable Polish Wiktionary lookup/parser/coordinator. Contextual explanation continues through the existing OpenAI service.
- Remove the SGJP resolver, its exclusive pack builder and the unused 36,861,590-byte compressed bundle resource (about 35 MiB). Reading-vocabulary indexing and contextual lemmas do not use this database; existing installed files are left untouched.
- Preserve the reachable ordinary Apple Translation actions, pending-record recovery, untranslated JSON imports and source-language changes. Preserve SwiftData/JSON word-help and cached definition models, optional lemma fields, historical diagnostics and all backup versions.
- Add legacy JSON/diagnostic compatibility and cloud-context refresh regression checks; extend persistent backup/restore coverage to optional lemma references. DECISIONS.md records the retired/retained boundaries; PROJECT.md and README reflect the current workflow. Project purpose is unchanged.

## 2026-10-25 — Training, audio modes and reading progress

- New/Learnt show their totals without a parenthesized review count; Learning/Practising retain the count without “to repeat”.
- Round results contain only the current round and its preview. Four wrong answers for the same entry in one round block promotion on its eventual correct answer; retries continue until correct. Checkpoints and Undo retain the per-entry counter. Existing wrong-answer demotion remains unchanged.
- Startup translation recovery checks installed languages before creating a session, leaving missing downloads for an explicit retry instead of presenting download UI at launch, and clears idle translation sessions. This addresses a possible source of the reported brief bottom popup; reproduction after a long pause still requires device confirmation.
- Settings can validate the entered or saved API key with a small request to the selected model, showing OK or an error.
- New timed dictionary selections retain separate selected-word and whole-sentence audio ranges. Both modes support manual boundary editing and backup/restore; existing entries are not backfilled. Without word timings, cue boundaries remain the fallback.
- Library and book reader show reading percentage weighted by completed chapters’ audio duration, including legacy parts and whole-book completion.
- DECISIONS.md records the changed behavior; PROJECT.md updates the supported workflow. Project purpose and major boundaries are unchanged.

## 2026-10-22 — Manual phrase audio boundaries

- Long-press the audio button in dictionary or learning cards to edit the start/end boundary, move it earlier/later by fractional seconds, preview, save, or reset to automatic timing.
- Persist per-entry manual ranges, prefer them during playback, preserve them during word-timing updates, and include them in dictionary backup/restore with validation and rollback.
- Record the manual-range decision in DECISIONS.md. Project purpose and major boundaries are unchanged; PROJECT.md now mentions this supported workflow.

## 2026-10-22 — Dictionary review shortcuts and round level changes

- Remove the redundant Translation available label; keep translation errors and pending states. Show ready-to-repeat counts in parentheses after each level total, add a combinable readiness filter, and offer Quick start when eligible phrases have finished cooldown. Counts refresh every 30 seconds.
- Quick start opens the usual preview for up to 10 ready phrases, using the existing lower-level-first selection and new-round checkpoint replacement behavior.
- Completion cards include round phrases and highlight their starting → current level. Starting levels survive round checkpoints and Undo; older checkpoints remain readable without invented starting levels.
- DECISIONS.md records these behaviors; PROJECT.md documents the added review workflow. Project purpose and boundaries are unchanged.

## 2026-10-19 — Follow audio reaches distant cues in one action

- Resolve transcript layout through the active cue and its destination viewport before calculating the scroll limit. Synchronize an underestimated scroll extent with measured text geometry so Follow audio reaches the highlighted passage on the first press.
- Added a 2,000-cue regression with noncontiguous layout and stale content height. Existing same-cue deduplication and manual-scroll behavior remain covered. DECISIONS.md records the geometry rule; project scope and supported workflows are unchanged, so PROJECT.md needs no update.

## 2026-10-19 — Remaining cooldown on phrase cards

- Dictionary list cards and phrase details show the remaining days/hours/minutes until repeat, or Ready to repeat when cooldown expires. Completed level-4 phrases have no countdown.
- Calculate from the persisted level-change date and current global intervals during rendering, rounding remaining minutes up. No ticking timer is used. DECISIONS.md records this display policy; project scope and workflows are unchanged, so PROJECT.md needs no update.

## 2026-10-19 — Play selected words using saved alignment timings

- Add optional word-timing sidecars to book imports and local batch publishing. Reader selections, previews, dictionary cards and learning cards use the first/last selected spoken-word boundaries; missing or zero-duration spoken-word timings fall back to clearly labeled Play context.
- Add Update phrase audio to existing books: validate local audio/text identity, attach timing files without reimporting the book, and refine unambiguous dictionary ranges while preserving source IDs, completion and playback progress. Failed saves restore prior metadata.
- Add a cache-upgrade utility and validate the final saved Lalka conversion: 39 tracks, 258,855 token timings, 9,589 zero-duration tokens; new recognition was unnecessary. Real-data selection tests cover a phrase inside a multiword subtitle cue.
- DECISIONS.md records the optional sidecar and update contract; PROJECT.md includes word-level playback and existing-book updates. See docs/WORD_AUDIO_TIMINGS.md for package details and validation limits.

## 2026-10-19 — Inline copy actions in context translation

- Keep each Copy action on the same row as its explanation, overall translation, original or source sentence, aligned at the right edge. Remove the standalone divider that produced an empty Form row. Apply the same layout to dictionary source context.
- Shared content-row layout only; no product or architectural decision or supported workflow boundary changed. DECISIONS.md and PROJECT.md require no additional changes for this fix.

## 2026-10-19 — Global cooldown settings with explicit save

- Move cooldown interval editing to app Settings with draft fields, validation, Save cooldowns and saved confirmation. Existing global values are preserved; leaving without Save discards edits.
- Exercise setup retains only Ignore words cooldown and a pointer to Settings. DECISIONS.md and PROJECT.md describe the corrected workflow; project purpose and boundaries are unchanged.

## 2026-10-19 — Configurable phrase cooldown

- New practice rounds wait 24/72/96 hours after a transition into level 1/2/3, with editable hour values and an “Ignore words cooldown” checkbox on the start screen. New phrases remain available for first practice.
- Preserve transition dates across backup/restore, failed saves and Undo. Backfill existing missing dates with current time because previous level transitions were not recorded.
- Added cooldown boundary, bypass, migration and rollback/Undo regression coverage. DECISIONS.md records the policy; PROJECT.md describes the updated practice workflow.

## 2026-10-19 — Verify manual transcript swipes with audio paused

- Added a dedicated long-transcript UI regression test for play → pause → successive fast manual swipes, highlight toggling without viewport movement, and reverse scrolling while playback stays paused. The scenario passes with the existing scrolling fix.
- Test fixtures and launch-gated DEBUG telemetry only; no additional Release behavior, architectural decision or project scope changed. DECISIONS.md and PROJECT.md require no further changes.

## 2026-10-19 — Stable reader and chapter-list scrolling

- Paint unknown-word colors, accessibility underlines and active-cue backgrounds through a dedicated layout-manager drawing layer without editing text storage during scrolling. Follow requests are keyed to cue/document/viewport changes rather than fluctuating estimated content height.
- Replace updating chapter/part menus with a native sheet list captured when opened; playback ticks and saved positions cannot rebuild its rows or reset its scroll position. Playback continues while selecting a chapter.
- Added regression checks for viewport stability, redundant follow requests and scrolling to chapter 100 during playback. DECISIONS.md records paint-only decoration and stable chapter snapshots. PROJECT.md notes the chapter chooser; project purpose and network boundaries are unchanged.

## 2026-10-19 — Persistent vocabulary index and library counts

- Library rows show new unique word forms for unread books and total unique forms for explicitly completed books, with loading, updating and retry states. ZIP import and book badges count the same TXT-plus-subtitles corpus.
- Cache parsed source vocabularies and update book counters through a word-to-book index; repeated completion preparation does not tokenize the book again. Reconcile the disposable index with primary knowledge on startup/restore and rebuild it on retry.
- Store new knowledge in bounded SwiftData batches together with completion flags. Preserve old individual records, earliest learned dates, atomic restore and the portable v3 format. No separate competing writer was introduced.
- Cache compact occurrence positions and limit new-word decoration to visible text, preserving native selection, cue backgrounds and following.
- Added index/recovery, representative large-vocabulary, 100-book and library UI checks. DECISIONS.md records the implementation choices and deviations from the initial proposal; PROJECT.md includes the library counter workflow.

## 2026-10-19 — Fill practice rounds across learning levels

- Practice rounds now fill the requested size from level 1, then level 2 and level 3 as needed. For example, a 30-word round with 5 eligible level-1 phrases takes 20 from level 2 and 5 from level 3.
- Updated DECISIONS.md for the round selection rule. Project purpose and supported workflow boundaries are unchanged; PROJECT.md requires no update.

## 2026-10-18 — Compact translation copy and animated swipe answers

- Russian translation and Copy now share one dictionary-detail row; long translations wrap without adding a separate copy row.
- After Check, swipe left for Right (green) and right for Wrong (red). The card follows horizontal dragging and exits in that direction before saving the answer; short or vertical gestures return without answering. Reduce Motion uses color and reduced movement. Undo remains available after the answer saves.
- Updated DECISIONS.md for the reversed swipe mapping. Project purpose, supported workflows and boundaries are unchanged; PROJECT.md requires no update.

## 2026-10-18 — Repository contribution workflow and archived review

- Require new chats to begin from fetched main on a dedicated branch, using a separate worktree when another agent owns the checkout and preserving existing changes.
- Preserve the historical alignment-backend review of de8eed6 with an explicit snapshot disclaimer; its findings are not assertions about current main.
- DECISIONS.md records the contribution workflow. Project purpose, supported product workflows and boundaries are unchanged; PROJECT.md requires no update.

## 2026-10-18 — Studied vocabulary from reading

- Chapters and whole books can be marked read once, with confirmation showing the number of new unique word forms. Whole-book completion includes full TXT and available track subtitles; tracks without subtitles contribute only when the whole book is confirmed.
- Read word forms accumulate locally by language, independently of dictionary cards and learning levels, and survive library deletion. Existing completed chapters migrate without assuming full-book coverage.
- Both import workflows preview unique/new/studied word counts. Both readers show live counts and optional new-word coloring while preserving cue backgrounds and native selection. Source language locks after the first reading completion.
- Dictionary backup v3 includes reading vocabulary, restores it without books and merges it atomically with dictionary records. V1/v2 remain supported; translations-only leaves reading knowledge unchanged. Updated JSON schema and backup instructions.
- Added persistence migration, rollback, Unicode, backup and reader UI checks. DECISIONS.md and PROJECT.md now describe the shipped reading workflow; project purpose and network boundaries are unchanged.

## 2026-10-18 — Level-ordered practice and swipe answers

- Rounds now select only the lowest eligible level, capped by the chosen size; higher levels wait until no eligible lower-level phrases remain. Setup shows the current level and actual round size.
- Revealed practice cards accept right/left swipes for Right/Wrong while preserving vertical scrolling and the answer buttons.
- A three-second Undo restores the last answered card, its level and round counters, including from completion. Save failures retain the answered state; a new answer replaces the previous undo.
- Preview now offers Skip to exclude a word from the current round without changing its level or dictionary record. Integrated current main, including resumable training and inline word explanations; Undo updates the resume checkpoint.
- Updated DECISIONS.md and PROJECT.md for the training workflow; project purpose and major boundaries are unchanged.

## 2026-10-18 — Inline detailed word explanations

- Tap a word in the contextual breakdown to expand a plain-language definition, its meaning in the source sentence, and 1–2 typical source-language phrases with translations. One word is expanded at a time in selection previews, dictionary details and learning cards.
- Details load only on explicit expansion, with local loading/retry states; the short translation stays available. Successful explanations are cached across launches for the exact word occurrence, context, languages, model and prompt version. Cache data is purgeable and is not included in dictionary backups.
- Existing serialized breakdowns are mapped conservatively to source occurrences, including repeated words and UTF-16 offsets. Unsupported legacy text stays readable and can be refreshed through the existing contextual translation action.
- DECISIONS.md records the on-demand request and derived-cache design; PROJECT.md includes the new workflow. Project purpose and cloud-consent boundaries are unchanged.


## 2026-10-18 — Resumable word training and level filters

- Preview reveals the answer immediately only for level 1; levels 2–3 require Check before the three preview actions appear.
- Unfinished rounds are checkpointed after the first Right/Wrong and offered again in the dictionary and learning setup. Closing requires confirmation after answers; swipe dismissal is disabled. Each answer still saves its word level immediately.
- Learning progress rows filter the word list by level, with a reset action and empty state; level 4 shows learnt words in the filtered list.
- Training card copy/edit and copy/audio controls share horizontal rows.
- Updated DECISIONS.md and PROJECT.md for the resumable learning workflow.

## 2026-10-18 — PR integration with main

- Integrated the smoother transcript-following changes from main with dictionary training and phrase-audio improvements, retaining both sets of changelog entries.
- No new architectural/product decision or project overview change; DECISIONS.md and PROJECT.md require no further updates.

## 2026-10-17 — Manual dictionary level selection

- Dictionary detail now lets learners select any level from 1 to 4 in Progress. Changes save immediately and update dictionary counts, learnt grouping and practice eligibility. Failed saves restore the previous level and show an error.
- Recorded the manual level override in DECISIONS.md. Project purpose, supported workflow and major boundaries are unchanged; PROJECT.md requires no further update.


## 2026-10-17 — Pre-learning card preview

- Start round now begins with a revealed preview of every selected phrase, including its translation, audio, source context and contextual meaning. The three bottom actions remain visible while scrolling.
- Start learning keeps a phrase at its current level and queues it for the usual Check/Right/Wrong practice after the preview. Move to next level raises its level once and skips practice this round; Mark as known sets level 4 and skips practice. Each action advances to the next preview card.
- Level changes save before advancing, reject stale/double taps and retain the current card on failure. Missing or ineligible records are skipped. If no phrases are queued, the preview finishes directly; Repeat starts a new preview.
- Updated the learning-round product decision and project workflow overview. Project purpose and major boundaries are unchanged.


## 2026-10-17 — Compact copy controls and dictionary spacing

- All copy buttons now show only an icon, with a temporary checkmark after copying, while retaining descriptive accessibility labels and the copy announcement.
- Moved Copy original beside Play phrase on the source row and removed the speed control from dictionary detail.
- Grouped contextual word explanations and overall translation into one compact Form row so the divider no longer creates an empty full-height row; trimmed display-only surrounding whitespace.
- Updated the dictionary-detail product decision; project purpose, workflows and major boundaries are unchanged, so PROJECT.md requires no further update.


## 2026-10-17 — Complete dictionary metadata backups

- Dictionary JSON v2 now includes contextual breakdown and phrase translation, notes and preferred meaning, legacy word-help/cached definitions, timestamps, translation origin/status, and exact source/track/cue/audio links. Export always includes source context in the UI and checks its own output against importer validation.
- Added Restore backup with a preview of matching records to restore. It restores saved progress and details even when the translation is unchanged, keeps unrelated records and conflicting identities, and rolls back a failed save. Merge and translations-only modes retain their conservative update behavior. Interrupted translations are requeued safely.
- Preserved v1 import compatibility and added ISO 8601 fractional-second support. Added limits and validation for extended data and audio ranges, including overflow-safe UTF-16 context selection validation.
- Audio/media files are not embedded; restored links require the original local book identity and files. Reimporting a book with a new ID does not automatically reconnect audio. Old backups cannot recover fields that were never exported. Added docs/DICTIONARY_BACKUP.md and updated DECISIONS.md and PROJECT.md; project purpose and media-storage boundaries are unchanged.


## 2026-10-17 — Simplified dictionary detail

- Reordered dictionary detail to source phrase with inline playback, Russian translation, then Meaning in context. Source context, progress and other details follow.
- Removed the legacy Word-by-word help UI and contextual-result copy buttons. Existing saved word-help data remains intact.
- Updated DECISIONS.md and PROJECT.md for the simplified detail workflow; project purpose and major boundaries are unchanged.


## 2026-10-17 — Dictionary learning statistics

- Added live dictionary counts for all four learning levels, including zero counts. Level-4 entries now appear only in a separate Learnt phrases section at the end of the list.
- Both sections retain entry details and swipe-to-delete; deletion uses the corresponding section to avoid removing a different entry. Counts include every saved entry, regardless of translation status.
- No architectural/product decision or project overview changed; DECISIONS.md and PROJECT.md require no updates.


## 2026-10-17 — Phrase audio boundaries

- Removed the extra 0.75-second tail from phrase capture in both readers. Play phrase now uses only the selected subtitle cues.
- Existing saved phrases also drop recognizable legacy padding when the local transcript and selection match; ambiguous or custom ranges remain unchanged. Timing remains limited to subtitle cue precision, without estimating word timings.
- No architectural/product decision or project overview changed; DECISIONS.md and PROJECT.md require no updates.


## 2026-10-17 — Training start button layout

- Made Start round a full-width, large button without the surrounding Form row background or inset, and moved the empty-state hint to the section footer.
- No architectural/product decision or project overview changed; DECISIONS.md and PROJECT.md require no updates.


## 2026-10-17 — Contextual translations in training

- After Check, training cards show saved contextual word explanations and a separate overall phrase translation. Use this as translation replaces the saved phrase translation only on explicit selection.
- Missing analysis can be generated using the existing contextual translation service, with progress, errors and cancellation when leaving a card. Entries without source context use the phrase itself without inventing surrounding text.
- This extends the existing training workflow; no architectural decision, project purpose or major boundary changed. DECISIONS.md and PROJECT.md require no further changes.

## 2026-10-16 — Smoother transcript following

- Keep the active cue stationary inside a 35–60% reading zone; smoothly move its first visual line to 40% when it leaves that zone. Respect Reduce Motion and stop following on manual scrolling or selection.
- Recalculate after text layout and content geometry changes, and explicitly resume after playback and seek actions in both readers.
- Added reading-zone, layout-change, repeated-layout, selection and explicit-resume regression coverage.
- Updated the follow behavior decision. Project purpose, supported workflows and major boundaries are unchanged.

## 2026-10-16 — EPUB preparation for audiobook subtitles

- Added a local EPUB extraction step that follows spine order, preserves inline text and punctuation, removes semantic notes/navigation, and writes UTF-8 sections plus a source/skip index. The explicit Wolne Lektury profile also removes fundraising, annotation and publishing pages.
- Prepared the supplied 39-part Lalka book from EPUB: 34,399 cues per format over 32 hours, validated with the app parser/manifest validator and retained as local review-required artifacts. Added a conversion report documenting source mapping, fixes and remaining timing limitations.
- Documented chapter-to-audio matching and the existing per-track alignment/package workflow. EPUB extraction does not infer audio boundaries or change the iOS import formats.
- Shortened guided alignment targets from 60 to 20 seconds after longer windows produced local timing drift in the Lalka recordings. Bumped the alignment core version so cached output from the previous behavior is not silently reused.
- Added extraction and guided-window regression tests and updated the architecture and project overview for EPUB as a supported local preparation source. Project purpose is unchanged.

## 2026-10-15 — Background audio, contextual dictionary capture and track controls

- Enabled the iOS background audio mode alongside the existing spoken-audio playback session so audio can continue when the screen locks. Physical-device lock-screen playback and automatic track transitions still require a device smoke test.
- Changed the book slider, elapsed/total time and 10-second seeks to use the current track. Legacy virtual-part timers now also show part-relative time.
- Added Add to Dictionary to the contextual translation popup. Both reader capture actions use the same contextual result; direct capture obtains it before saving, and reopening the same last selection reuses its successful result. Saved entries contain the phrase, primary translation, word breakdown, context and exact audio source. Duplicate taps and dismissed requests cannot insert extra entries.
- Versioned the production prompt and strict response schema to return source word, lemma and concise comma-separated meanings, with blank lines between words and the overall contextual phrase translation below. Removed requests for grammatical commentary. Existing custom prompts remain, with the concise output contract enforced after them.
- Contextual word breakdowns now omit common conjunctions, prepositions and connecting words (including Polish ale, i, z, przed/pred and na), using a language-specific list with case/punctuation normalization. Short content words stay visible; function-word-only selections still translate and save normally. The v4 request carries the exact filtered word list while the overall translation retains the full phrase. This refines the existing workflow; project purpose and major boundaries are unchanged.
- Added model-error alerts with OK, bounded persistent diagnostic metadata and Export logs in Settings, the selection popup and dictionary details. Logs exclude credentials, prompt/input text and response bodies. Failed dictionary context saves restore the previous result and surface an error.
- Added distinct orange, blue, purple and green progress badges while retaining level numbers and names.
- Updated DECISIONS.md and PROJECT.md for the new capture workflow, diagnostic export and background playback. Project purpose is unchanged.

## 2026-09-24 — Direct OpenAI contextual translation with user key

- Replaced both contextual Apple Translation routes with one bounded application-wide service that
  calls the OpenAI Responses API and requires strict structured output for the selected phrase and
  its contextual explanation. Word-by-word and ordinary automatic translation remain on Apple
  Translation.
- Added an explicit cloud opt-in, model selection, and user-provided OpenAI API key management. The
  key is stored only in the device Keychain and is sent directly to OpenAI; it is not bundled with
  the app, written to `UserDefaults`, or added to the repository. Usage is billed to its owner.
- Preserved ephemeral reader previews and separately persisted dictionary results, stale-response
  guards, the last successful result on failure, and explicit acceptance before replacing a saved
  translation. Added request/error/decoding tests and documented the BYOK boundary.
- Context explanation now returns and validates one concise contextual grammar/meaning line for
  every selected word, preserves source order and duplicates, and shows the natural translation of
  the complete phrase after the word breakdown.
- Added a prompt editor backed by an optional `UserDefaults` override, with the production default
  kept in code and an explicit reset action. The application still appends its non-editable strict
  output and untrusted-context safety contract to every request.
- Recorded the direct-BYOK cloud architecture in `DECISIONS.md` and updated `PROJECT.md` because
  contextual translation is no longer local-only. No relay or project-owned API credential is part
  of this release.

## 2026-09-23 — Multi-track audiobook import and playback

- Added previewed local ZIP and strict `.book.zip` import for 1–100 audio tracks, generated stable track identities, sequential playback, cross-track global seeking, per-track resume positions, and full-book untimed reading.
- Added manifest-linked per-track SRT/WebVTT reading and dictionary audio references keyed by `(item ID, track ID)` so equal local cue times on different tracks resolve to the correct file. Plain full-text selections remain deliberately untimed.
- Added streamed archive limits and CRC/path/collision checks, staging journals, save rollback, startup recovery, and reversible library deletion so filesystem changes do not masquerade as database transactions.
- Extended the shared selection preview, phrase-audio resolver, playback intent/rate controller, transcript follow behavior, dictionary detail, and learning round UI with track-aware behavior while preserving their existing lifecycle and accessibility contracts.
- Added the strict v1 book JSON schema and a sequential multi-track alignment CLI with full preflight, reports, fail-closed publishing, and fingerprint-checked single-track reruns.
- Recorded the track-local timeline, immutable identity, untimed TXT, legacy adapter, migration, import transaction, and batch publishing decisions. Updated the project overview because multi-track ZIP import and batch alignment are now supported workflows.

## 2026-09-23 — Generated Xcode project troubleshooting

- Documented the stale local Xcode project that omitted `SelectionTranslationPreview.swift`, and its repair through `bash scripts/bootstrap.sh`.
- Added a [prevention and recovery guide](../docs/PREVENTING_GENERATED_PROJECT_DRIFT.md), linked from the README, covering regeneration triggers, build/test commands, CI generation, and safe handling of merge conflicts and concurrent edits.
- The local unsigned Debug simulator build succeeded after regeneration; no Swift source change was required. This guide documents the existing XcodeGen workflow, with no new automated enforcement. Architectural/product decisions and the project overview in `DECISIONS.md` and `PROJECT.md` are unchanged.

## 2026-09-22 — Learning and playback UX

- Changed Translate in Context in the reader to an ephemeral preview that translates the phrase and its containing sentence without creating or modifying a dictionary entry.
- Added reliable selection-triggered pause, TextKit-based transcript centering, explicit Follow recovery, and session-local 0.5×–2× playback speed controls.
- Added 5, 10, 20 and all-available learning rounds with a fixed unique starting set, retry-at-end behavior for wrong answers, save-before-advance progress, duplicate-event protection, and explicit skipped-entry accounting.
- Added phrase audio and exact-copy controls across preview, dictionary detail and learning, while keeping original/audio/context hidden until a learning answer is checked.
- Round completion now lists all valid level-4 Russian phrases from current stored data, including phrases learned before the round.
- Updated `PROJECT.md` for the expanded supported learning workflow. Project purpose and system boundaries are unchanged; no persistent preference, transfer-schema, backend or multi-track decision was introduced.

## 2026-09-22 — Cloud alignment backend implementation

- Added an undeployed AWS backend implementation for one audio + matching TXT alignment job: a
  capability-authorized HTTP API, version-pinned multipart uploads, DynamoDB state/idempotency and
  atomic global admission counters, a versioned Standard Step Functions workflow, one CPU Fargate
  worker per accepted start, manifest-gated publication, cancellation, reconciliation and cleanup.
- Preserved public testing without sign-in and the 60-minute hard duration ceiling. Job IDs do not
  grant access; each create request uses a fresh 32-byte client capability, and the service stores
  only its SHA-256 digest. Existing local import and local alignment behavior is unchanged.
- Added an OpenAPI contract, hash-locked Linux/x86_64 CPU worker dependencies, immutable image/model
  build inputs, CDK infrastructure assertions, backend race/validation tests and CI coverage.
- Recorded the benchmark and deployment gate in `docs/ALIGNMENT_BENCHMARKS.md`. No AWS resources were
  deployed, no production pricing or 60-minute benchmark is claimed, and the iOS remote upload/UI
  client remains future implementation work.
- Recorded the temporary-cloud-processing architecture in `DECISIONS.md` and updated `PROJECT.md`
  because the repository now contains an optional backend boundary even though the shipped app
  remains local-first and has no configured service endpoint.

## 2026-09-22 — Reviewed implementation proposals

- Reviewed the AWS alignment, learning UX and multi-track audiobook plans against the current code, resolved contradictory requirements, and added explicit state, timing, persistence, migration and acceptance contracts for implementation.
- Recorded the user-confirmed cloud testing scope: public job creation without sign-in, private per-job access, and recordings up to 60 minutes. Production authentication and broader hardening are deferred to the general [future improvements backlog](../docs/FUTURE_IMPROVEMENTS.md).
- These are implementation proposals, not shipped capabilities. Current architectural decisions and the project overview in `DECISIONS.md` and `PROJECT.md` are unchanged; future implementation PRs must update them when behavior changes.

Entries are ordered oldest to newest and summarize the project history recovered from the repository and Codex task history.

- Fixed Force Translation in the dictionary entry screen so it runs immediately in that screen, shows a translating state instead of “queued,” and explains that the operation may take a moment. No architectural or project-overview decision changed.

## 2026-09-15 — Native iOS foundation

- Created the SwiftUI iPhone/iPad app, XcodeGen specification, unit/UI test targets, simulator CI, and signed publishing workflows.
- Added initial setup, release, signing, and troubleshooting documentation.

## 2026-09-15 — Media transcript library

- Added local audio/video import, SwiftData library models, resume positions, transcript parsing, synchronized playback, native text selection, and phrase dictionary capture.
- Added tests for parsing, timing boundaries, Unicode ranges, backward seeking, overlap policy, dictionary persistence, and core UI flows.

## 2026-09-15 — Subtitle alignment utility

- Added the standalone TXT + audio aligner with SRT/WebVTT export, chapter offsets, guided alignment, validation diagnostics, and review output for untimed words.
- Documented the Polish sample conversion experiments and limitations.

## 2026-09-16 — Virtual learning parts and dictionary roadmap

- Added the virtual learning-parts direction so practice content can be organized without duplicating media.
- Documented translation options, Russian as the initial target, portable dictionary JSON, translation-only imports, conflict handling, and learning-session design.

## 2026-09-16 — Transcript seek synchronization

- Added seek-generation guarding so stale AVPlayer callbacks cannot overwrite a newer requested position.
- Resynchronized the displayed position after the active seek completes; the full local suite passed with 7 unit tests and 2 UI tests in the recorded task.

## 2026-09-16 — Knowledgebase governance

- Added this knowledgebase and `AGENTS.md` rule requiring every completed PR to update project knowledge.

## 2026-09-16 — Translation queue reliability

- Invalidated same-language Apple Translation configurations between dictionary jobs so every queued phrase starts instead of only the first phrase translating.
- Added a Force Translation action to dictionary entry details, with confirmation before replacing an existing translation.
- No architectural/product decision or project-overview change was required.

## 2026-09-16 — Dictionary context visibility

- Added saved source context to dictionary entry details and to the revealed side of learning cards.
- No architectural/product decision or project-overview change was required.

## 2026-09-16 — Contextual translation and sentence help

- Added a Translate in Context transcript action that compares the selected expression with a translation of its containing sentence and highlights the saved selection.
- Added on-demand word-by-word sentence help, with common grammar words hidden by default but available through a reveal toggle.
- Added editable preferred-meaning and personal-note fields, while preserving existing manual or imported translations until the learner explicitly accepts a contextual candidate.
- Translation configurations prefer Apple's high-fidelity strategy on iOS 26.4 and later while retaining the iOS 18-compatible path on earlier systems.
- Moved CI and publishing to the macOS 26 runner with Xcode 26.6 so the iOS 26 Translation APIs compile and are tested consistently.
- Recorded the contextual translation architecture and updated the supported dictionary workflow; no broader project-purpose or boundary change was required.

## 2026-09-16 — Sentence-based source context

- Limited captured dictionary context to the selected sentence plus the preceding and following sentences.
- Trimmed the adjacent sentences to 15 words each, preserving the selected phrase and reducing oversized context cards.
- No architectural/product decision or project-overview change was required.

## 2026-09-17 — Polish Wiktionary definitions

- Added explicit per-word Polish Wiktionary lookup to word-by-word help, with numbered Polish definitions, usage labels, matching examples, source attribution, retry, and refresh states.
- Cached successful Wiktionary results inside saved word-help data so previously viewed definitions remain available offline and survive translation refreshes.
- Added fixture-backed coverage for multilingual article isolation, definition/example parsing, errors, and Polish query encoding.
- Recorded Wiktionary as the first third-party runtime data source and updated the project boundary accordingly; the app still has no backend or analytics.

## 2026-09-17 — Listening and vocabulary market research

- Added [market research](../docs/LANGUAGE_LEARNING_MARKET_RESEARCH.md) comparing LingQ with nine alternatives/workflows, linking user feedback, and prioritizing listening and vocabulary-retention features.
- Mapped proposed features to the current Swift implementation with estimated engineering effort, illustrative budgets, operating-cost assumptions, and a phased validation plan.
- Recommendations are not adopted product or architectural decisions. No project-overview or supported-workflow change was made.
- Перевёл отчёт исследования на русский язык, сохранив структуру, источники, оценки и технические рекомендации.

## 2026-09-17 — Audio playback for saved phrases

- Saved dictionary entries now retain the absolute transcript cue start/end when created from timed media.
- Added a Play/Pause control to dictionary-entry details that reuses the local source media and plays only the saved phrase range.
- Entries imported from JSON, created from untimed text, or whose source media is unavailable continue to work without audio and show an unavailable state.
- Added coverage for source-index preservation and persisted audio ranges. No new architectural decision or project-overview change was required.
- Extended phrase audio to include every subtitle cue touched by a selection and a bounded 0.75-second tail, preventing natural speech from being cut at the first cue boundary.
- Increased the document-picker UI test wait for slower CI simulator launches; no product or architectural decision changed.

## 2026-09-17 — Offline Polish form resolution

- Added a bundled SGJP morphology index containing 4,934,967 Polish surface forms and 5,252,824 unique form-to-lemma pairs.
- Polish Wiktionary lookup now resolves missing inflected forms locally, including `został → zostać`, before requesting the lemma article.
- Added an explicit lemma chooser for ambiguous forms, first-use database installation, SGJP attribution, and a reproducible pack builder.
- Recorded the bundled language-pack architecture and updated the supported dictionary workflow and repository map.

## 2026-09-18 — Reading and review refinements

- Fixed transcript content and highlight synchronization when switching between virtual audiobook parts.
- Expanded partial transcript selections to complete word boundaries before saving or translating them, while preserving the exact selected range in context.
- Added compact phrase translations to dictionary rows.
- Learning cards now highlight the saved phrase in source context and allow the Russian translation to be edited directly.
- Wrong learning answers now return to the end of the current queue, and the round continues until every queued entry is answered correctly.
- Polish Definition failures are now written to the iOS unified log and to a bounded, protected local diagnostic file; the existing dictionary export includes that log and environment metadata for support.
- Recorded the local diagnostic-retention/export decision; no project-overview change was required.

## 2026-12-14 — Draft .NET exam backend and authenticated web client

- Added a .NET exam domain port with student projections, objective grading, attempt transitions, HTTP endpoints and local parity/smoke checks against the existing Python behavior.
- Added an initial Cognito web client for catalog, attempts and results, with owner-scoped IndexedDB outbox and explicit synchronization conflict handling.
- Drafted an isolated CDK stack for a future AWS test site. This is not a deployed or fully integrated site: the AWS host, browser acceptance and migration of other backend modules remain outstanding.
- Decision: retain Python for processing that depends on Python libraries while migrating server business logic to .NET. The supported production workflow and project purpose have not changed.

