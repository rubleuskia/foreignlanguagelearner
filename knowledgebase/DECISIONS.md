## Parallel text: the mode is remembered per book, the options per device; questions have a daily quota (2026-12-23)

The session-only "Auto translate" toggle is replaced by a parallel-text mode (`off`, `tap`, `under`,
`columns`) stored per book on both platforms (iOS `UserDefaults`, Android DataStore, key
`reader.parallel-text.<item UUID>`), because a reader who chose to see translations in a book wants them on
the next evening too, while another book (an easy one) stays bare. The three options — only sentences with
new words, audio first, translate ahead — are device-wide: they describe how the person reads, not a book.
This supersedes the 2026-12-23 note that iOS keeps auto-translation per session.

The `under` and `columns` modes change the pagination, not only the drawing: the whitespace after each
sentence end is displayed as a line break (same length, so every UTF-16 offset still maps to the document),
and the same `NSLayoutManagerDelegate` that reserves the translation space on a page reserves it while the
pages are measured. TextKit uses a delegate's paragraph spacing *instead of* the style's (verified with a unit
test), so the delegate adds the style's own spacing back. Android measures the same plan with its own
page measurer and draws one text block per sentence. Two columns need 600 pt/dp; narrower readers show
the same translations under the sentences without changing the saved mode.

"Translate ahead" never marks words learnt: a page the reader has not seen teaches nothing, so prefetch
jobs persist the translation and its anchor only, run after the visible page's jobs, never block a page
turn and never show an error. It also only runs on unmetered networks (the option says "Wi‑Fi only").

Questions about a sentence are a new request kind on the operator backend (`POST /v1/sentence-questions`,
kind `question`) rather than a variant of context analysis, because the prompt, the output (one free-text
answer) and the limits differ. They cost about one model request each, so besides the trial and the daily
model cap every person — operators included — gets a per-day quota (`QUESTION_DAILY_LIMIT`, CDK context
`questionDailyLimit`, default 30) counted in the same DynamoDB table (`askday:{day}:{trial key}`), refunded
when the request fails, and reported back in the envelope (`question_quota`) so the sheet can show "N of M
questions left today". Exceeding it is `429 QUESTION_LIMIT_REACHED`, a distinct client message. The clients
keep answers only for the app run (no persistent cache): a saved answer lives in the dictionary entry's note.

## Android phase 11: tour anchors are a registry keyed by test tags; "differentiate without colour" is a reader switch (2026-12-23)

On iOS every tour step is a SwiftUI popover attached to the control itself (`.tourStep(.play)`), so the tour
needs no knowledge of where controls are. Compose popups attach to the composable they are called from, which
would have meant threading tour state into the reader module, the player bar and the dock. Instead the app keeps
an `AnchorRegistry`: a control registers its window bounds under its identifier with `Modifier.anchor(id)` while
it is laid out, and `TourStep.anchorKey` names the control by the same `area.element` string as its `testTag`
and the iOS `accessibilityIdentifier`. The registry doubles as `GuidedTour.register`: a step whose key is absent
(no chapter button with one track, no "Listen" without phrase audio) is skipped, as on iOS. The `reader` module
stays ignorant of the tour: it exposes `LocalReaderAnchors`, a function from identifier to modifier that the app
binds to the registry, so the "Aa" button and the dock buttons become anchors without a dependency on `app`. The
overlay (scrim with a cut-out, card below or above the control) is drawn as the last child of the reader's root
box, so anchors and overlay share one window and no coordinate conversion between popup windows is needed.

iOS takes "differentiate without colour" from the system (`accessibilityDifferentiateWithoutColor`); Android has
no per-app equivalent (the colour-correction and daltonizer settings are not readable by apps and mean something
else). The reader setting `reader.differentiate-without-color`, already stored per profile, is therefore exposed
as a switch in the Android-only "Accessibility" section of Settings and does not follow any system setting.

The wide library needs the book page beside the shelf, so `BookDetailViewModel` takes its item id through an
assisted factory instead of the route; the pushed page passes the id of its route. Two-column layouts start at
800 dp of window width (`WIDE_LAYOUT_MIN_WIDTH`), the same threshold the Activity dashboard already used.

## Long catalog books: bounded-memory guided alignment on the same worker, tracks joined into ≤100 chapters (2026-12-23)

The operator wants a ready alignment for every Wolne Lektury book, and 160 of 1,565 (up to 50.7 h,
1.47 GB of 64 kbit/s MP3) exceeded the 100 MB input and 100-chapter limits. Choices:

- **Bounded memory instead of a bigger task.** Guided alignment used to decode the whole book into memory
  (and Whisper's transcription of the whole book on top of it), so memory grew with duration and 50 h could
  not fit 8 GiB. Raising memory (16–30 GiB Fargate profiles, or a second task definition for long books)
  would cost more for every hour of every job and still have a ceiling. Instead the aligner decodes once to a
  raw PCM file on the task's disk and reads windows (20 min for transcription, ≤3 min passages for
  alignment); disk, not memory, now grows with the book (≈21 GB of 40 GiB for 50 h). One task profile stays.
- **Alignment stays whole-book, not per chapter.** Aligning each source track separately would need the
  text split per track in advance, which the catalog does not provide; the guided transcription already
  locates the passages, so windowing it keeps the existing matching and quality behaviour.
- **Patience-anchored matching above 20,000 words.** The single `difflib` match over a 50 h book is
  quadratic (unfinished after 17 minutes on a laptop for 460,000 words, and Fargate is slower). Splitting at words unique in both
  sequences and matching exactly in between is linear in practice and finds ≥98 % of the exact matches in
  tests; short books keep the exact matcher, so their results do not change.
- **Separate catalog input bound.** Catalog media are fetched by the worker from provider-pinned URLs, so the
  100 MB limit, which protects client uploads and the signed upload, does not apply to them; 2 GB covers the
  longest book with room and keeps the job inside the task's disk. Uploads keep 100 MB.
- **Join tracks rather than raise the importer limit.** The 100-chapter limit lives in the iOS and Android
  importers; raising it needs app releases and UI checks for very long chapter lists. Joining neighbouring
  tracks into equal runs (never splitting or dropping one) affects only four books and needs no app change.
  This replaces the 2026-11-16 rule to return `TRACK_LIMIT_EXCEEDED` above 100 chapters for catalog imports;
  the worker still rejects more than 500 tracks.

## Android release pipeline: upload key with a debug fallback, run number as versionCode, testing tracks only (2026-12-23)

- The Release build type always has a signing config: the `upload` key when `ANDROID_UPLOAD_KEYSTORE_PATH` and the
  three secrets are present, the debug keystore otherwise. The alternative, an unsigned Release when the secrets are
  missing, would make `bundleRelease` fail on every machine without them and give CI a product nobody can install;
  a debug-signed Release is installable for manual checks and is refused by Play, so it cannot be published by
  mistake. The values are read through `providers` (environment first, then Gradle properties of the same names),
  which the configuration cache tracks as inputs.
- `versionCode` defaults to the run number of `publish-android.yml`, as the iOS build number is the run number of
  `publish.yml`; an input overrides it for the case of a bundle uploaded by hand with a larger code, because Play
  demands strictly increasing codes and offers no way to query the last one without a second API call.
- The workflow offers only the testing tracks (`internal`, `alpha`, `beta`); production is a promotion in Play
  Console, the same division as the iOS workflow (upload, no submission). The `release_status` input exists because
  a draft app refuses `completed` releases through the API, and the first upload happens exactly in that state.
- `mapping.txt` goes to Play as the deobfuscation file of the upload and to a 30-day artifact; Play keeps it per
  version code, the artifact covers the window until the owner copies it to the release storage, as with the dSYMs.
- Language splits are off in the bundle: the learner changes the interface language in Settings
  (`setApplicationLocales`), and with splits Play would deliver only the device's locales, so the switch would show
  untranslated text until Play Core fetched the language pack. Three languages cost little.
- `r0adkll/upload-google-play` is pinned to the commit of v1.1.5; the SDK components are installed with the runner
  image's `sdkmanager` instead of a third-party setup action. Third-party notices stay in `docs/THIRD_PARTY_NOTICES.md`
  (the existing file) rather than a new root file.

## Android practice rounds: the start sheet as a page, a Leave/Stay dialog on Back, the answer in one Room transaction (2026-12-23)

The Android round keeps the iOS flow (start sheet → preview of new phrases → recall cards → summary) inside one
`Route.Practice` destination, with the start sheet as the first state of the page rather than a bottom sheet: a
modal sheet over the dictionary would have to survive the navigation to the settings page and back, and the page is
what the system Back button already understands. iOS closes a round without asking because every answer is saved
first; Android saves the same way but still asks ("Leave the round?") on the system Back, because on a phone the
gesture is easy to trigger by accident mid-card and the dialog costs one tap. The answer writes the entry level and
the activity event in one `withTransaction` through the blocking `ActivityEventStore` of the history repository, so
a crash between the two cannot leave a level without its event; `LevelChangeSink` stays a no-op for the dictionary,
whose level changes are not practice answers. `ListeningChoicesGateway` takes a `ListeningRequest` defined in `data`
instead of the `ListeningInput` of the `network` module, because `data` does not depend on `network`; the app binds
the gateway, and wiring it to `AccountTranslationClient.listeningChoices` is a one-line conversion in `app/di`.

## Android phase 9: the catalog and cloud alignment models live in `app`, results are imported without the wizard (2026-12-23)

`network` depends on `data` (for `SessionSecrets`), so `data` cannot see `CatalogBook`, `CloudAlignmentJob` or
`CloudAlignmentClient`. The pure file work that needs neither (`CloudAlignmentFiles`: staging, validation and the
`input.zip` package) is in `data/cloud`; the models that hold network types (`CatalogCache`, `CatalogModel`,
`CloudAlignmentModel`, `CloudAlignmentImporter`) are in the `app` module under `catalog/` and `cloud/`, provided
per profile by `CatalogProfileModule` (`ProfileComponent`) and reached through `CatalogEntryPoint`. Other choices:

- The catalog cache sits under the profile's caches root (`BookCatalog/metadata.json`), the import bookkeeping and
  the alignment draft under the profile's files root (`CloudAlignment/`), so a profile switch sees its own data.
- Polling of pending imports is a process-wide `CatalogPoller` on `ProcessLifecycleOwner`, created with the first
  catalog view model; iOS polls from `ContentView.task(id: scenePhase)`. The wizard and the request page poll from
  their own view models while the screen is started.
- iOS opens the import wizard on a finished cloud result; Android imports it directly through `BookImportService`
  and `LibraryBookImporter.commitNew` with the request's language, because the Android wizard is driven by a
  library item and the cloud result needs no choices from the learner.
- The account guard stays a `StateFlow` (`CatalogModel.busy`) that `AccountModel` reads later; the library's menu
  entry for `Route.CloudAlignment` and the reader's "Report a sync issue" button come with those screens.

## Android phase 10: YouTube through WebView bridges, share intents and one copy of the capture script (2026-12-23)

- The capture browser and the player are `WebView`s with `addJavascriptInterface` (`FllYouTubeCapture.post`,
  `FllYouTube.post`), the counterpart of `webkit.messageHandlers`: `evaluateJavascript` cannot return the result of
  an async call, so `captureYouTube()` posts its JSON to the bridge and the player page posts its 200 ms samples.
  The bridge objects expose one `@JavascriptInterface` method taking a string; the view models parse it with typed
  `@Serializable` classes and ignore anything malformed. The player page lives in `assets/youtube_player.html`
  with three placeholders (`__VIDEO_ID__`, `__START_INT__`, `__START__`) that only a validated id and a clamped
  number fill, so the Node test exercises the very file the app loads instead of a regex over Kotlin.
- A share intent replaces the Safari share extension (plan 4.2): Android cannot run the capture script inside
  another browser, so `ACTION_SEND text/plain` and `ACTION_VIEW` on `youtu.be`/`youtube.com` hand the link to the
  in-app capture browser. On Android 12+ unverified web links open in the app only after the user enables it in the
  app's "Open by default" settings (the app cannot verify `youtube.com`); sharing works everywhere.
- `Shared/YouTubeCapture.js` is not duplicated: a Gradle `Copy` task (`copyYouTubeCapture`) puts it into the
  generated assets before every build, the same way the bundled covers and the string keys are copied. The script
  is injected on `onPageStarted` (so the `PerformanceObserver` sees the `/api/timedtext` requests of the player)
  and evaluated again with the capture call, as the iOS session does.
- The Node test for the Android player page joins the existing `node --test` line of the cloud-backend CI job
  rather than the `android` job: Node is set up there, the test is a few milliseconds, and the iOS player test
  already runs there on every change.
- Choosing another subtitle language works as on iOS: the user switches the track in the YouTube player and
  captures again. Listing the tracks would need a second script beside the shared one; not worth a divergence.

## Android phase 3/4: the reader screen is composed around two seams, dictionary and activity (2026-12-23)

`ReaderScreen` is one Compose screen over one `@HiltViewModel ReaderViewModel`; the view model owns the
`BookPlaybackController`, the transcript loading, the vocabulary marks, the completion flow and the reading state, and
the composables only render `ReaderUiState` and call back. Everything the reader needs from layers built by other PRs
goes through two small interfaces in `app/ui/reader/ReaderServices.kt`: `ReaderDictionaryActions` (is the selection in
the dictionary, add it with the track and audio range, undo, the quick translation flow, whether "Explain" has a sheet)
and `ReaderActivityTracking` (`startReading` / `startListening` / `stop`). `app/di/ReaderModule.kt` binds no-ops; the
dictionary and activity PRs replace the two `@Binds` lines with their coordinators and touch nothing else in the reader.
The profile services and the players are injected as `ReaderEnvironment` / `ReaderPlayers` for the same reason: the
view-model tests build them over in-memory Room and a fake `SimpleBasePlayer` without Hilt.

Other choices: the reader hides the shell's `TopAppBar` (like the import wizards) and draws its own, because the chapter
button, the "Aa" menu and the completion menu live there on iOS; playback positions are written by
`RoomPlaybackPositionStore` in one Room transaction (read, apply, upsert) so the track-end completion written by
`ReadingVocabularyStore` and the five-second autosave cannot lose each other's fields; the "Report a sync issue" item
shows the iOS thank-you alert without sending anything until the sync report client exists; the three reader settings
iOS does not persist (`reader.auto-translate`, `reader.differentiate-without-color`, `reader.follow-audio`) are
Android-only DataStore keys so a profile backup carries them, while iOS keeps auto-translation per session, reads
"differentiate without colour" from the system and always starts a chapter following the audio.

## Android on-device translation: ML Kit instead of Apple Translation, explicit Wi-Fi-only model downloads (2026-12-23)

The Android dictionary translates phrases on the device with ML Kit Translation, the closest equivalent of the
Apple Translation framework the iOS app uses: both are offline once the language pack is installed, both need a
download per language pair, and both cover the six book languages into Russian. The translation origin stays
`apple` in the stored entry and in dictionary JSON v3 because the formats are shared with iOS and the value means
"translated on the device, replaceable by a better translation"; renaming it would break the backup and export
compatibility contract for no user-visible gain. Unlike iOS, where the system prompts for the pack, ML Kit can
download silently on any network, so the app never downloads implicitly: `MlKitTranslator.availability` reports
`supported` (not installed) and the coordinator marks the entry `needsDownload`; the phrase page offers the
download, Wi-Fi only by default with an explicit "allow mobile data" switch, and the state of each pair is visible
through `LanguageModelDownloads`. English is treated as installed because ML Kit ships it. The cloud calls (context
analysis, word explanations) sit behind `ContextAnalysisGateway` and `WordExplanationGateway` interfaces in `data`
with "unavailable" fakes bound in the app, so the `network` clients can be wired without touching the coordinators.

## Android phase 8: profiles switch through the Hilt profile scope and the guest moves, never merges (2026-12-23)

On iOS a profile switch drops the `ProfileSession` (SwiftData container, vocabulary index), moves files, then builds
a new session and SwiftUI rebuilds the tree. On Android the counterpart is the Hilt `ProfileComponent`: `AccountModel`
(`android/app/ui/account`) closes the active scope through `ProfileScopes` (which first stops `LibraryStartup`, the
job that reads the database and the vocabulary index), moves or deletes files while nothing holds them, records the
new profile and opens a fresh scope. Screens and view models cannot be re-pointed at a new scope, so the completed
switch relaunches the activity (`AccountHost`: a new task with `FLAG_ACTIVITY_CLEAR_TASK`); `Activity.recreate()`
would keep the view models and their flows on the closed database. Other choices:

- The guest transfer *moves* the guest's owned entries (`default.db` with its WAL and SHM, `Library`, the journals,
  staging, trash, `ProfileDefaults.preferences_pb`) into an empty account exactly once per device
  (`account.guest-transferred.v1`); the derived `VocabularyIndex` and the caches are deleted and rebuilt. A copy
  would leave two diverging libraries, and iOS moves too. Profile settings need no capture/restore step as on iOS:
  each profile's DataStore file lives in its own root and the scope opens the right one.
- The active profile is stored under the iOS key `account.active-profile.v1` as the same JSON; at launch the stored
  account wins, a kept cloud session without a stored profile is adopted, and an account whose cloud session ended
  stays on screen ("Sign in again") so its local data is not hidden.
- "Enable cloud analysis" (`contextAnalysis.cloudEnabled`) is a device setting, not a profile setting: on iOS the key
  sits in the standard defaults outside the profile-scoped prefixes. `CloudAnalysisAvailability` reads a `StateFlow`
  kept in step with the DataStore so the check never blocks a request.
- "Switch Google account" opens Cognito's `/logout` first (a Custom Tab keeps the hosted-UI cookies) and starts the
  sign-in when the activity resumes after the redirect; without a cloud session the sign-in starts at once.
- "Delete account data from this device" exists only on Android for now: it signs out and removes `Profiles/<id>/`.
  Deleting the Cognito user and server data still needs the shared backend route in the production checklist.

## Android activity chart on a Compose `Canvas`; the statistics cache also refreshes on every write (2026-12-23)

The Activity dashboard has one bar chart (new reading words per hour or per day) with a tapped-bar annotation. It is
drawn on a Compose `Canvas` with `drawText`, not with Vico or another chart library (the plan listed both). A
library would add a dependency and its own theming, axis and selection model for one chart whose look is fixed by
the iOS screen; the custom drawing is about 150 lines, uses the theme colours directly and keeps the bucket
geometry trivially testable. If a second, interactive chart ever appears, revisit.

The statistics cache keeps the iOS shape (`core.activity.ActivityStatisticsCache`: a snapshot loaded once, a disk
copy in `Caches/Activity/statistics-v1.json`, an explicit refresh), but on Android every write through
`ActivityHistoryRepository` marks the snapshot stale and the dashboard's view model also observes the Room table, so
a practice answer or a saved reading session shows up without pull-to-refresh. iOS lets the screen go stale until the
user pulls because SwiftData has no cheap change signal; Room's `Flow` is that signal, and the reload is bounded by
the same coalescing loader. The disk file format is unchanged and byte-compatible.

The time recorder gets the process lifecycle from `ProcessLifecycleOwner` through one app-wide `ActivityTracking`
facade that the reader and playback screens will inject (`startReading`, `startListening`, `stop`), instead of each
screen wiring its own lifecycle observer as the iOS view modifier does: one session at a time, reading counts in the
foreground, listening in the background too, and a profile switch cancels the driver with the profile scope.

## Android phase 3: the reader keeps the iOS pagination invariants, not its page breaks (2026-12-23)

iOS paginates with TextKit 2 and the reader's own `NSTextLayoutManager`; Android paginates with Compose's
`TextMeasurer` on `Dispatchers.Default` through the same algorithm (`BookTextPagination`, a port of
`BookPagedTranscriptView`): a cue never straddles two pages, a cue taller than the page gets its own scrollable page,
untimed text is cut at `BreakIterator` sentence boundaries, measurement goes in 8192-unit chunks, no cut falls inside
a grapheme cluster, and the page containing the reading offset is restored after a font change. What is not promised
is byte-identical page breaks: the fonts differ (Android uses the system serif, `FontFamily.Serif`, instead of New
York), the line breakers differ and so do the line heights, so page N of a book is not the same text on both
platforms. Reading positions are therefore synchronised as UTF-16 offsets, never as page numbers. Other choices:

- The vertical layout is one `BasicText` per chapter with `drawBehind` decorations limited to the visible window
  plus half a viewport on each side; a chunked `LazyColumn` is the fallback if very long chapters turn out slow.
- Paragraph spacing comes from the blank separator lines of the text, not from a paragraph style: Compose has no
  per-paragraph spacing in a single `Text`, and the blank lines already carry the 14 pt gap on iOS.
- Gestures live on a `Box` above the pager, not on each page: a sibling with its own pointer input would block the
  pager's hit-testing. Pages publish their `TextLayoutResult` and `LayoutCoordinates` to a registry and the gesture
  layer converts points with `localPositionOf`.
- The module owns its strings (`reader_*`, copied from the iOS `Localizable.strings`) because an Android library
  cannot reach the app's generated resources.
- The Compose UI test lives in `src/sharedTest` and is compiled into both the Robolectric and the instrumented
  source sets, so one file proves the selection on the JVM in CI and on a real device locally.
- detekt thresholds for the module (`reader/detekt.yml`): cyclomatic complexity 21 and ignored for composables (a
  transcript composable holds the effects of one UIKit coordinator), `LongParameterList` 9 for the follow math.

## Android sign-in uses Custom Tabs with the iOS Cognito client and callback (2026-12-23)

The Android app signs in through the same Cognito app client (`6lsol40jf4jq189v89ar5o73cu`), hosted UI and callback
(`fll://operator/callback`) as iOS, so the backend, the user pool and the `operator` group stay single-platform
concerns. The hosted UI opens in a Chrome Custom Tab from `CognitoLoginFlow` rather than through AppAuth: the PKCE
pair, the authorize URL, the callback validation (exact scheme, host and path, one matching `state`, one non-empty
`code`, the provider error reported first) and the code exchange are ported verbatim from `CognitoLogin.swift` and
tested against the RFC 7636 vector, so a library would add a dependency and an app-level manifest placeholder without
removing any code. `CognitoCallbackActivity` lives in the `network` module with its intent filter so that the app
module declares nothing. A Custom Tab is not an ephemeral session: the browser keeps the Cognito and Google cookies, so
"switch account" opens Cognito's `/logout?client_id&logout_uri` (`CognitoLogin.logoutUrl`) before the next sign-in,
where iOS relies on `prefersEphemeralWebBrowserSession`. The network layer keeps two seams for the app module:
`CloudAnalysisAvailability` (the "cloud analysis" setting) is bound by the app, and `BuiltinLibraryService` only
calls the operator routes when the app passes it the `AccountSession`.

## Android playback: one ExoPlayer per screen, a mirror player behind the media session, clips stop by position (2026-12-23)

The Android player keeps the iOS shape rather than adopting the Media3 "one player, one session, controllers in
the UI" template: every screen that plays sound (the book reader, the selection dock, the dictionary entry, the
practice card) gets its own `PlaybackController` on its own ExoPlayer, as every iOS view has its own `AVPlayer`,
and one of them is the "now playing" owner. The `MediaSession` therefore does not wrap any ExoPlayer: its player is
`NowPlayingPlayer`, a `SimpleBasePlayer` that mirrors the owner's `State` (title, book, clip-relative elapsed time
and duration, play intent, rate) and forwards play/pause, seek and ±10 s to `PlaybackController.performRemote`,
exactly what `MPNowPlayingInfoCenter` and `MPRemoteCommandCenter` did. Switching the session's player when the
owner changes, or routing every screen through one shared ExoPlayer, would have needed either a second state
machine or a redesign of the iOS flows that the reader screens copy. Audio focus and `ACTION_AUDIO_BECOMING_NOISY`
are handled in the shared `AndroidPlaybackAudioSession`, not by ExoPlayer's own handlers, so an interruption pauses
the owner through the same path as the iOS session notifications and clears the play intent the same way.

Clips: a phrase `[start, end)` sets `ClippingConfiguration.endPositionMs` (the hard stop `forwardPlaybackEndTime`
gave AVPlayer) and the controller's 200 ms tick stops 30 ms before `end`, marks the clip as reached and replays
from `start` on the next play; positions stay absolute in the file, so the reader's highlighting and the stored
timings need no translation. Seek completion is derived from the player state after `seekTo` (ready or ended means
settled, idle with an error means failed), since Media3 has no seek callback. Playback positions go through a
`PlaybackPositionStore` interface with an in-memory default; the data layer implements it on the library
repository in a later PR, so the controller never sees Room.

## Shared golden fixtures and a Swift-compatible JSON layer are the Android compatibility contract (2026-12-22)

Every portable format (dictionary JSON v3, library backup v1, book `manifest.json`, word timings, SRT/WebVTT) is
written by `android/core` through `SwiftJson`, which reproduces Swift's `JSONEncoder` output: sorted keys, two-space
pretty printing, unescaped slashes, uppercase UUIDs, ISO-8601 dates with fractional seconds where iOS uses that
strategy and seconds since 2001-01-01 as a Double where iOS uses the default, and `[UUID: Int]` dictionaries as flat
alternating arrays. The proof is `Tests/Fixtures/`: `FixtureExportTests.swift` writes the files from the real iOS code
(only when `FIXTURE_EXPORT_DIR` is set, so ordinary test runs skip it) and the Android golden tests read them and
write them back without a byte of difference. A change to a portable format therefore lands on both platforms in one
PR, with regenerated fixtures. `core` stays a pure JVM module with no Android dependency so that these tests run on
any machine. Grapheme boundaries come from the module's own UAX #29 implementation (`GraphemeBoundaries`) because
JDK 17's `BreakIterator` does not join ZWJ sequences while Android's ICU one does; one implementation on both sides
keeps the selection limits identical.

## Android phase 2: data layer copies the iOS services; UI tests on an emulator, not in CI (2026-12-22)

The storage, import and library services of `android/data` are one-to-one ports of the iOS actors
(`BookImportService`, `LibraryFileTransactionService`, `ReadingVocabularyStore`, …) with the same folders, journals,
digests and error texts, so a backup or a book package moves between the platforms unchanged and the iOS tests can be
replayed. Where that port needs a `core` type that phase 1 has not merged yet, `data` carries a minimal copy marked
`TODO(phase1)` instead of waiting; the phase 1 PR replaces them. Choices made on the way:

- Room `default.db` jumps from version 1 to 2 destructively: version 1 held only the phase 0 `profile_metadata`
  table and no device has shipped. Dates are epoch milliseconds, UUIDs are uppercase strings as SwiftData stores
  them (`UUID.iosString()`), JSON columns are `@Serializable` lists.
- JVM tests of `data` run under Robolectric (SQLite and `BitmapFactory` need the Android runtime); the cover test uses
  `@GraphicsMode(NATIVE)`.
- The detekt thresholds were raised for the ported services (`TooManyFunctions` 24, `ReturnCount` 4 with guard
  clauses, `ComplexCondition` 9, `NestedBlockDepth` 5, `LongParameterList` constructors 10, `ThrowsCount` off):
  the validators are guard chains, one throw per rule, and splitting them would hide the iOS structure they copy.
- `BuiltinLibraryIdentity` lives in `data` and takes a `Map<bookID, contentFingerprint>` rather than the network
  module's `LibraryBook`: `data` must not depend on `network`.
- Android-only strings (the part-length stepper, the dictionary import modes, the reader stub, move up/down) go to
  `strings_android.xml` in `values`, `values-en` and `values-pl`; everything with an iOS counterpart is generated.
- The six bundled covers and `keys.json` are copied by Gradle from `App/Resources/Covers` and
  `tools/android-strings` at build time (`drawable-nodpi`, assets) rather than committed twice; runtime error messages
  keyed by the iOS text are localized through that mapping (`Localize`).
- Compose UI tests replace the iOS launch arguments with intent extras read by `MainActivity` in debug builds
  (`UiTestFixtures`); the process bootstrap (`AppBootstrap`) is a Hilt singleton so Hilt's test application starts the
  same way. They run on the Gradle managed device `pixel7Api35` or the `fll-phone` AVD; CI does not start an emulator
  (several minutes and a system image download per run), so `connectedCheck` is a manual pre-release step listed in
  `docs/PRODUCTION_CHECKLIST.md`.
- A downloaded free book is added by `LibraryBookImporter.importPackage` (preview, prepare with the catalog's title,
  language and cover, commit under the book id), the Android form of `CatalogImporter.commit`, so the wizard stays
  for the learner's own files.
- Track reordering in the wizard uses ▲▼ buttons: Compose has no stable drag-to-reorder in a scrolling `Column`, and
  the order is reviewed once at import.

## Free books skip the wizard; non-operators never see the operator catalog; covers are generated (2026-12-22)

The import wizard (cover, title, language, files, word counts) exists for the learner's own files. A free book from
the built-in library is already prepared, so it goes into the library in one tap through `CatalogImporter.commit`,
as Catalog does, and opens the reader; the wizard is not shown. Catalog calls the operator catalog only while an
`operator` group member is signed in (`AccountModel.hasOperatorAccess`); guests and ordinary accounts get the free
shelf and a way to add their own book, with no operator wording. Bundled covers are original illustrations drawn by
a script, not photographs: the app ships no third-party images and needs no image licences; the historical
filenames (`cover-yellow`, …) stay as stored identifiers. Alignment review flags are not shown to the learner as
a book status; the sync report button is the learner's path.

Practice is one action. The Dictionary's main button is "Repeat N phrases"; the standalone listening exercise is
hidden from the interface until it has a place in the learning loop (its view stays in the code). A card first
asks the learner to recall the original from the translation and check, then to judge the answer: the text sizes
follow the length of the phrase rather than a fixed large title, because saved selections are often sentences.

## Android app on Kotlin and Compose, minSdk 26, same data and backend as iOS (2026-12-22)

The second client is a native Android app in the same repository (`android/`), built on Kotlin 2.x, Jetpack Compose
with Material 3, Room, DataStore, Media3, ML Kit on-device translation, AppAuth against the same Cognito client and
callback, Hilt, kotlinx.serialization and Apache Commons Compress, as laid out in
[`docs/ANDROID_IMPLEMENTATION_PLAN.md`](../docs/ANDROID_IMPLEMENTATION_PLAN.md) (section 3). minSdk is 26 (Android 8):
`java.time`, ICU `BreakIterator` and the adaptive icon are available without compatibility code, and the plan's
open question about Android 7 devices is answered in favour of the simpler codebase. targetSdk is 35. The portable
formats and the backend contracts are shared with iOS byte for byte; `core` is a pure JVM module so that the
compatibility tests run without a device. The guest-to-account transfer and the profile folder layout copy the iOS
rules (`ProfileStorage.swift`), with `default.db` and `ProfileDefaults.preferences_pb` in place of the SwiftData store
and the plist. Until the first Google Play publication, breaking changes in the Android app are acceptable without
migrations, as for iOS before the App Store.

## First run on a free Polish book; a whitelist instead of public library access (2026-12-20)

The first version is Polish-only in its first-run path and ships without Exams. Instead of a synthetic
English example, new learners start on Mały Książę from the built-in library and get a guided tour on it.
Anonymous access is limited to an explicit whitelist of book IDs in the operator stack's configuration
(`freeLibraryBooks`), not a flag in `catalog.json`: changing it needs only a stack deployment, not a
catalog republication. The rest of the library and every other operator route stay behind the JWT.
Learning-language choices (en/fr/es/de/it) remain available.

## Sync issue reports: operator table, read-only triage view (2026-12-20)

Users report "out of sync here" from the book player instead of editing timings in the app. A report is a
snapshot taken when the button is pressed (position, nearby cues and word timings, versions), so it stays
meaningful while playback continues. It goes to the operator API, which already authenticates the app, into
its own retained DynamoDB table (`SyncReports`, 180-day TTL) rather than the request table, whose records expire
after a day and share keys with admission counters. Cloud Control only reads the table; triage status and notes
are local panel state (`.cloud-control/sync-reports.json`), so reviewing reports never needs AWS write access.
No in-app timing editor and no automatic re-alignment from reports.

## Operator signs in with Google; the Cognito group grants the role (2026-12-20)

Replace the operator's Cognito username/password with Google as the only sign-in of the operator pool.
The pool keeps its retained resources; the app client allows only the hosted authorization code grant
with PKCE (`identity_provider=Google`, callbacks `fll://operator/callback` for the app and
`http://localhost:53180/callback` for `operator-login`) and token-endpoint refresh. A Google OAuth
**web** client is required because Cognito is the confidential party; its secret lives in Secrets
Manager (`{"client_secret"}`) and only its ARN reaches CDK. Membership in the Cognito group `operator`
grants the role (`cognito:groups` in the access token, plus the live `GetUser` subject check); the
`OPERATOR_USERNAME` comparison and the first-login subject pin are removed. Data starts clean: the
Google user is a new Cognito subject and earlier operator data is not migrated. The app's account
Google sign-in stays separate from the operator sign-in for now.

## Exam domain parked (2026-12-20)

The exam domain (backend `Exams*`, exam admin web, exam digitizer, exam screens) is out of scope until
the user resumes it. Agents ignore it outside explicit exam work and touch it only to keep the build and
tests green (rule in `AGENTS.md`). Exam data may be lost when shared storage or identities change.

## Device-verified Google accounts with isolated local profiles (2026-12-20)

Sign-in exists to keep several learners' data apart on one device; learning data stays local. Google is the
first provider because it needs no paid Apple Developer team. The app runs Google OAuth (code + PKCE, nonce) itself
and checks the ID token claims on the device; it stores no Google tokens. The profile id is
`google-` + SHA-256 of the subject, so a later Cognito federation can map the same Google user to the same
profile. Learning data (SwiftData store, book files, journals, vocabulary index, derived caches and the
`source-language.`/`learning.`/`onboarding.` preferences) is per profile; interface, reader appearance, personal
OpenAI key, translation settings, operator library and cloud sessions are per device. The guest keeps the
original storage layout, so no migration runs for guests. Guest data moves into an account only once per device,
only into an account without local data, only after the learner confirms, and never merges. Sign in with Apple,
server accounts and sync remain future work; the existing paid-cloud Apple/Cognito account stays separate.

## iOS dictionary and exercises (2026-12-19)

The dictionary is a reference and practice has one entry point. The list has
search, a status filter and book groups; practice starts from a single "Repeat"
row that opens a short round sheet, so there is no separate Practice screen.
A phrase opens as a page (not a modal form) with rare actions in a menu.
Rounds mix levels instead of filling from the lowest level: phrases missed in
listening come first, reviews of levels 2–3 next, about a third of the round is
new phrases, and up to two learnt phrases return for a check every 30 days.
Learnt phrases therefore are not final; a right answer keeps level 4 and
restarts the interval. Only new phrases get an introduction card. Closing a
round never asks for confirmation because every answer is saved, and deleting a
phrase uses an undo toast instead of an alert. Listening never changes levels
but must work without a network: when the AI options are unavailable it uses
translations of other dictionary phrases. "Open the book" opens the book at the
saved reading position, not at the phrase, so reading progress is never moved
by the dictionary. See [MOBILE_UX_REDESIGN.md](../docs/MOBILE_UX_REDESIGN.md).
## The audio worker image builds its own project (2026-12-19)

The worker image publishes `ForeignLanguageLearner.BookWorker`, a console
entry point over the `ForeignLanguageLearner.Books` library (catalog, book jobs,
media, Wolne Lektury import, worker loop). The operator Lambda
(`ForeignLanguageLearner.PrivateCloud`: operator API, exams, book API, dispatch
and scaling handlers) references Books but is no longer part of the image, so
exam or operator dependencies cannot break or bloat the worker. A Release test
requires the Dockerfile to copy exactly the BookWorker reference closure. The
image entry point is `/opt/book-worker/ForeignLanguageLearner.BookWorker`;
Cloud Control still accepts the old `ForeignLanguageLearner.PrivateCloud`
entry point and old `PrivateCloud/Books/BookWorker.cs` source path, because
rollbacks to earlier verified tags use their immutable images.


## .NET coding rules: typed JSON, typed repositories, builders (2026-12-19)

All .NET code follows `docs/CODING_RULES.md`. JSON is read and written through
typed models with `[JsonPropertyName]`; `JsonElement`/`JsonNode`/`JsonObject`
remain only where a public contract needs an open or hashed shape, with a
comment. Each repository exposes typed entities per stored record type, enums
for closed value sets and typed partial-update methods; keys and attribute
names stay inside the repository. Composite construction (stacks, workflows,
deployments, package builds) goes through builder classes. CDK builders create
resources in the stack scope rather than as child constructs, so CloudFormation
logical IDs never change because of a refactor. Typed reads are strict: an
unknown enum value or a missing required attribute fails instead of passing
through, so data changes need matching model changes.

## iOS reader selection, visual direction and first-run flow (2026-12-19)

Reader selection separates selecting from acting: a tap selects a word without
opening anything, taps on adjacent words and the handles extend or shrink the
selection into a phrase (with a one-tap suggestion for fixed expressions), and
only an explicit dock button acts. "Add to dictionary" saves at once with an
undo toast and must succeed even when contextual translation is unavailable.
The player and the selection actions share one bottom dock. The app adopts the
editorial visual direction: the book being read is the centre of the home
screen, without daily goals, streaks or phrase counters. The proposed training
card (swipe right = remembered, buttons pinned to the bottom) and the first-run
flow (language, level, first book) are accepted. See
[MOBILE_UX_REDESIGN.md](../docs/MOBILE_UX_REDESIGN.md).

Implementation choices for the selection dock: the dock overlays the paused
player instead of resizing the text, so selecting never repaginates; the player
returns when the selection is cleared. A tap selects a word in both paged and
vertical modes, which replaces "tap a translated sentence to open it": the
sentence translation is a dock button instead. Page turns stay on swipes and the
footer arrows, so taps never turn pages. The dock's quick translation uses only
free sources (an existing dictionary entry, then Apple Translation when the
language pair is already installed) and never calls the paid API on a selection
change. Saving is decoupled from translating: the entry is stored at once, a
contextual result fills it later, and on failure the on-device queue fills it
only if the pair is installed. The fixed-expression suggestion is not built yet.

## Mandatory alignment scale-to-zero for .NET AWS rollout (2026-12-18)

The production migration must not retain an idle ECS Fargate worker. No runnable
alignment jobs and no active lease means zero worker containers; runnable work
means at most one worker, processing sequentially (amended 2026-12-23: at most
`bookWorkerLimit` workers, see "Configurable alignment worker limit"). This supersedes the earlier
always-on minimum of one. Use durable job/lease state and serverless wake/recovery,
not SQS depth alone, because the worker acknowledges messages before completion.
Protect active tasks from scale-in, drain safely before deployment and ensure
rollback cannot restore idle compute. Apply a single alignment concurrency limit
across enabled entry points. See the [deployment plan](../docs/DOTNET_AWS_DEPLOYMENT_PLAN.md).

Implementation choices: one actuator only — a Lambda with reserved concurrency 1
sets the ECS desired count, with no Application Auto Scaling target, so two
controllers can never disagree. Its state (idle debounce, failed launches, pause)
lives in a control item in the jobs table with a revision check. The operator
one-shot Step Functions workflow is closed to new jobs in operator mode rather
than sharing an admission counter; reopening it requires a shared limit first.
Live acceptance in AWS remains a release gate.

## Shared exam package validation and administrative publication (2026-12-18)

Use Exams.Packages from the digitizer and the Exams.Admin CLI. Local pilot
imports retain SQLite WAL, staged source-linked files and immutable revisions
with atomic attempt/change records. Cloud publication validates the package
without AWS on dry-run, then uploads conditional SHA-256 checked S3 objects
and pins their versions before atomically recording the receipt and catalog
pointer. New exam IDs start inactive. Preserve the visibility of an existing
exam when publishing a new revision. Store publication receipts outside Git.

## Alignment inference and local book tooling (2026-12-18)

A single warm Stable-ts process accepts source text and audio paths and returns
raw alignment over a private subprocess channel. .NET owns word/cue validation,
subtitle exports, review status, fingerprints, batches, EPUB extraction, word
sidecars and archive writes. New batch fingerprints use core version 3 to
prevent unsafe reuse of reports from the previous orchestration pipeline.
Use C# for CI test-shard planning, simulator lifecycle and signing-profile
validation. Retain the frontend source and its release configuration outside
the server solution.

## App Store verification in .NET Billing (2026-12-17)

The .NET Billing service replaces the official Python SDK with a C# verifier
using reviewed, packaged Apple roots and Bouncy Castle's OCSP implementation.
Validate ES256 JWS, the StoreKit and Apple intermediate certificate extensions,
the app identity and environment, and each non-root certificate's online status.
Require an authorized responder, a matching certificate ID and a fresh signed
response. Cache successful status for at most 15 minutes within OCSP expiry.
Retry unavailable responders via the existing service and queue behavior.

Keep the existing DynamoDB keys, account ownership conditions and webhook
payload boundaries. Use a separate Billing Lambda artifact. Confirm the
packaged DER root hashes before publication and retain credentials in
Secrets Manager.

## Local production control server in .NET (2026-12-18)

Run Cloud Control as an ASP.NET Core loopback server, with token and origin
checks for mutations. Inspect the selected AWS project through the AWS CLI.
Store the configuration, release plan and operation history in the existing
owner-only directory. Verify the CI tag, project, assembly and configuration
before an explicitly confirmed deployment. Test the live routing logic
locally against a simulated AWS CLI and isolated state directory.

## Exam authoring evidence in .NET (2026-12-17)

Use the C# Exam Digitizer for source selection, package validation and publication,
presentation checks, local preview and listening evidence. Run Poppler for PDF
layout text and raster pages while retaining the original archive hashes and
physical page references. New evidence uses Poppler's metrics and output bytes.
Keep existing package revisions readable. Use the same verified source text and
original recording coordinates when finding and validating listening occurrences.

## C# orchestration for the audio worker (2026-12-17)

Use the self-contained Linux x86_64 .NET executable as the image entrypoint.
It dispatches book queue jobs, individual alignment attempts and benchmark
measurements. Prepare and validate audio, call Stable-ts through the local
aligner, and manage job state, output versions and catalog publication in C#.
Use the image's pinned base checkpoint. Keep the two worker contract labels
bound to the actual executable and startup command during release preparation.
Benchmark tasks run the image's bundled measurement code and fetch the hashed
audio and transcript from the dedicated evidence bucket.

## Lambda packaging and CDK after the .NET 11 migration (2026-12-17)

Use the Amazon Linux 2023 custom runtime for .NET 11 ZIP functions. The
Linux x86_64 ZIP includes the patched self-contained runtime, app-local ICU and
an executable bootstrap. Retain the Lambda ZIP package type and resource paths.
Rebuild artifacts when updating the runtime patch.

Use the C# CDK app for exam web, cloud subscriptions, operator cloud, alignment
and benchmark. Keep the CDK CLI in the existing npm directory for operator use.
Validate resource logical IDs, properties and outputs through offline synthesis.
Use archived release sources for the preparation of previously verified tags.

Submit and reconcile Translation and exam assessments through the C# cloud
handlers. Preserve request and quota keys and the atomic admission and
settlement conditions. Store assessment provenance alongside the result so
the exam grade can be persisted if an earlier attempt to save it failed.

## .NET solution and local exam speech inference (2026-12-17)

Use the root solution and .NET 11 SDK for backend, infrastructure, tools and tests.
Keep Stable-ts/PyTorch for local forced alignment and the rough exam transcription
that produces word timestamps for anchor search. The C# exam transcriber owns
process invocation, batch coordination, validation, provenance, retries and
artifact publication. Both recognition modes use the same local inference module.
Keep the existing source-bound artifact and cache formats.

The exam web stack retains its construct paths, logical IDs and regional configuration.
Verify the C# synthesis against the corresponding TypeScript template before
switching the stack entry point.

## Separate native presentation acceptance from source evidence and publication (2026-12-08)

Original PDFs remain immutable evidence, not the default presentation of active tasks.
Native revisions must preserve complete task-specific content, solved examples, answer
alphabets/capacities, official keys and scores. Crop genuine illustrations from their source
pages and bind them to the corresponding responses; never replace adjacent-task page text
with a single uncurated paragraph and call it complete.

The optional digitizer `--require-native` gate checks structural presentation debt and
compatibility with existing client controls. Passing it does not establish semantic review,
audio quality, import eligibility or cloud publication. Automatic numbered-gap conversion
requires a bijection between printed labels and response IDs and reversible text substitution;
its output stays a candidate until source review. Keep per-exam review and resumable progress
outside Git, and create new packages rather than changing prior revisions or attempts.

Use optional `underlined_texts` for multiple source fragments while retaining the existing
single-string `underlined_text`. A mixed inline passage renders a choice control only for
`single_choice` items and a text input for typed response items. Printed labels, original
response IDs and score behavior remain authoritative across these presentation changes.


## Protected exam credentials and recoverable identity failures (2026-11-20)

Keep operator credentials protected with WhenUnlockedThisDeviceOnly. Do not loosen
Keychain accessibility to make background exam polling succeed. Only poll identity
while foregrounded with protected data available; defer locked synchronization while
retaining local attempts and deadline/checkpoint handling.
Temporary Keychain failures do not imply logout and must not discard loaded progress.
Make editing unavailable until the current identity is verified; definitive sign-out
or account invalidation clears in-memory owner data while retaining scoped files.
Keep authentication banners independent of unrelated operation/storage failures so
successful revalidation clears only the resolved authentication issue. Log only the
Keychain operation and numeric OSStatus for device diagnosis, never session values.

## Single-exam refinement and explicit cloud visibility (2026-11-20)

Keep only adult B1 January 2021 visible while refining the complete interactive
experience, then extend the accepted design to other examinations. Preserve all
other prepared/published content. Availability is mutable catalog metadata, separate
from immutable exam revisions and owner attempts: only boolean active=true is visible.
New publications start inactive and revisions preserve the current state using
conditional writes so concurrent deactivation cannot be undone by publication.
Inactive exams cannot provide new material, signed downloads or new attempts through
the student API. Existing attempts can still synchronize and be graded from pinned
revisions. Activation is an administrator SDK/CLI action with no student HTTP route.

## Native interactive listening and catalog grouping (2026-11-20)

Group the native exam catalog by CEFR level, then audience, with latest sessions first
and title/level/session search. Use adaptive cards across phone and tablet sizes.
Listening uses one selected task with persistent progress and per-task answer counts.
Changing tasks pauses training audio without interrupting exam-mode full-recording playback.
Use statement answer buttons and numeric speaker chips for source-declared integer-token
matching, enforcing slot limits and retaining the original numeric response contract.
Curate the January 2021 adult B1 listening section into complete JSON questions and
examples; omit PDF links in listening task headers. Link source illustration rectangles
to the corresponding item and crop only those images from the verified original PDF.
Transmit public input slot limits so the client can enforce source answer counts.
Existing source illustrations in other material still require
source-specific conversion and must not be silently dropped or replaced with invented text.
Keep former packages immutable. Content curation requires a new data revision published
separately from the native app and student projection code; never rewrite old attempts.

## Select simulator coverage from iOS inputs (2026-11-20)

For pull requests and main pushes, run simulator unit tests only when the diff changes
iOS application/project inputs, Swift unit/UI tests or the iOS execution script.
Keep existing main-targeting iOS PR UI coverage. Documentation, backend and server
tooling changes skip simulator jobs while retaining backend contracts and device
Release compilation. Explicit manual/reusable runs retain unit coverage. Fail on
missing selection and require intentional skipped/success statuses in the final gate.
Verified release tags still require the complete successful main workflow.

## Incomplete required examination recordings (2026-11-20)

Withhold the entire examination from the cloud catalog when its official recording
for an interactive listening module is incomplete. Do not publish only its reading
and grammar modules, invent missing speech, or silently replace the official source.
Keep the complete available source documents, extracted structure, keys and diagnostic
evidence locally until a complete recording is available. This gate does not activate
writing or require missing speaking material for the currently supported three modules.

## Cloud exams and independently published source data (2026-11-19)

Keep real examination profiles, full JSON, originals, keys, audio and review evidence outside
Git in ExamSources. Commit code/schema and synthetic test material. Previously tracked pilot
profiles leave the current tree; do not rewrite shared history.

Use private versioned S3 for immutable full packages and DynamoDB for small catalog pointers,
revision descriptors, owner-keyed attempts and idempotency records. Pin objects by VersionId,
size and checksum. Publish new revision/catalog/receipt in one conditional transaction only
after complete local and S3 verification. Administrative AWS SDK import is distinct from code
deployment and unavailable to student HTTP callers. Never fall back to Lambda disk SQLite.

Expose authenticated student projections without keys or private rubrics and sign only PDF/audio
sources. Preserve signed URLs and never forward API bearer credentials to object storage.
Render source-page illustration blocks from the already verified local PDF rather than
substituting generated imagery or fetching arbitrary image URLs.
Manual-review fields remain pending independently of AI fields in the same task. Never send
them through paid inference merely because a section has an unknown total; use explicit result
statuses and source task IDs to select AI work.
Use the existing translation identity/provider routes for source-bound AI task assessments;
derive contracts from actual bounded free-text items, including declared grouped rules,
rather than fixed grammar task numbers. Preserve declared numeric or letter token alphabets.
Writing remains stored and inactive. Machine alignment/review flags are not human acceptance.

Retain the local JSON-driven authoring web UI in source control as the foundation for a future
web client, with a separate backend transport. Its full-key local mode must not become the
public student entry point. Cloud deployment and authenticated acceptance are later operations.

## Archive preparation does not publish inferred examinations (2026-11-18)

Separate source inventory, PDF extraction, rough ASR, semantic curation, occurrence alignment
and validated package publication. Keep the batch inventory immutable and bind every stage
to original URLs/hashes. Publish completed stage directories atomically, verify caches before
reuse, and retain corrupt/failed evidence instead of overwriting it as a success. Run PDF
rendering in separate processes and reuse one local recognition model sequentially.

Rough recognition may omit passages even after producing valid output. Recover anchors only
from actual original-audio crops with original bounds, offsets, hashes and portable raw
evidence. Do not fabricate reference text or timing. Typo/split-word matching retains the
full-anchor threshold and exact occurrence/order/bounds checks. Machine alignment does not
constitute human listening acceptance. Preserve acoustic and source-rubric review flags.

An existing task number is not evidence that another exam shares June's ambiguity or scoring.
Build assessment notes from the actual annotated rubric and retain per-exam counts/slots.
Keep review-relative image paths so pages from different PDFs cannot overwrite each other.
Writing images/alternatives and unavailable oral material remain source-linked future data.

## Native exam persistence and execution boundaries (2026-11-18)

Use a dedicated Exams tab and keep exam packages/audio separate from book imports.
Persist local answers and their outbox atomically as account/provider-scoped files.
Synchronize immutable revision-pinned attempts with optimistic versions, idempotent change
IDs and explicit device takeover. Preserve local drafts on conflicts; never silently replace
an answer or advance a recording by choosing the largest cursor from multiple devices.

The first runnable backend uses explicitly configured durable SQLite plus immutable files.
Package staging is invisible until atomic publication. Active student projections whitelist
presentation fields and exclude keys/rubrics; objective grading loads server-owned content.
No implicit ephemeral Lambda storage is introduced. Production storage/file delivery and
deployment remain separate from this local implementation.

Exam deadlines are wall-clock deadlines that survive background/restart. Server expiry
retains already synchronized answers; late offline edits remain visible local conflicts,
rather than trusting unverifiable device timestamps or losing them silently.

Reuse translation provider settings, personal key store/HTTP transport and subscription
admission/recovery for assessment. Compile source-bound official task contracts on the server
after submission. Personal-key results have explicit client provenance; server execution
has separate provenance. Persist personal submission intent before external POST, retain
unknown outcomes, and recover subscription results without a duplicate inference.
The structured result is only integer score_units and rationale, with task bounds/25-unit
steps. Do not infer per-item scores from rationale. The authoring web preview remains a stub.

## Source-linked exam packages and pending AI assessment (2026-11-17)

Use versioned JSON import packages compiled from reviewed per-exam profiles and immutable
official PDF/audio originals. Keep source URLs, SHA-256, physical PDF pages, full module/task
structure, worked examples, alternative sets and partial-credit rubrics. Reusable extraction
does not imply automatic semantic conversion of arbitrary PDFs. Validate identities, references,
score totals and source hashes before emitting an import. Preserve missing original modules
explicitly instead of fabricating content. Keep existing content revisions for old attempts.

Evaluate objective answers deterministically from official keys. Listening V uses numeric token
membership, deduplication, original slot limits and proportional points per correct token;
it needs no AI. Grammar V/VI's free formulations and partial-credit evaluation are AI stubs
with strict source-bound score/rationale contracts: pending awards and nonfinal totals
are null; separately report known objective points. Do not invent rubric interpretation,
writing subtask weights, correctness explanations or final pass/fail. The local simulation
contains keys for review and is not a production student delivery boundary.

Locate actual audio occurrences before forced alignment because printed transcripts omit
repetitions/instructions. Bind cached ASR, reference text and derived timings to original hashes.
Store occurrences relative to the full original MP3, preserve machine-review flags and distinguish
word-timing validity from acoustic correctness. Original full playback remains available.

Present only listening, reading and grammar in the initial interface; retain writing in JSON.
Use PDF-like tables and inline fields/visible word choices driven by presentation metadata.
Keep original A–H answer identities when displaying reading IV with user-requested codes 1–8.
Choose training or exam before starting. Training permits bounded task playback controls;
exam plays the complete original recording once without manual pause or seek, resuming the
same attempt from its persisted cursor after interruption. The implementation plan requires
local-first answer/result persistence and backend synchronization between devices; those
native/backend features are planned, not implemented by the local prototype.
The native entry point is a separate Exams tab. Reading/grammar exam-mode timers automatically
submit on expiry. Resume after forced audio interruption and cross-device synchronization are
accepted requirements; they are not reopened by the remaining implementation-plan choices.

## Optional source resources in strict book packages (2026-11-17)

Recognize exactly two optional root-level supplements alongside manifest-referenced media
and covers: provenance.json (up to 2,000,000 bytes) and source.epub (up to 10,000,000 bytes).
Keep their names and limits in BookPackageSupplement and use that contract for both strict
file admission and extraction. Check resource limits before processing audio and retain
the original bytes through staging, review and library commit. Other unreferenced files,
including nested lookalike names, remain invalid. Do not discard attribution/source files
or relax strict checking for the whole archive to make catalog imports pass.

## Catalog navigation owns one stable typed path (2026-11-17)

The catalog tab owns one NavigationStack path of CatalogRoute values: requests, genre ID
and book ID. Register destinations at the stack root outside lazy content. Resolve book
metadata from the current catalog or saved import request; status updates must not define
route identity. Use this path consistently for catalog screens, including links from the
requests list and collections, so a value push does not discard a view-based destination.

## Catalog metadata freshness and first display (2026-11-17)

Keep a versioned, API-scoped metadata snapshot in the iOS caches directory. Show it before
network refresh and consider each of provider catalog and ready-library metadata fresh for
one hour. Explicit refresh bypasses freshness. Fetch those two sources independently.
On a first load, expose pages progressively; when refreshing a saved catalog, retain the
complete old list until all pages succeed. Only complete source responses update disk cache
and freshness; errors preserve the previous complete data. An empty successful response is
valid and removes old books. Metadata is shared, contains no tokens or signed artifact URLs,
and does not authorize imports/downloads. User import requests and progress stay separate.
This is client caching over the existing authenticated cursor API, with no server changes.

## Pre-release compatibility policy (2026-11-17)

The app has not been published in the App Store. Record the first publication date
explicitly and separately; builds, tags, TestFlight distribution and backend deployments
do not establish that milestone. Until publication is recorded, breaking changes are
acceptable throughout the project. Prefer root-cause fixes and coherent redesigns,
removing obsolete code rather than adding temporary workarounds, compatibility layers
for old test versions, or migrations solely to preserve pre-release behavior.

## Strict sentence boundaries and yellow-word markers (2026-11-15)

Supersede linguistic sentence grouping for automatic book translation with explicit
sentence-ending punctuation. Keep punctuation clusters/closing quotes together,
preserve source UTF-16 ranges across cue/page breaks, and use only the one sentence
as both selected text and request context. A stored anchor is reusable only when
its range exactly matches a current strict sentence; do not erase the cache or
studied vocabulary to retire coarse legacy anchors.

Supersede whole-sentence dotted decoration with the intersection of successful
sentence ranges and currently highlighted new-word ranges. Draw dots using exact
glyph ranges, without extending through whitespace or to a line's edge. Markers
disappear together with yellow highlighting after a page visit; the persisted
translation and whole-sentence tap action remain available in both layouts.

## Digest-bound worker compatibility before book deployment (2026-11-15)

Treat ECR existence and old pilot benchmark evidence as insufficient for the book queue service.
Require the pinned image's configuration to declare book-queue-v1, the supported entrypoint,
Linux/amd64 and its source revision. Read only the small config blob, validate its digest/size,
refuse redirects and non-Regional S3 hosts, and resolve an OCI index to its single amd64 image.
Recheck on deploy, including plans prepared before this guard; reject before consuming the plan
or invoking CDK. Check actual exported release features so legacy-only rollback remains possible.

The normal builder stamps those labels and tests entrypoint dispatch/imports offline before
publishing from clean source. This is a compatibility contract for the trusted project builder,
not image signing or acoustic/cost acceptance. Real measurements remain bound to the exact digest.
No image publication, IAM grant or AWS retry follows from a successful read-only check.

## Automatic sentence translation storage and lifecycle (2026-11-14)

Implement the agreed book-page specification below in both local readers. Keep
the per-book opt-in only in process memory, independent of the existing saved
layout/highlighting preferences. Move those controls into a 44-point minimum top
strip, keeping resource/synchronization actions in the overflow menu. YouTube
retains its existing reader controls and does not start automatic translation.

Use language-aware sentence tokenization over original text and snapshot new forms
before enqueuing any sentence on page entry. Run one serial reader worker through
the existing provider route with an empty word-explanation list. Sentence
detection reflows timed cue breaks without changing original UTF-16
offsets or submitted text, so one sentence can span cues and pages. Phrase-only
requests accept the existing 1400-unit context bound and 2800-unit translations;
ordinary contextual analysis keeps 256/512-unit bounds. Never truncate a sentence.
The shared backend contract must be released before its extended bounds work
through the cloud; admission/time/output-token policies remain server-controlled.

Use separate SwiftData cache and anchor models. Cache keys hash the canonical
language pair and case-folded submitted string without changing punctuation or
whitespace. Anchors include local book identity, text scope, whole-document digest
and UTF-16 range, so replacement text cannot inherit stale offsets. Save cache,
anchor and studied vocabulary in one main-context transaction, then publish the
knowledge revision. Keep a visit-specific set of highlighted forms until leaving.
The cache/anchors are local persistent data and are not added to portable backups.

Reject blocked manual swipes before the pager moves, and apply the same check to
buttons/cross-page selection. Do not block audio following: queued jobs retain
their own document identity. Turning off cancels the queue and changes its
generation; late results cannot write. Retain committed translations independently
of the dictionary and toggle. Shared TextKit drawing/hit testing also supports
saved dotted underlines in vertical layout, where new automatic work is disabled.
Long press remains selection; a normal tap opens a ready preview and an explicit
save inserts the whole sentence without another request. No live deployment or
provider request is required to verify the local lifecycle.

## Cloud Control diagnostics and explicit manual API calls (2026-11-14)

Keep diagnostics in the existing loopback Cloud Control server. Discover allowed resources from
the selected project's CloudFormation stacks, plus the retained library/CDK stacks; expose bounded
read pages with collection times, partial coverage and access failures. Cache Cost Explorer and
keep its project-wide AWS costs separate from plan credits and direct OpenAI spending. Derive
alignment metrics from retained records without treating missing durations/history as zero.

Serve pinned Swagger UI locally and relay explicit manual requests to the selected deployed API
to avoid changing production CORS. Do not persist bearer authorization or retry submissions.
Summarize actual prepared/current template changes alongside the full CDK diff and preserve
the existing verified-release/deploy authorization flow. Mark stale plans invalid and distinguish
candidate metadata from actual prepared template changes. Cache reads per configuration and
show denied/partial data explicitly. SDK/HTTP tests and a clearly labelled offline browser fixture
cover these boundaries; see docs/CLOUD_CONTROL_OBSERVABILITY.md. No automatic deployment or IAM
expansion follows diagnostics.

## Planned automatic translation for book pages (2026-11-13)

The agreed [requirements](../docs/AUTO_TRANSLATION_REQUIREMENTS.md) are a future
feature specification, not a claim about current behavior. Opt in per book for
the app session only, through a minimal-height top strip shared with new-word
highlighting and layout controls. On visible-page entry, snapshot new word forms
and translate every containing full sentence, including repeated words in other
sentences. Request phrase translation only, without word explanations.

Persist successful translations outside DictionaryEntry in a shared cache keyed
by source language, target language and case-insensitive submitted text, retaining
punctuation and whitespace. Persist source-text anchors separately from visual
page numbers so dotted clickable underlines survive reopening and repagination.
Dictionary insertion remains explicit and saves the whole sentence using the
existing result. Studied forms use existing language-global vocabulary rules;
retain the visit's yellow highlights until leaving the page, without marking the
chapter/book complete.

Block manual page turns with an explanatory popup while the current page has
unfinished translations; audio following continues. Toggle-off cancels unfinished
work and rejects its late responses, retaining already committed results and
studied words. Errors do not confer studied status or hold a completed request's
page lock. Disable automatic mode on vertical-layout entry; retain saved
underlines there only if the same text-anchor mechanism can be reused without
a separate implementation. No application or backend code changes accompany
this documentation decision.

## 2026-11-13 — Curated library identity and metadata

Use the existing catalog `id` as a permanent source identity, stored separately from the local book UUID and archive SHA-256. Source directory names must remain stable on republishing. Check this identity both in the catalog UI and at import commit. Migrate old imports only on exact normalized-text/ordered-track matches, never by title; preserve existing duplicate copies and all reading data. Deletion removes the local association and allows a fresh import. Library backup carries the optional source ID and remains compatible with old documents.

Share the main library's cover presentation while omitting local reading statistics in the S3 catalog. Maintain author names, short localized biographies and provenance URLs as reviewed editorial metadata. Bundle metadata for the initial nine books to support older API catalogs; allow optional API metadata to override it. Reuse existing generic covers because the source ZIPs have no artwork. Publication derives chapter counts and content fingerprints from the actual package. No runtime web scraping or additional public S3 access is introduced.

## Durable queue-only cloud book alignment (2026-11-13)

Build the final bounded input ZIP on iOS from audio/audio ZIP and TXT/EPUB; use the existing
server EPUB extractor, with no PDF/DOCX conversion. Keep upload confirmation separate from
queue submission. Pin S3 version, bytes and SHA-256; never accept client-owned identity or
arbitrary S3 pointers. Authenticated private requests currently belong to server owner `system`.
Use owner-keyed DynamoDB records/history as authority, stream outbox plus a sparse scheduled
recovery index, standard SQS deliveries, and conditional fenced worker leases. Acknowledge SQS
only after durable claim; heartbeat/recovery makes compute independent of message visibility.

Start with one serial Fargate service. Keep max workers at one and prepare queue-driven scale-out
for later capacity measurement; there is currently idle worker cost and no automatic scale-in.
Join numerically ordered input tracks into one timeline because the existing batch aligner needs
preverified per-track text ranges, which the two-file workflow does not supply. Publish one-track
book packages with SRT and actual word timing sidecars. Apply the 100 MB ZIP admission limit
independently in client/API/worker, without the legacy five-minute duration restriction. Retain
safe expanded-input, text, cue and word validation bounds. Keep S3 artifacts 30 days and database
history persistently; persist local drafts outside exported backups and restore fresh API status.

Remove legacy operator alignment HTTP routes while retaining their resources during migration.
The old pilot benchmark remains historical evidence, not long-book quality acceptance. Rebuild the
immutable image and deploy through normal verified releases; no deployment is part of this change.
See [cloud book alignment](../docs/CLOUD_BOOK_ALIGNMENT.md).

## Explicit per-request inference settings and honest route labels (2026-11-13)

Supersede fixed operator GPT-5 mini/minimal and subscription policy-model selection when a
client supplies settings. Keep schema version 1 compatible with old clients by accepting either
both model/reasoning_effort or neither. Omitted settings use the existing assembly defaults.
Reject arbitrary models, unsupported model/effort pairs and client-supplied budget fields before
admission. The allowlist mirrors the app's model choices. Persist the selected pair in subscription
request records so workers never reread changed client settings. Include the allowlist in the
effective subscription policy version; older queued policy versions retain cancellation behavior.

Models/reasoning participate in canonical payload/idempotency fingerprints. A changed pair is a
different user intent; reusing the same key with changed settings conflicts. Unknown submissions
are never automatically retried. Before creating a settings-bearing intent, detect unresolved legacy
ledger fingerprints and require explicit recovery instead of silently creating another paid intent.
Output budgets remain server-controlled (operator 2048 tokens,
18-second HTTP timeout; subscription uses its configured cap/worker timeout). High reasoning can
exhaust those bounds; return the existing failed/unknown state without silently changing model,
reasoning, retrying or claiming completion. Do not raise deployment limits implicitly.

The iOS request carries an immutable settings snapshot used by services and route labels. Show
direct personal-key OpenAI separately from the cloud backend; both send selected text externally.
Only Apple Translation is labeled on-device. Personal prompts and API keys remain outside backend
payloads. This does not connect the native private-operator translation UI or deploy the second-stage
subscription backend; it prepares consistent configured cloud requests and both server contracts.

## YouTube caption import and online playback (2026-11-11)

Keep YouTube video identity separate from local media filenames. Import available caption
text and cue times in the user's page context, including the active timedtext request when
the bare URL is insufficient. Treat this as an unofficial, recoverable integration, without
claiming universal video support. Do not persist temporary URLs, cookies or request tokens.
Use the official embedded player and its clock with the native transcript/dictionary UI;
do not download source media or fabricate word timestamps/offline dictionary audio.

Safari Share transfers bounded, validated payloads through a dedicated App Group inbox;
the main app reviews and commits them idempotently. Release requires paid-team App Group
provisioning for both identifiers. Simulator Debug enables the group; Personal Team device
Debug retains its empty entitlements and in-app URL import. No portal changes are automatic.

## Native renewable operator session for the library (2026-11-11)

The manually pasted Cognito access token cannot renew itself. Replace this temporary library UI
with a direct public-client USER_PASSWORD_AUTH login against the existing Stockholm Cognito client.
Keep the current backend token lifetimes. Store scoped access/refresh tokens and expiry in
WhenUnlockedThisDeviceOnly Keychain, never the password; verify /v1/me reports operator before
persisting. Retire the old access-only entry on successful sign-in/sign-out. Existing installs
must sign in once; no refresh token can be recovered from an access token.

Use the configured client's existing REFRESH_TOKEN_AUTH flow (rotation is not enabled on it),
refresh 60 seconds early, deduplicate overlapping refreshes and allow only one refresh/retry after
401 on read-only library requests. Do not refresh/retry 403 or model submissions. Clear credentials
on definitive refresh rejection, retain them on connectivity/service failures, and gate async
completion by session generation so logout/account changes cannot restore old credentials.
Revoke the refresh token on sign-out after clearing local state, even if the network later fails.
This introduces native private-library sign-in only; Apple/subscription identity, cloud translation
provider settings, audio UI integration and local library backups keep their existing boundaries.

## OpenAI replaces Bedrock for private inference (2026-11-11)

Supersede the regional Qwen provider selection for future operator releases. The selected AWS
project has zero model-specific Bedrock online inference quotas. Use the existing shared OpenAI
Responses provider with the app's default `gpt-5-mini`, minimal reasoning, `store: false`, strict
JSON Schema and server validation. Operator calls cap output at 2048 tokens and use an 18-second
HTTP timeout; subscription workers retain their 45-second default. Keep one paid submission,
daily admission and existing unknown-outcome/idempotency behavior; never retry historical unknown
Bedrock requests as part of this migration.

Store a server-owned OpenAI key as JSON `api_key` in Secrets Manager in eu-north-1. CDK accepts
only a complete same-project/Region ARN, grants the translation handler read access, removes
Bedrock inference permission, and does not pass the secret to audio handlers. Fetch lazily for
inference and cache in the warm process, so health/auth/audio do not depend on key retrieval.
Readiness inspects secret metadata only and cannot attest key validity, billing or live quality.
The bounded source excerpt leaves AWS for OpenAI, as on the personal-key app path; server billing
and credentials remain separate from the user's device Keychain. Audio/authentication boundaries
and the second-stage subscription assembly are unchanged. Publication stays behind verified main
CI tags and reviewed dashboard plans; this implementation is not a deployment record.

# Architectural and product decisions

## Single simulator lifecycle for unit-only CI (2026-11-09)

Run exhaustive unit discovery and execution together on the producer when the existing event/path
selector does not require UI coverage. Boot one owned simulator before compiling, overlap migration
with compilation, wait for readiness, freeze every discovered unit method and execute that exact
plan on the same device. This supersedes fresh separate discovery/execution devices only for the
unit-only path. A discovery bootstrap failure gets one new owned device without recompiling; actual
test execution occurs outside the retry handler and is never automatically repeated.

Avoid a second macOS runner, duplicate first-boot migration and artifact transport for this path.
Retain source/Xcode/architecture identity, complete target/method validation, actual-result count
checks and diagnostics. The final gate requires successful selection, combined producer and device
Release; only the unselected matrix may be skipped. UI-selected PRs retain full build-once discovery,
the unit/eight-UI-shard matrix and isolated execution devices. Full main CI remains mandatory for tags.

Motivation is measured startup cost, not weaker coverage: run 42710302925 used 128 seconds for build
and 561 seconds for initial boot/discovery before the separate unit consumer repeated simulator
startup. Local combined validation ran all 273 unit tests with no skips; hosted wall-time savings
must be measured after the change rather than promised in advance.

## Versioned backend release tags (2026-11-09)

Replace newly produced `backend-<CI run>-<12-character SHA>` names with
`v<backend/VERSION>-backend.<CI run>`, initially `v0.0.1-backend.123`. This uses a valid SemVer
prerelease identifier rather than a fourth numeric version component; the leading v is the Git-tag
convention. The core is reviewed in the tracked backend/VERSION file and is independent of iOS.
Use the CI run number instead of a separately incremented mutable counter to preserve uniqueness
across concurrent main commits and deterministic workflow reruns.

Read the core version from the exact tested commit, not the current working file. Annotate new tags
with deterministic schema-versioned JSON binding version, full commit SHA, CI run number and run URL.
A rerun must match the immutable tag object identity/annotation semantics produced by this script;
refuse moved commits, lightweight tags or changed metadata. Publication still requires successful
main-push CI from this repository; no extra deployment or weakened gate follows naming changes.

The dashboard fetches new and legacy tag namespaces without forcing changes, checks annotation
against the tagged version file and GitHub's successful main CI identity, and preserves operator-mode
compatibility filtering. Keep reading/verifying legacy SHA-suffixed tags for rollback; never rename,
move or delete them. This supersedes only the earlier tag naming choice, not source verification,
plan review, release concurrency or rollback/data-restore boundaries.

## Operator publication implementation (2026-11-09)

Implement the first stage as separate Operator/OperatorAlignment stacks selected explicitly in the
local control panel; never infer it from incomplete Apple configuration or reinterpret an older tag.
Preparation archives only a verified main CI release, builds an Apple-free hash-locked asset, freezes
actual Stockholm AZ metadata, verifies templates/JWT boundaries and preserves the existing reviewed,
expiring, single-use deployment plan. Stage/membership changes cannot omit already installed stacks.

Use a console-created named Cognito operator with password/SRP auth and no signup/OAuth redirect or
implicit flow. Require gateway JWT issuer/client/access token/scope and a live matching GetUser;
permanently pin the subject on first valid login so recreating the username cannot adopt old data.
Native password UI is outside this backend release; a local helper completes the initial challenge
and saves only an expiring access token in an exclusive mode-600 file for real API tests.

Use one regional Qwen3 Converse submission with an 18-second read timeout, 2048-token output cap,
no SDK retries and a 28-second Lambda. DynamoDB atomically admits the daily request and records its
idempotency boundary first. A known result is replayed; a late running/uncertain request remains
unknown and is never automatically re-submitted. Enforce 24-hour result/key lifetime and omit source
text and backups. Provider JSON is server-validated: Bedrock's potentially 90-second first-schema
compilation is incompatible with this synchronous HTTP API and is not enabled in this path. Do not
repair malformed output with another paid call. Monthly subscription accounting stays in stage two.

Reuse the alignment service through a per-invocation operator adapter, not by mutating a shared
Lambda global or exposing an anonymous creation route. Keep the image-matched actual measurement
gate and all admission/cancellation/expiry controls. Real readiness inspects identity, bootstrap,
model-access metadata, ECR image and measurement report; it never provisions roles, publishes an
image, or claims that metadata authorization proves successful inference. Worker publishing is an
explicit helper action; temporary Docker credentials and a narrow context exclude local secrets.

## Private operator backend before Apple subscriptions (2026-11-09)

Supersede the Apple-first rollout order with [two stages](../docs/CLOUD_ROLLOUT.md). Stage one targets
a single manually created Cognito username/password operator, JWT-protected API Gateway routes,
direct translation/explanation calls, authenticated audio alignment and real monitoring. The
operator may use all application features; this does not grant administrator AWS runtime permissions.
Enforce the configured subject so adding another pool user cannot grant operator access.

Remove SQS from the planned stage-one inference path; keep minimal durable idempotency/result
records and no automatic paid resubmission after unknown outcomes. Fit direct execution below the
HTTP API's 30-second limit; the existing 45-second provider timeout must change. Long alignment
continues through Step Functions/Fargate, private S3 and DynamoDB, with image/measurement gates.
Retain global cost/concurrency controls without subscription quotas.

Stage two adds Apple, purchases, webhooks, customer ownership/isolation, entitlement/allowance
accounting and paid-service recovery. Explicitly migrate ownership and keep operator authority
separate. Existing subscription assemblies remain unchanged until stage-one implementation; this
decision does not claim deployment. The operator subsequently selected Bedrock and the stage-one
default is Qwen3 235B A22B Instruct 2507 (`qwen.qwen3-235b-a22b-2507-v1:0`) with regional Converse
in eu-north-1. Polish/Russian language support, structured JSON and regional on-demand availability
motivate this choice; measured task quality/latency remain unverified. Read-only access checks pass,
but the first Converse attempt was rejected while AWS verifies the project. Verify schema, language,
latency and cost after that clears; do not use EU/global routing to bypass this condition.

## Restore arm64 after unsuccessful Intel trial (2026-11-02)

The higher-memory Intel runner booted its simulator but failed both 240-second unit-discovery
attempts on main; UI discovery on PR #77 also timed out and the producer exhausted its job budget.
Restore the previously working standard macos-26 arm64 producer/consumer architecture. This
supersedes the earlier Intel-headroom decision, without claiming a proven low-level simulator cause.
Retain eight smaller UI groups, the 25-minute execution budget, strict coverage checks and the new
path-scoped UI policy. Failed main discovery must still block verified tags.

## Commit-scoped release CI concurrency (2026-11-02)

Main push CI must survive subsequent merges so each verified revision can receive its immutable tag.
Use event/SHA-scoped groups for non-PR runs and cancel-in-progress only for PR updates, which retain
a ref-scoped group. Include the event in the key so manual runs cannot displace push verification.
Distinct main SHAs never share a group, avoiding both active cancellation and pending-run replacement.
Runner capacity may queue jobs; a tag still requires full successful push CI. Failed/cancelled runs
remain untagged; preserve the existing idempotent tag script and no automatic deployment behavior.

## Path-scoped UI coverage (2026-11-02)

The operator narrows PR-only UI coverage to PRs targeting main that actually change iOS inputs.
App sources/resources, UI scenarios, app project/workspace/dependency configuration and bootstrap
require all UI groups. Documentation, backend, infrastructure, agent rules, CI tooling and unit-only
changes do not. This supersedes running UI on every PR into main; main/manual/reusable runs still
omit UI and require backend, all unit tests and device Release.

Use a dedicated selection job and a full-history merge-base Git diff of PR event base/head SHAs.
This excludes unrelated main changes, supports forks, avoids API file-list limits and treats renames
as removal plus addition so moves out of App still require UI. NUL-delimited paths preserve spaces
and unusual file names. Invalid refs/history fail the selection job and the strict aggregate; do not
silently return false on lookup errors. The existing producer emits only the selected test matrix.

## Hosted XCTest resource and fixture budgets (2026-11-02)

Four UI groups still exhausted their 20-minute hosted job limit after cold simulator/Xcode startup;
one first AUT launch also timed out. Split the exhaustive PR UI assignment into eight 7–8-case groups
and budget 25 minutes per execution job, including startup and diagnostics. Standard Intel macOS
runners provide 14 GB RAM versus the previous standard arm64 runner's 7 GB; use matching Intel
producer/consumers with Xcode 26.6 and retain artifact architecture checks. This is resource headroom,
not a demonstrated memory-exhaustion diagnosis or guaranteed wall-time improvement. Limited runner
concurrency may queue groups in waves. Preserve failures and prohibit automatic actual-test retries.

The screen-awake integration fixture must outlast intermediate state assertions on slow simulators;
use sixty seconds and seek explicitly to its final 50 ms to test natural completion. Wait for chapter
rows after opening the picker before tapping. Neither change relaxes playback/reset assertions or
changes application behavior. UI remains PR-to-main only; main/backend/unit/Release tagging policy
supersedes older all-UI-on-main documentation.

## Document-picker regression scope (2026-11-02)

Identify the system file dialog's cancellation action through the navigation bar containing Cancel
and More, distinguishing it from covered import forms without depending on a Browse-only internal
container identifier. Hosted snapshots show Recents and Browse use different container hierarchies.
Exercise both tabs explicitly in the media/subtitle regression and retain opening, cancellation and
return-to-form assertions. This changes no CI event policy or application import behavior.

## UI tests before merge, unit/Release checks after merge (2026-11-02)

At the operator's request, UI tests run only for pull requests targeting main. This supersedes the
previous requirement to rerun the UI suite in main push CI before creating a release tag. Main push,
manual and reusable workflows still require backend contracts, all unit tests and device Release.

Select the matrix during planning: PRs into main discover unit/UI bundles and assign every method;
other events use explicit unit-only discovery and produce only the unit shard. Do not boot the UI
runner merely to enumerate cases on main. The same strict aggregate requires every selected job to
succeed, preserving failure/cancellation handling and the existing successful-main-push tag guard.
The UI test products may still compile with the shared build. No manual tags or automatic deployments.

## Isolated simulator discovery (2026-11-02)

Observed on GitHub: Xcode's enumeration command exited zero after testmanagerd lost the UI runner,
returning unit methods and a UI target placeholder. Reject partial discovery regardless of exit code.
Boot a fresh owned simulator to readiness for each separately enumerated target and execution shard.
Allow up to 600 seconds for first-boot system migration, separately from XCTest discovery. A readiness
timeout fails directly, since a new device repeats migration. Retry only an XCTest discovery
infrastructure bootstrap loss/timeout after readiness once on a fresh device; this phase runs
no test methods. Do not retry actual tests or ignore unknown errors/disabled cases. Preserve per-attempt
diagnostics and invalidate stale plans so failed discovery cannot reuse old coverage. Keep explicitly
selected user simulators intact and retain the full CI gate for verified tags.

For progress-persistence UI scenarios, use the exact +10-second transport action before asserting
a saved timestamp. XCTest normalized slider drags are approximate (hosted evidence: 11.182 seconds
after a 0.5 drag); that approximation must not be mistaken for a persistence failure.

Legacy media/transcript import uses one form-level fileImporter with explicit selected file kind,
matching the main book importer, rather than competing presentation modifiers on child buttons.
The UI regression opens and cancels both choices in one form. Observe asynchronous UI state after
deleting dictionary entries before asserting disappearance, empty-section text and updated totals.

## Build-once XCTest sharding (2026-11-01)

The full sequential iOS suite exceeded the 30-minute CI job limit and stale reader/settings assertions
also failed. Split actual discovered XCTest methods across independent machines instead of merely
increasing the monolithic timeout or weakening release gates. Build host-architecture test products
once; freeze exhaustive unit/UI assignments and bind them to commit, Xcode build and architecture.
Preserve executable/symlink metadata in a tar artifact and use test-without-building. Unit runs in one
shard, UI methods round-robin over four; device Release builds independently.

Retain the old `Build and test` required-check name as an always-evaluated aggregate that fails on any
failed/skipped/cancelled prerequisite. Tagging still waits for complete main CI success. Per-test time
limits, exact result counts and per-shard xcresults make hangs/coverage gaps visible; do not retry or
quarantine failures automatically. Keep local `scripts/test.sh` and add the portable CI helper/runbook.

## Stockholm deployment target (2026-11-01)

The operator confirms `eu-north-1` (Stockholm) as the target for this account; this supersedes the
earlier Frankfurt assumption in the original plan. CLI reads succeed in Stockholm while Frankfurt
CloudFormation reads receive an organization-policy deny. This does not establish all deployment
permissions; continue permission/bootstrap/secret acceptance in the selected region.

Use a shared CDK region constant and matching dashboard guards for assemblies, Secrets Manager ARNs
and regional API Gateway endpoints. Reject other regions rather than silently mixing resources.
Region changes affect future assemblies; they never migrate existing data/resources. Review fresh
Stockholm ECR/secret/bootstrap configuration and regional alignment cost/runtime evidence before launch.

Stockholm CloudFormation rejects `AWS::Budgets::Budget` (confirmed by read-only ValidateTemplate).
Keep account-level budget notifications as a separate billing-administrator prerequisite instead of
placing an unsupported global billing resource in regional stacks. Do not silently create a second
region's stack or change organization policies. Existing regional caps, quotas and operational alarms
remain; no budget/resource is created, removed or migrated by this code change.

## Local AWS release control (2026-11-01)

The initial decision used a Python loopback operator panel with named AWS profiles. The 2026-12-18 decision replaces its server with ASP.NET Core while retaining the local-only access model. Verify STS account, explicit Stockholm prod
environment and exact verified-main CI tags. A separate workflow_run tagger runs only after successful
main push CI, keeping its write permission outside the reusable read-only CI/publishing workflow.

Prepare an immutable local cloud assembly from tagged source plus copied reviewed operator files;
review its diff, then manually confirm its account/tag before deploying that same assembly. Plans are
single-use, expire after one hour and bind configuration, files and current CloudFormation baseline.
Record release/commit/operation in stack tags. Serialize local operations, block observed remote
updates and surviving interrupted child processes; this is not a distributed deployment lock.

Rollback means another reviewed deployment of an older verified code tag with current environment
configuration. It never restores tables, reverses transactions or guarantees old/new schema compatibility.
Do not automate rollback on smoke failure: multi-stack updates can be partial and data recovery is a
separate coordinated runbook action. Do not bootstrap or delete AWS stacks from this panel.

Separate infrastructure/alarms from actual API coverage. Smoke probes never submit valid inference;
missing authenticated fixtures mean incomplete coverage. Explicitly confirmed inference tests persist
keys before POST, recover lost replies by key and replay only known success. No automatic paid probes,
production CI probes, user creation or purchase lifecycle tests are introduced.

## Chapter-wide selection on paginated text (2026-11-01)

Paginated readers own selection as a UTF-16 range in the entire chapter, independently of individual UITextViews. Disable native per-page selection and overlay highlight rectangles, two draggable/adjustable handles and a compact action toolbar. Map caret positions through each page's original character range; retain the fixed endpoint while the moving endpoint crosses pages or reverses direction. Tokenize only a bounded neighborhood around the moving handle to avoid whole-chapter work per drag frame.

Holding within 30 points of a horizontal edge for 0.55 seconds advances the retained native page controller without recreating the selection. The timer runs in common run-loop modes during touch tracking; transitions are serialized and can repeat while held. Pause playback and suspend following when selection begins. Actions resolve source text, context and audio against the full chapter. Clear selection/timers on reader teardown or renewed audio following; layout/document changes create a new selection owner. Vertical scrolling retains its existing native selection.

## Compact reading controls (2026-10-31)

The independent reader.text-layout preference selects pages (default) or vertical scrolling in both readers. Expose it in the ⋯ menu beside highlighting. A shared layout owner retains source-character offsets across presentation changes and forwards normal progress persistence; audio following continues to resolve the active cue. Vertical mode reuses the original selectable transcript and follow behavior, with a stable bottom Follow slot.

The book reader automatically shows synchronized text for the active track, or full text when synchronization is unavailable. No mode picker is exposed. The reading-vocabulary disclosure is removed from the reading canvas; New words highlighting is controlled from the existing ⋯ resource menu and persisted in reader.highlight-new-words across both readers. Completion percentages remain available in library/book progress, while player chrome omits them. Page navigation uses a 24-point row and book text has an 8-point bottom inset; pagination measures the same insets as rendering.

## Stable transitions and indivisible phrases (2026-10-31)

Use UIPageViewController's native scroll transition with retained current/neighbor controllers. Do not replace page roots, clear the page cache or apply a competing page jump during a transition. Defer vocabulary/highlight updates until completion; coalesce programmatic audio destinations. Cancelling a manual swipe retains the visible controller and disables audio following without an extra reset animation.

Page boundaries prefer whole timed subtitle cues (the playback/highlight unit), or whole sentences for untimed text. Move a cue that would straddle the bottom to the next page. A cue larger than an empty page occupies that page alone with vertical overflow; never silently split its audio ownership or hide the remainder. All selections retain original UTF-16 offsets.

Follow audio lives in the bottom footer again. Reserve its footer space while it is hidden; in compact height share the page-number row so toggling following cannot change page geometry or disturb a gesture/selection.

## 2026-10-31 — Explicit model reasoning configuration

Keep the existing model IDs and defaults, adding gpt-6.1-terra and gpt-6.1-sol. Full display names identify each generation. One global reasoning preference is resolved against the selected model before requests: GPT-5 mini/nano support minimal/low/medium/high; GPT-6 Luna and GPT-6.1 Terra support none/low/medium/high/xhigh/max; GPT-6.1 Sol supports low/medium/high/xhigh/max. Missing or incompatible preferences use minimal for mini/nano, none for Luna and medium for Terra/Sol, without overwriting the user's raw preference when switching models. The picker always displays the effective value.

Snapshot the effective effort for queued context requests and word explanation generation/cache keys. All three content providers and the key check send that value. Preserve 30-second/base-token limits for none/minimal; allow 120 seconds and 4,096/8,192/16,384 output tokens for low/medium/high-or-above respectively, including reasoning tokens. These remain bounded app budgets, not guarantees that every high-effort response will complete. Key checks retain their small token cap and accept an incomplete successful response as before. Backup settings gain an optional validated reasoningEffort; restoring an old backup clears the preference and uses the model default.

Compatibility references: [Terra](https://developers.openai.com/api/docs/models/gpt-6.1-terra), [Sol](https://developers.openai.com/api/docs/models/gpt-6.1-sol), [Luna](https://developers.openai.com/api/docs/models/gpt-6-luna), [GPT-5 guidance](https://developers.openai.com/api/docs/guides/latest-model?model=gpt-5). Live API access remains account-dependent and was not tested as part of this change.


## 2026-10-30 — Listening is an independent, ephemeral exercise

A separate Practice button samples without replacement up to ten audio-resolvable dictionary entries in the selected source language, including learnt entries. A nonempty saved dictionary translation is required; no elapsed cooldown is required. Missing local audio excludes an entry; fewer eligible entries produce a shorter round. Use selection audio, never the sentence mode, retaining the shared resolver's padding and manual ranges. Hide source text throughout, including system playback metadata. Generate distractors on demand from phrase/sourceLanguage/targetLanguage/dictionaryTranslation using existing cloud opt-in, key and model settings. Supply the correct translation verbatim from the dictionary, ignoring any model-supplied correct answer. Request two incorrect meanings per each of the two hardest independent semantic elements and all four A1+B1/A1+B2/A2+B1/A2+B2 combinations. Use four single-element replacements only when just one independent meaning exists. Shuffle the saved translation plus the four distractors locally; validate nonempty, distinct options. Malformed responses offer retry/skip. No saved results, level writes, checkpoint replacement, activity events or backup changes. Answer feedback stays only in memory until the next card; closing discards the round.

## Book pages and subtitle reflow (2026-10-30)

Both readers paginate text to the available viewport using the same TextKit font, spacing and margins as the selectable page. Pages turn horizontally and wrap words within their width. Pagination runs off the main actor and is rebuilt for document, viewport or font changes; playback ticks do not rebuild pages. Only the visible page and its neighbors instantiate text views.

Timed subtitle CR/LF characters are replaced one-for-one with spaces for presentation, including cue separators. This preserves original UTF-16 offsets for vocabulary, selection context and audio lookup. Subtitle boundaries do not imply literary paragraphs; untimed text retains its source paragraph breaks. Each page translates its selection range back into the full chapter before dictionary/translation actions. Audio following moves to the active cue's page, while manual page turns suspend following. Resizing keeps the current source offset, and explicit Follow audio returns to the current cue.

The 2026-10-31 transition policy supersedes the original toolbar placement of Follow audio.

## Paid cloud backend proposal (2026-10-30; not adopted)

[The paid cloud backend plan](../docs/PAID_CLOUD_BACKEND_PLAN.md) proposes shared account identity, Apple-verified subscription entitlements, server-operated AI translation with durable usage accounting, and later account-authorized alignment. It recommends independent billing/translation deployment so the existing alignment benchmark gate remains intact. Tariffs, quota periods, account recovery policy, BYOK migration and retention remain open. This is a planning reference, not a replacement for the current local-first/BYOK or anonymous alignment-test decisions, and does not authorize implementation or deployment.


## System playback ownership and reader controls (2026-10-29)

All audio uses the shared PlaybackController integration with MPNowPlayingInfoCenter and MPRemoteCommandCenter. The most recently played controller owns the app's system media session and pauses the previous owner through its coordinator. Pausing retains the session for remote resume; closing clears it only for its owner and does not deactivate another player's audio session. Register remote commands and audio interruption/route notifications once per app process, routing to a weak current owner. Book commands enter BookPlaybackController so playback intent, chapter progression and seeks stay consistent. Clip metadata and remote scrubbing use a zero-based clip timeline while the player retains source-file times. Publish actual playback rate, elapsed time, duration and human-readable book/chapter or phrase metadata. iOS controls presentation on Lock Screen, Control Center, Dynamic Island and compatible widgets; no widget extension or duplicate Live Activity is added.

A shared local reader.font-scale preference provides 75–175% text sizing in 12.5% steps in both reader implementations, composed with the system Dynamic Type size. Restyling waits for text selection to finish, keeps the visible passage when following is off and invalidates the audio-follow layout when needed. Compact-height phone layouts use a horizontal player and hide secondary vocabulary/tutorial chrome to preserve reading space; accessibility text sizes retain the vertical player. Practice reveal remains optional through a large accessible hint button and is also available by tapping the card; the translation region can hide the answer. Revealed cards display swipe direction hints alongside the existing answer buttons.

## Activity snapshots refresh explicitly (2026-10-28)

Activity renders an immutable, timestamped snapshot. It does not poll or reread the database on foreground activation, tab returns, chart selection or period/language changes. The first request loads a versioned snapshot from the app’s private Caches/Activity/statistics-v1.json; only a missing, corrupt or incompatible cache causes an initial rebuild. A native pull-to-refresh from the top of the screen explicitly fetches current data in the background and replaces the snapshot. A last-updated label and gesture hint make staleness visible. Recorded training and reading history continues to save as before.

A dedicated actor owns the source snapshot and a bounded 96-entry in-memory cache of prepared reports keyed by canonical language, normalized period start and calendar/timezone/locale. SwiftData reads, JSON decoding/writing, word deduplication, language discovery and all history aggregation stay off the main actor. Report payloads contain only scalar totals, at most 31 chart buckets (23–25 for a DST day), three level counts, ten recent phrases and a day set. The dashboard no longer observes entire book/dictionary queries or recomputes history-derived values in its body. Source-language discovery uses projected background fetches; per-word JSON key encoding and repeated language canonicalization are removed.

An explicit refresh clears prepared reports only after a successful replacement. Concurrent requests share their in-flight load; a refresh waiting on an initial disk read still performs a fresh database read. Failed refreshes retain the last usable snapshot in memory and on disk. Cache files are disposable derived data, excluded from portable backups, and write failure does not block displaying successfully read statistics. No persisted learning/history schema, metrics or backup contract changes.

## Local activity history and counting (2026-10-28)

Activity is a fourth native tab with a language filter shared with Dictionary/Practice. Unlike training availability, its selector also includes historical activity languages after source deletion. Periods use the current device calendar/timezone with Monday-based weeks. Charts show hourly reading-word buckets for a day and daily buckets for weeks/months. Comparisons use the same elapsed portion of the preceding period. The calendar marks any recorded reading, audio or phrase-level change; a streak can end yesterday while today is unfinished.

New words are distinct canonical-language/form pairs, assigned to the earliest existing reading-knowledge date; they describe completed reading, not proven recall. Phrase promotions and reaching level 4 are distinct phrase counts within the selected period. A phrase can generate multiple promotion events, shown separately, and appears in one highest-attained-level lane. Manual promotion and preview marking-known count and are disclosed. Demotions record practice activity but do not inflate advancement; undo marks its event reverted in the same save as restoring the level. No phrase history is guessed from current levels or legacy last-change timestamps.

The additive SwiftData UserActivityEvent model stores level transitions and growing per-reader-session/day time records, independently of source models so deletion retains history. Level capture shares the existing transaction save and rollback. Time samples monotonic wall time each second while a reader is foreground or its player is actually playing in the background, never playback positions or playback-rate-adjusted duration. A foreground open reader counts as reading, including ordinary pauses. Samples over five seconds or inconsistent with the wall clock are excluded as suspension/clock changes. Foreground/audio overlap counts once; midnight samples split by local day. Saves flush every fifteen seconds and at scene changes/disappearance; unexpected termination can lose the final unflushed seconds.

Library backup v1 gains optional validated activity records with stable UUIDs; time merges by maximum duration for the same session/day and undo tombstones merge by logical OR. Other identity fields must match. Old backups do not invent or clear local history. Dictionary-only backups keep their existing dictionary/reading scope. No cloud analytics or service is added.

## Book overview, progress and local cover policy (2026-10-28)

Library opens a book overview before its reader. Continue delegates to the existing reader adapters and never changes the last explicit-Play timestamp. Opening a chapter from the overview selects its saved local offset; the existing in-reader chooser still explicitly restarts a chapter. Overview progress distinguishes completion-weighted book progress from chapter saved playback position. Read/unread counts describe unique forms in completed text in this book, while new/studied counts use accumulated knowledge across its language. Saved phrases remain a separate metric; their bar represents this book’s share of saved phrases in that language, not a percentage of word mastery.

Two defaulted SwiftData strings store a normalized local cover filename and a stable bundled-cover name. Existing records use `cover-books`. Every chapter inherits the book image; there is no per-chapter artwork override. Six compressed JPEGs ship offline. ImageIO normalizes uploads/ZIP images to JPEG with orientation applied and a maximum edge of 1,200 pixels; encoded inputs are limited to 16 MiB. A small evictable decoded-image cache avoids repeated decoding in chapter lists.

Raw and strict ZIP imports accept image files whose basename is case-insensitively `cover`. Shallower paths take precedence (root covers first), then paths sort lexically. Other strict-package validation is unchanged and no external manifest field is added. Corrupt/oversized selected covers fail before publication. Original staged cover data remains available while retrying or changing cover choice; only the selected normalized cover is moved by the existing transaction. Resource replacement keeps the current cover. Library-state backups add optional validated bundled-cover metadata, preserving older-backup compatibility; user/ZIP image bytes stay in separately imported book assets.


## Continue Reading follows explicit playback (2026-10-27)

Each book stores the time of the last user Play tap. Continue Reading shows the unfinished book with the newest such event, regardless of playback position or import order. Seeking, opening a reader, automatic chapter transitions and passive progress saves do not change this order. Old libraries without play timestamps continue to use the previous saved-progress selection until a book is played. The timestamp is optional in library-state backups so older files remain readable.


## Interface language (2026-10-27)

The app interface defaults to Russian and offers Russian and English in Settings. This preference is independent of the source language of books and dictionary entries; translations and explanations still target Russian. SwiftUI locale changes at the app root so ordinary interface strings update without restarting. Saved book text, phrases, user notes and editable OpenAI prompts are content and are never translated when the interface changes. The preference is an optional typed field in library-state backup settings; older backups preserve the device's current interface language.


## Six source languages with language-bound learning

New books support English, French, Spanish, German, Italian and Polish; translation and explanations target Russian. The app's canonical registry is independent of Apple Translation availability. Supported regional tags group by their base language (case and underscore insensitive); unrelated historical tags remain separate and readable. Existing book/entry metadata and portable reading-history tags are preserved. Tokenizer v1 semantics and timing/package versions remain unchanged.

Dictionary and Practice share `source-language.active.v1`; the new-book preference is separate (`source-language.new-book.v1`, initially Polish). Filter choices come from languages of books currently in the library, including books with no dictionary entries. When there are no books, saved entry languages remain selectable so orphan entries stay accessible. A single available language appears as a fixed flag and label, without a dropdown. The selection automatically resolves to an available language after books change. Screen selection never changes saved data. Dictionary entry language, rather than linked-book language, determines groups. All list/level/readiness/learning pools are scoped before other filters. An open practice sheet captures its source language and labels it throughout the round.

Unfinished training is stored as a language-to-round map under the existing checkpoint key. Rounds optionally encode their language for additive compatibility. Legacy rounds migrate only when every referenced entry exists and belongs to one language; invalid/mixed rounds are discarded with a recovery message while card levels remain. Library backup v1 adds optional `rounds` and typed language preferences, retains its legacy `round`, and merges validated language checkpoints without overwriting unrelated local rounds. Book restore matching also checks canonical language. UUID dictionary conflicts still require identical text and original language metadata.

The alignment API and local batch tool require lowercase base codes `en/fr/es/de/it/pl`. Language is part of the existing canonical request/idempotency input and the worker specification; new worker manifests repeat it and finalization rejects mismatches. Old manifests without the additive field remain supported. The single-file CLI retains its documented Polish default, now prints the selected language, and rejects English-only models for other languages. Infrastructure quotas, authentication and deployment gates are unchanged. Mocked six-language contract tests do not establish audio timing quality; the benchmark gate remains open for all six language rows.


## Progressive books and first-use guidance (2026-10-25)

- Text and audio are independently optional library resources. Empty filenames represent intentional absence; no placeholder media or fake track is created. Existing single-file/video records retain their adapters. Defaulted resource revision, UTF-16 reading anchor and historical language-lock fields are additive SwiftData fields. Untimed full-text reading restores its anchor independently of playback; reading completion keeps its existing explicit/duration-based semantics. Replacing resources must not unlock a language already used for accumulated reading knowledge.
- One Add book wizard previews resources before import. TXT UTF-8, a playable audio file, raw audio ZIP with optional text, and strict manifest packages share the staged import service. The strict external package schema is unchanged: partial local books do not produce a pretend valid strict package. Raw ZIP subtitle files are not linked by filename similarity. Existing SRT/VTT/video import remains a secondary option.
- Resource updates publish a uniquely named generation inside the same book directory, journal before moving files, save model references through the existing main context and restore explicit book/dictionary snapshots on failure. Recovery distinguishes referenced and unpublished generations, cleaning obsolete known resources only after success. Whole audio replacement assigns fresh track identities and clears old card audio bounds. Text replacement resets text position, dependent synchronization and completion; historical studied forms, card text, translations and levels stay.
- Attaching synchronization requires a strict package and byte-identical recordings in the previewed order, plus matching normalized full text when already present. Track identities, playback and valid manual phrase ranges stay. Word-timing sidecars are remapped to the verified existing track identities; obsolete cue indices are cleared so a different segmentation cannot reinterpret saved cards. Legacy single-file audio may be promoted to a physical track only after the same verification.
- Onboarding uses explicit, locally persisted per-step completion, a global skip, a visibility preference and a reset generation. A step is not completed merely by presentation. Reset affects tutorial history only and preserves the enabled preference. Contextual popovers are limited to the relevant visible screen; guide and settings remain available. No analytics or backend was added.
- The optional example contains original English text and narration synthesized locally by the device. An unavailable or timed-out device voice falls back to a readable text example. It creates no dictionary or studied-word records. Translation still follows the existing Russian-target language-pack and explicit cloud opt-in boundaries.
- Library-state JSON adds optional reading-anchor and historical language-lock fields; absent fields preserve existing values on older restores. Audio-only fingerprinting uses ordered recording hashes instead of requiring a transcript. Local resource-generation revisions are not portable and are not restored from another device.

## Practice settings are separate from app configuration

Phrase cooldown intervals belong to a dedicated Practice settings screen reached from the Practice tab. General Settings contains translation/API configuration, prompt customization and diagnostics. The extraction preserves the existing UserDefaults keys, interval validation and explicit Save cooldowns action; leaving without saving discards edits. Round setup points learners to Practice settings.

## Practice card actions beside their content

Practice preview and revealed-answer cards place the translation editor directly beside the translation as an icon-only action, and original copying beside the visible source text. Translation copying and source-context copying are omitted from these cards. The original copy action and audio controls remain hidden until the original is shown. Playback sits below the original, with a compact word/phrase menu, speed control and visible Edit audio action. This action reuses the existing boundary editor and its validation, without changing ranges, learning rules or dictionary long-press controls.

## Native Glass navigation with editorial reading

Library, Dictionary and Practice are peer destinations in a native TabView, each with its own navigation stack. Practice presents the existing learning session, preserving its resumable state machine. Recovery and automatic translation remain attached to the app root so tab selection does not cancel them. Readers hide the tab bar and retain chapter controls in a floating player; manual completion is available in a reading-actions menu with its existing confirmation.

Primary actions use system Liquid Glass on iOS 26, with bordered prominent native controls on iOS 18. Secondary actions use a lower-emphasis capsule. Content uses semantic system backgrounds; glass is confined to controls and floating panels. SwiftUI supplies appearance and accessibility adaptations rather than custom blur or animation.

Reading text uses the system serif design at a 21-point default, UIFontMetrics-scaled typography and paragraph spacing. iPad text is limited to a comfortable measure through text-container insets, while interface controls keep system sans serif. Typography attributes are reapplied after document replacement and Dynamic Type changes, without editing source text or its UTF-16 selection/audio ranges. Reading vocabulary and advanced settings are disclosed on demand. No persistence schema, service boundary or learning algorithm changes are part of the redesign.

## Local-first media and persistence

Media is copied into Application Support and metadata/transcript segments are stored with SwiftData. Imports do not require a server or network access, and failed imports clean up their copied files.

Multi-track books use an additive Codable `LearningTrack` array on `LearningItem`. Track IDs are immutable within an imported book and source identity is `(local item UUID, track ID)`. Legacy items remain single-file records exposed through a synthetic `legacy` track adapter; virtual `LearningPart` ranges remain a legacy single-file concept. Additive store compatibility is verified with persistent reopen coverage, and storage failures never fall back to an empty store.

Archive and database changes use a staged transaction protocol with a durable journal. A generated book directory is renamed into the library before the complete SwiftData item is saved; failed saves remove the inserted model and moved directory. Startup recovery derives every path from validated UUIDs. Deletion first moves files into a transaction-specific trash directory, then saves the database deletion, restoring files if that save fails.

## Timed transcript model

The implementation uses “transcript segment” for a timed subtitle passage. SRT and WebVTT are the synchronized formats; TXT stays selectable but untimed. Highlighting is cue-level rather than word-level, while the subtitle utility preserves word timing in JSON for inspection and future work.

Audiobook subtitle times are always local to one physical track. Global playback time is calculated from unrounded verified track durations with half-open track intervals; editable offsets are not stored. Full-book TXT has no inferred audio boundaries. Timed selection stores local cue bounds only when it also stores a `sourceTrackID`; a missing track ID on a multi-track source makes phrase audio unavailable rather than guessing the first track.

## Native selection

Transcript text is bridged to `UITextView` so learners get native selection handles, edge scrolling, and an edit-menu action for adding a phrase to the dictionary. Continuous text is used so selection can cross subtitle boundaries.

## Follow behavior

Automatic transcript following pauses during manual scrolling or text selection. The learner can resume it with “Follow audio.” Overlapping timed segments use the most recently started segment until it ends; gaps have no highlight.

Follow measures the first visual line of the active cue using TextKit 1 after layout. During playback it leaves that line stationary within 35–60% of the usable viewport, otherwise moving it to 40% with native interruptible scroll animation. Geometry changes recalculate the destination without animation; Reduce Motion disables animation. The follow cache includes content size and measured line geometry, and is recorded before scrolling to avoid reentrant layout. Long cues remain cue-level: no within-cue timing is inferred. A user-created nonempty selection pauses playback once and disables follow; moving selection handles does not repeat the pause. Explicit Follow clears the selection and returns to the reading anchor without starting playback. Playback resume and seek actions also invalidate the previous follow destination. Document identity includes cue ranges and source mappings so equal transcript text with changed timing cannot reuse stale highlight or scroll state.

## Subtitle alignment is a separate tool

Untimed text is aligned outside the app using the local `tools/subtitle-aligner` utility. DRM-free EPUB sources first pass through a separate standard-library extractor following the OPF spine. It writes reviewable text sections and an index with EPUB hash, source paths and skipped-document reasons. Publisher-specific cleanup is opt-in (`wolne-lektury`); extracted sections never automatically imply audio boundaries. The alignment input remains verified UTF-8 text, and iOS still imports TXT/SRT/VTT. Guided alignment targets 20-second passages, using rough-transcription anchors, after the 60-second target caused local drift in long Polish recordings. Sparse matches can still create longer passages and a gap over 180 seconds fails. Review output can retain zero-duration words but is explicitly flagged rather than pretending timing is accurate.

Multi-track batch alignment requires explicit contiguous word ranges and a normalized transcript hash. It preflights all tracks before loading one model, processes sequentially, and publishes an importable package only when every track is aligned or explicitly marked for review. Single-track reruns reuse only artifacts whose complete input/configuration fingerprint still matches.

## Multi-track package and playback

Book package v1 is a strict root `manifest.json` plus one UTF-8 TXT and 1–100 referenced audio tracks, with optional manifest-linked per-track SRT/VTT. Unknown fields and unreferenced strict-package files are rejected. Raw ZIP imports use natural path ordering only as an editable preview suggestion; SRT/VTT files in raw archives are never linked by filename similarity.

Sequential book playback owns one single-file player. Cross-track seeks, automatic transitions, and end notifications are guarded by a book generation plus track identity. The selected rate and explicit play intent survive file replacement, while pause during a pending seek prevents late completion from restarting audio. Track decode errors stop on the named track and remain retryable.

## Optional cloud alignment uses temporary capability-scoped jobs

The repository contains an undeployed AWS implementation for testing remote audio + TXT alignment.
It uses API Gateway HTTP API and Lambda for the control plane, DynamoDB on-demand records and atomic
global counters, a versioned Step Functions Standard workflow, and exactly one CPU-only Fargate task
for each admitted start. The worker runs in public subnets with a public IPv4 address and no inbound
rules, avoiding a continuously charged NAT Gateway. S3 is private, versioned, encrypted with SSE-S3,
and used only for temporary inputs, results and diagnostics.

The test API deliberately has no account sign-in. A client-generated, cryptographically random
32-byte bearer capability authorizes exactly one job; only its SHA-256 hash is stored. Missing or
malformed capabilities return 401, while an unknown job and a capability mismatch both return 404.
This grants private per-job access but does not identify a person, provide account recovery, or
constitute production abuse protection. Global creation, outstanding-upload, daily-start and active
compute limits plus an operator kill switch bound the test exposure.

Workers consume immutable S3 version IDs and declared full-file hashes, never unversioned latest
objects. They may claim a job and record safe progress/output pointers, but only the finalizer can
publish success after validating a complete manifest and artifact versions. Conditional revisions
make terminal state, cancellation and admission release single-winner operations. A scheduled
reconciler repairs uncertain dispatch, discovers tagged tasks when ARN persistence was interrupted,
stops overdue/cancelled work, expires uploads and deletes every S3 object version according to the
24-hour access contract. Lifecycle and DynamoDB TTL remain asynchronous fallbacks.

The shared Fargate task role is a trusted backend boundary with bucket/table access; it is not
per-job IAM isolation. The public test is fixed to Polish, the `base-guided-v1` profile, zero offset,
both subtitle formats, at most 60 minutes, and no automatic inference retry. Deployment is blocked
until the benchmark matrix demonstrates time, memory, disk, quality and cost headroom. Account
ownership, per-user quotas and stronger production abuse controls remain in the general future
improvements backlog.

## Dictionary portability and translation

Dictionary detail prioritizes the source phrase with inline playback and icon-only copy controls, without a playback-speed menu, followed by the saved translation and a compact Meaning in context block. Copy controls throughout the app use icons with descriptive accessibility labels and a checkmark confirmation. The Progress section permits direct selection of levels 1–4, saved immediately with the previous value restored on save failure; level 4 marks a phrase learnt and lowering it makes a translated, ready phrase eligible for practice again. Legacy Word-by-word help and its per-word definition UI are no longer exposed on this card; stored word-help data remains compatible. Contextual explanations and the overall translation remain selectable without dedicated copy buttons.

Dictionary backups use readable JSON v3 (v2 details plus reading vocabulary) with stable entry identity, source context, translation origin, progress, contextual analysis, personal notes, cached word help and exact audio-source links. V1 and V2 remain readable. Restore backup explicitly replaces fields on matching identities and adds missing records without removing unrelated entries; merge and translations-only preserve existing progress and notes. Interrupted requests are not resumed as in-flight state. Export validates its output against the importer and includes source context by default in the UI. Media files and library records remain outside dictionary JSON: audio links work only with the original local item/track identity and available files; reimporting a book under a new UUID does not automatically relink it. The architecture keeps source/target language metadata extensible, with Russian as the initial product need.

Ordinary automatic translation uses Apple Translation for explicit Translate Again/Force/Retry,
legacy pending-entry recovery, dictionary imports without translations and source-language changes.
Source-language pickers also use Apple language availability. These remain supported offline-capable
workflows. The unreachable legacy word-by-word translator has been removed. Contextual translation
uses OpenAI Responses API structured output so one request resolves the selected expression
against its saved surrounding text and returns a direct translation plus a short explanation. It is
explicitly enabled by the user and is not an offline feature.

The app follows a BYOK boundary: the user supplies an OpenAI API key, which is stored with
`kSecAttrAccessibleWhenUnlockedThisDeviceOnly` in Keychain and sent in the HTTPS authorization
header directly to OpenAI. The app contains no shared credential, relay URL, account system, or
project-operated quota. Costs and rate limits belong to the key owner's OpenAI account. A relay is
deferred unless a future product version supplies shared credentials, sells quota, or requires
centralized authentication and abuse controls.

The production translation prompt has a versioned default in code and may be overridden locally in
settings for experimentation. Reset removes the override instead of copying another default into
preferences. The strict output contract and instruction that selected text/context are untrusted
data remain application-owned and are appended after either prompt; users can tune translation
behavior without disabling decoding and prompt-injection boundaries.

Both dictionary and reader use one bounded application-wide analysis service with at most one
active and one queued request. Reader Translate in Context remains a preview until an explicit
Add to Dictionary action. That action saves both the primary contextual translation and word
breakdown; direct Add to Dictionary first requests contextual analysis, so failed analysis creates
no partial entry. Capture therefore requires the existing cloud opt-in and user key. A reader
retains only its last successful selection result, keyed by text, full selection context, source,
languages and audio identity, for reuse if the popup is reopened. Dismissal cancels pending saving;
duplicate taps cannot insert twice. New contextual translations use the `openAI` origin in the
existing raw-string field and portable JSON contract.

The v4 request includes `words_to_explain`: whitespace-delimited selected tokens after a
language-specific function-word filter (Polish, English, German, French and Spanish). Filtering
ignores case and surrounding punctuation, never token length; unsupported languages keep their
words. The strict output must match this exact list, including order and repetitions, with source
word, lemma and meaning. The complete selected text and context still reach the model for the
overall phrase translation. Function-word-only selections have an empty breakdown and a required
nonempty overall translation, which remains saveable. UI formatting adds blank lines and hides
empty breakdown controls. The application-owned contract excludes grammar commentary even with a custom
prompt. Empty overall translations, missing expected words, mismatched and oversized results are rejected. Existing dictionary
results are persisted separately from the primary translation;
existing manual/imported text changes only through explicit acceptance. Request identity and
revision checks reject stale completion after retry or dismissal, and failed refresh does not erase
the previous successful pair. The full contract lives in
`docs/FOUNDATION_MODELS_CONTEXTUAL_TRANSLATION_PLAN.md`; the explicit reader-save and v4 output
rules above supersede its earlier preview-only and explanation-format assumptions.

Context errors display an acknowledgement alert and write bounded local JSON diagnostics (last
200 events). Logs contain timestamp, event/error code, model, request UUID, prompt version and HTTP
status when available. API keys, headers, prompt/input text and model response bodies are excluded.
Export logs uses the system file exporter and is available from settings and translation details.
No diagnostic upload is automatic.

The retired Polish Wiktionary definition lookup has no UI or production caller and is removed,
including its parser, coordinator and write-only error logging. The SGJP resolver and compressed
pack existed solely to provide fallback lemmas for that lookup, so they and their exclusive pack
builder are removed too. Reading vocabulary counts surface forms and has never depended on SGJP;
contextual lemmas come from the current cloud analysis. SQLite remains required by VocabularyIndex.
Existing installed morphology files are left untouched; no startup deletion or store migration is
needed. Git history retains the retired implementation.

Persisted WordHelpItem and PolishDictionaryResult shapes, including optional lemma references,
remain in the model for SwiftData and JSON v2/v3 compatibility. Historical Polish lookup diagnostics
retain their Codable shape and a read-only adapter for backup export. No legacy result, attribution,
translation origin, status or backup field is dropped. See docs/LEGACY_TRANSLATION_AUDIT.md for the
call-path audit and retained functionality.

## Learning parts

Learning content is modeled as virtual parts rather than requiring duplicated media files. This keeps a shared dictionary independent of whether the referenced media exists on another device and supports future practice flows.

## Learning rounds and completion

Start round fills the requested size from eligible learning levels in order (1 before 2 before 3), shuffling within each level. If a lower level has fewer phrases than the round size, the remaining places come from the next level. Each new round reevaluates the pool.

Start round snapshots a unique eligible ID set for a level-aware preliminary review (level 1 reveals immediately; levels 2–3 require Check). Each card offers Start learning (queue at its current level), Move to next level (save one level increase and exclude from this practice round), Mark as known (save level 4 and exclude), or Skip (exclude from this round without changing or saving the entry). Each choice advances the preview, with persistent changes committed before advancement. Stale presentation IDs are rejected and failed saves keep the card and its previous level. Missing/ineligible cards are skipped. The normal practice round starts only after the complete preview, using the IDs explicitly queued for learning; an empty queue finishes the preview directly. Repeat starts a fresh preview.

A practice round keeps its queued ID set and original size. A wrong answer moves the same ID to the pending tail; a right answer completes that entry for the round after its learning-level save succeeds. Deleted or newly ineligible entries are skipped without replacement. Presentation IDs make answer events idempotent, and a failed save leaves level, queue, counters and revealed state unchanged.

After revealing the answer, horizontal swipes left/right invoke the same saved Right/Wrong action as the buttons. A horizontal drag tints the card green/red and animates it offscreen before invoking the answer transaction. Short or vertical gestures do not answer; Reduce Motion suppresses lateral travel. Input is locked during dismissal, and failed saves restore the card. The most recent answer can be undone for three seconds, including on completion: its saved level, queue and counters are restored and the previous card is revealed with a fresh presentation identity. Undo is invalidated by another answer, skipping, starting a new round or leaving training. Failed undo saves preserve the answered state. Successful undo also rewrites the unfinished-round checkpoint to prevent resuming an undone answer.

Round statistics describe attempts and completion inside that round. The completion screen separately queries every stored level-4 Russian entry with a ready, nonempty translation, so it includes phrases learned before the current round.

## Playback intent, speed and phrase sources

The generated application Info.plist declares background audio, paired with the existing
`AVAudioSession` playback/spokenAudio category. Screen inactivity does not pause the reader.
Background playback is supported; lock-screen media controls remain outside this change.
Book reader controls use the active physical track's local position and duration; local seeks
are clamped to that track. The global timeline remains internal for persistence and cross-track
navigation. Legacy virtual-part timers display offsets from that part's start.

Playback keeps user intent separate from `AVPlayer.rate`, which may be zero while seeking or buffering. Pause clears intent so a pending seek cannot restart audio. Playback speed is owned by each controller, starts at 1×, survives pause and media open/close inside that controller, and is not persisted across screens or launches.

Phrase audio resolves only an entry's matching local source item and a finite range within the selected legacy file or exact multi-track track duration. Source identity includes the optional track ID; a multi-track entry without a valid track ID is unavailable rather than falling back to another track. Missing local media remains a text-only experience; the app does not substitute another library item or fetch media from the network.

## Project and release tooling

`project.yml` is authoritative and the Xcode project is generated. CI and publishing use the macOS 26 runner with Xcode 26.6 so iOS 26 Translation APIs are available consistently. CI runs unit/UI tests and an unsigned Release build. Publishing is manual, gated by tests, uses an ephemeral keychain, and uploads to TestFlight or prepares an App Store draft without automatically submitting or releasing.

## Seek synchronization

Playback seeks use generation tokens and completion callbacks. Periodic time observations are ignored while a seek is active, and stale completions cannot overwrite a newer seek. This addresses the observed 2–4 second transcript drift after manual seeking and previous/next navigation.

## Exportable lookup diagnostics

Polish Definition failures are recorded both through Apple's unified `Logger` and in an app-local, file-protected JSON log capped at 200 newest events. Dictionary export embeds a snapshot of these events plus app/OS versions in an optional `diagnostics` field, preserving version-1 import compatibility and requiring an explicit user export before diagnostic data leaves the device. Logs contain the looked-up word and technical error details, but not source sentence context or media content.


## Resumable training rounds

Only level 1 preview cards reveal their answer immediately; levels 2–3 require Check before the preview actions. The translation remains the recall prompt, matching practice mode.

A versioned local UserDefaults checkpoint stores the fixed round IDs, retry order, completed/skipped IDs, counts and presentation token after a successfully saved Right/Wrong answer. Preview-only sessions are not resumed. Completion clears the checkpoint; starting a new round replaces it without reverting earned levels. Restored missing/ineligible entries follow the existing skip path. Word-level changes remain immediate SwiftData saves, independent of closing or completing the round. Training cannot be dismissed by swipe, and Close requires confirmation for an unfinished round with answers. Dictionary and training setup offer continuation across reopening the app.

Progress rows select a level filter, including level 4, in the word list below. Reset restores the separate in-progress and learnt sections.

## Inline word explanations

Detailed word explanations are a second, explicitly requested level of Meaning in context, shared by the selection preview, dictionary card and revealed learning card. Expanding a word opens content in place, not a new screen. Only one row expands at a time; cancellation and failures never replace the concise translation. The dedicated structured response contains a simple definition, contextual meaning, and one or two illustrative phrases with translations. It uses the existing cloud opt-in, Keychain credential and model selection, with a separate configurable word explanation prompt, independent of the concise-translation prompt (see the 2026-10-25 decision).

The existing persisted `source — lemma — meaning` breakdown is decoded only when every line can be matched in order to the exact selected source tokens. Occurrence-specific UTF-16 ranges disambiguate repeated words. Unsupported legacy output is displayed unchanged; no guessed word lookup is issued. A missing surrounding context can use the selected phrase, matching the existing learning fallback.

Successful details are derived data in a bounded 200-record Caches file, keyed by a hash of the word, lemma, exact context/range, languages, model and detailed-prompt version. The cache survives normal relaunches and works offline when present, but may be purged and is excluded from portable dictionary backups. No SwiftData migration or stored-translation overwrite is needed. Cancelled and invalid responses are not cached.

## Isolated agent contributions

New chats start from fetched origin/main on a dedicated codex/ branch. Concurrent work uses separate worktrees. Existing working-copy changes are preserved rather than reset during setup. Historical review reports explicitly identify their reviewed snapshot and require revalidation before their findings are treated as current.

## Vocabulary accumulated from reading

Performance revision (2026-10-19): [persistent vocabulary index and library badges](../docs/READING_VOCABULARY_INDEX_ARCHITECTURE.md). Unique book-word memberships and an inverted SQLite index update cached counts from newly studied forms. SwiftData remains authoritative. Startup/restore snapshot reconciliation repairs missed projection writes; ordinary updates deliver idempotent deltas. This replaces the proposed outbox with snapshot recovery. New knowledge is stored in bounded append-only batches in the same main-context transaction as completion flags, avoiding thousands of managed inserts without introducing a competing playback writer. Backup v3 remains a union of canonical forms and earliest dates; legacy individual records remain readable. This supersedes the per-word completion storage and full vocabulary reload described below.

Library badges count the full completion corpus (TXT plus subtitles): unread books show new unique forms, explicitly completed books show total unique forms. Reader decoration is limited to the viewport using compact cached positions; text itself remains in a single UITextView. The implementation deliberately retains the existing atomic writer rather than moving all library and dictionary writes to a new actor. Startup knowledge loading uses a background read-only context; large backup work and full-document text layout still require physical-device profiling.

[Reading vocabulary architecture](../docs/READING_VOCABULARY_ARCHITECTURE.md) records the complete behavior and implementation sequence (2026-10-18). Distinct surface forms from confirmed read texts are stored by canonical source language. Completion requires confirmation, cannot be undone, and never creates or changes dictionary cards. Whole-book completion is explicit because tracks cannot establish coverage of the full untimed TXT; it includes full text and all available track subtitle text. Tracks without subtitles may be marked read without contributing words.

A versioned Unicode tokenizer supplies all completion, import statistics and reader ranges. Knowledge is durable SwiftData data independent of library lifetime. Older completion flags migrate idempotently; failures leave migration retryable. The application's main ModelContext is the sole writer for both playback and completion, with unrelated changes flushed before a short synchronous atomic save. This avoids stale cross-context arrays overwriting completed track/part flags. Failed completion explicitly restores observed flags in addition to rolling back inserted words.

Reader new-word foreground color and optional accessibility underline are independent of the active cue background; color-only changes preserve native selection and following. Tokenization is asynchronous, cached for the active text, and not repeated on playback ticks. Language is locked after the first completion to preserve the namespace used for accumulated knowledge.

Portable JSON v3 carries reading vocabulary together with dictionary details, without library files or completion flags. Restore and merge form a union and retain the earliest first-studied date; translations-only and v1/v2 files leave reading vocabulary untouched. Both domains share one save/rollback, and vocabulary changes invalidate stale import confirmations. V3 is limited to 64 MiB / 500,000 reading forms with 32 MiB of language/form bytes; v1/v2 retain their 20 MiB limit. No partial export or silent truncation is allowed.


## Reader paint and chapter navigation stability

New-word foreground, optional underline and active-cue background are drawn by `TranscriptLayoutManager`. Painting invalidates display only and must not edit `NSTextStorage` from layout or scroll callbacks. Base font changes still use text attributes. Native text selection, wrapping and glyph layout remain managed by TextKit. Follow requests depend on document/cue, explicit resume, viewport dimensions and insets, and text size category; changing estimated content height alone must not cancel or restart an in-flight movement.

Both physical chapters and legacy virtual parts use a dedicated sheet List built from an immutable opening snapshot with stable IDs. Playback position updates do not rebuild the presented rows. Selection resolves the chosen ID against the current item before navigation; closing without selection leaves playback unchanged.

## Phrase level cooldown (2026-10-19)

Store an optional `levelChangedAt` on each dictionary entry. Legacy entries have no reliable transition history: translation timestamps describe a different event, so missing dates are backfilled once with the current time. Freshly added phrases are immediately available for first practice. Level changes from answers, preview and manual editing reset the clock, with transactional rollback and Undo restoring the old date.

New rounds filter by the current level's user-editable cooldown (24/72/96 hours for levels 1/2/3). An unchecked-by-default “Ignore words cooldown” option bypasses selection filtering for that session. Retries and resumed rounds retain their selected membership. Settings are local UserDefaults preferences; transition dates travel in dictionary backups as an optional, backward-compatible field. Level 4 remains excluded.

Cooldown interval editing lives in app Settings, with draft values committed only by Save cooldowns. Existing UserDefaults keys and defaults remain unchanged. Exercise setup exposes only the session override; unsaved global edits never affect practice selection.

## Optional word timings refine phrase playback without changing reader cues

Timed book tracks may reference a schema-v1 word-timing JSON sidecar through optional `wordTimings`. Bind it to track ID, normalized parsed subtitle text and exact audio SHA-256, validate every token and local finite ordered time, and preserve explicit zero-duration tokens. Keep ordinary cue text/highlighting for reading. Selection audio uses the first and last selected spoken-word boundaries only when every selected spoken word has a usable duration; otherwise label the existing cue range Play context. Never interpolate speech timing from character/word counts or infer timing for untimed full-book TXT.

Update phrase audio attaches validated sidecars to an existing book with immutable source/track/media identity, completion and progress. Publish uniquely named files before updating model references; a failed save restores track/dictionary values and removes the prepared files. An interruption before the save can leave unreferenced sidecars but cannot replace old media or timing references. Resolve saved selections conservatively within their recorded first cue, using a saved precise range to disambiguate repeated occurrences; ambiguous old ranges remain unchanged. New selections and successful explicit updates persist refined audio bounds through the existing dictionary backup fields. A bounded, file-revision-keyed document cache avoids parsing chapters on playback ticks. Word-level alignment improves granularity but does not certify acoustic accuracy.

Follow audio resolves contiguous layout through the destination cue and lays out its viewport before clamping the scroll target. If UITextView still exposes an older, smaller content height, raise it to the measured TextKit extent. Keep follow requests keyed by cue/document/viewport rather than estimated content-size changes, so scroll animations do not restart during lazy layout.

Phrase cards display remaining cooldown as a render-time snapshot in days/hours/minutes, rounded up to a whole minute. They use the same saved transition date and current global intervals as round selection, without a periodic timer; level 4 has no countdown.

## Manual phrase audio ranges take precedence

Store optional manualAudioStart/manualAudioEnd as a paired absolute range in track-local seconds on each dictionary entry, separately from automatic audioStart/audioEnd. Playback uses a valid manual range before resolving word timings; invalid overrides fail closed. Word-timing updates may refine automatic bounds but never overwrite manual bounds. Reset clears the pair after Save. Editing is a draft with preview and cancellation, supports fractional earlier/later shifts on either boundary, and rejects nonfinite, inverted, negative or out-of-track ranges. Dictionary backups carry the optional pair; old backups omit it. Restore snapshots include both fields. The shared editor is available from both dictionary and learning cards.

## Dictionary review readiness and round results

Dictionary readiness counts, the Ready to repeat filter, and Quick start require both learning eligibility (including a saved ready Russian translation and a level below 4) and an expired cooldown. The filter combines with the selected level; Quick start uses up to 10 ready phrases across all levels, lower levels first, and opens the existing preview. Like Start round, it replaces an unfinished checkpoint. Dictionary readiness refreshes every 30 seconds.

Capture starting levels before preview and retain them in the round checkpoint so completion cards show the net starting → current level, including preview changes and retries. Undo restores the round and entry together. Old checkpoints omit the transition rather than guessing. Completion shows only this round's cards, including its preview; other learnt phrases remain accessible in the dictionary.


## Per-round retry limit, explicit key checks and duration-weighted reading (2026-10-25)

Count wrong answers per entry within a round. At four errors, a later correct answer completes the entry without increasing its current level; wrong answers still follow the existing demotion rule. Counters are optional checkpoint fields for backwards compatibility, survive resume, and roll back with Undo. A new round starts fresh counters.

Recover interrupted Apple translations only when both language models are installed. Missing downloads become needsDownload and require an explicit retry; recovery never requests preparation UI. Clear the session configuration when a job finishes so an idle session is not reactivated on foregrounding. Settings key validation sends a small, non-stored Responses request with no reader content and the selected model, checking authentication, model access and quota. It does not save a draft key or enable cloud translation.

For new timed selections only, save the containing sentence's automatic audio bounds separately from the selected range. A selection crossing sentences includes all intersecting sentences. Each mode has independent optional manual bounds, editing, reset, and backup fields. Existing entries have no sentence range and retain their playback behavior; no backfill or migration derives new ranges for them. Exact word timings are preferred; otherwise use actual cue bounds, without guessing word timestamps.

Reading fraction equals completed valid chapter audio duration divided by total valid chapter audio duration, using physical tracks or legacy virtual parts. A whole-book completion is 100%; no chapters/duration yields 0% otherwise. Playback position does not affect this metric.


## 2026-10-25 — Natural chapter completion and audio editing

- An audiobook track's natural end reports the completed track before advancing. The reader serializes automatic reading-vocabulary completion through the existing prepare/complete transaction, showing errors rather than silently losing the mark. The final track is included; seeking or choosing another chapter never marks an unfinished chapter read.
- Explicit chapter choice starts its audio and transcript at the beginning, including reselecting the current chapter; initial book opening continues to restore saved playback position.
- Automatic selected-word/context and whole-phrase playback adds 0.5 seconds before and after the resolved source range, clamped to the source media. Padding is applied at resolution, leaving stored timestamps and alignment matching exact, avoiding repeated padding after backup or timing updates. Manual overrides are exact and receive no padding.
- Audio editing has two handles on a shared timeline, snapping dragged boundaries to tenths of a second with at least 0.1 seconds between them. The initial scale covers the phrase plus five seconds on either side; whole-track and zoom controls expose the full legal range. Existing numeric adjustments remain available in a collapsible section so preview and reset are visible alongside the sliders.
- Active playback holds the iOS idle timer disabled so synchronized text stays visible. A weak registry of players and observed playback state release it on pause, end, interruption or player closure, while respecting another active player.


## 2026-10-25 — Word explanation prompt customization

The detailed Meaning in context request has its own Settings editor, with explicit Save and Reset to Default, trimmed nonempty input and the existing 8,000 UTF-16-unit prompt limit. Store overrides locally and read the effective prompt at the beginning of each request; the same snapshot goes into the request and cache key. Prompt version v2 invalidates the previous default results. Existing displayed explanations remain until a new request is made.

The default requests 1–2 complete, natural sentences (aiming for 8–20 words each) and full translations. Each demonstrates the same word sense in an independent everyday situation, without quoting, paraphrasing, continuing or retelling the source or reusing its characters, events or distinctive details. Each example also differs from the other. Editable teaching instructions are followed by mandatory input-as-data and structured-response rules; the strict JSON schema remains fixed.


## 2026-10-26 — Library state backups without book assets

The Library toolbar owns Backup Library and Import Library; Dictionary no longer exposes transfer controls. Existing dictionary JSON v1–v3 import modes remain available from the Library menu. Library backups use `foreign-language-learner.library`, schema 1, capped at 128 MiB, embedding the existing validated dictionary v3 payload and adding book state, typed allowlisted settings, a valid resumable learning checkpoint and at most 200 validated word explanation cache records. Include settings for model, cloud analysis, both prompt texts and three level cooldowns. Never export the Keychain API key, arbitrary UserDefaults, book text/audio/subtitles/word timings, or rebuildable indexes. Saved phrase context remains part of the dictionary payload. Invalid stale training checkpoints referencing deleted entries are omitted.

A book fingerprint hashes normalized full source text plus ordered track IDs and durations rounded to milliseconds (legacy media uses its transcript segments and single duration). It does not use title, UUID, local paths or alignment files. Changing only title or timing sidecars does not change identity; a different transcript or audio layout requires the matching edition. Restore retains the newly imported book's local UUID and physical-file metadata, restores the original title/date/language, completion flags, part structure, active track and playback positions, and remaps imported dictionary source/local-source IDs. Match exact original UUID among equal fingerprints when available; otherwise require one unambiguous local candidate and a one-to-one mapping. Never guess among duplicates or silently drop unmatched book progress. Reimport books before restoring the backup; partial library restoration and pending unmatched states are not supported in v1.

Preview explains overwrites and required book imports. Missing/ambiguous/incompatible books and dictionary identity conflicts block Apply; revalidate portable data and local matching at Apply time. Unrelated library/dictionary records stay local and reading knowledge merges under existing earliest-date semantics. Dictionary, reading vocabulary and book-state mutations share the existing SwiftData transaction. Prepare the cache file before committing and restore it on failure; settings/checkpoint apply only after a successful model save. This is rollback-safe for reported save failures, not a cross-store crash transaction between SwiftData, cache files and UserDefaults. A restart/reimport can reapply the idempotent backup. Cached explanations are reloaded by the live cache actor after import.

## 2026-10-28 — Keep repeated UI updates independent of transcript preparation

Audio controls in dictionary details, selection translation, practice and the boundary editor resolve sources from immutable value snapshots on a detached worker. Snapshot identity includes source text/ranges, manual overrides, source resources, resource revision and timing-sidecar filenames; it excludes translations, notes, playback positions and completion flags. SwiftData objects remain on their owning executor. Reuse the completed result for an unchanged request, hide stale controls while a different request loads, and discard results from cancelled presentations.

Transcript reading/parsing in the book reader and construction of legacy reader documents run on workers when the resource/chapter changes, rather than on playback updates. Prepared word-explanation rows are tied to their actual text/context/language input, independently of disclosure expansion. Library search owns its local state below dictionary phrase-count aggregation so keystrokes do not regroup all saved phrases. Saved audio selection lookup searches the saved cue plus enough following words to complete a cross-cue selection, preserving ambiguity and exact-range rules without scanning the rest of the chapter.


## Audio-session work and player callbacks (2026-10-29)

Playback category changes and audio-session activation/deactivation run on one shared actor, away from the UI executor, because synchronous media-server calls can stall. Controllers publish play intent immediately and wait for activation before allowing seeks or rate changes to start audio. Pause, close and file replacement invalidate the activation generation; late success or failure cannot restart playback or alter a newer presentation. Now Playing ownership follows play intent immediately, so system Pause also cancels a pending start; closing another controller must not deactivate the current owner.

Periodic time, end and seek callbacks enqueue UI-executor tasks before accessing controller/player state. They retain item/seek generation checks, allowing end-of-track handlers to replace items after leaving AVFoundation callbacks. Closing an unopened player does not deactivate the shared session. Translation and dictionary saving remain independent of audio preparation and playback.


## 2026-11-01 — Independent paid-cloud foundation and verified subscription projection

Adopt Cognito with Sign in with Apple for recoverable cloud identity, while retaining personal-key
translation as an explicit separate mode. Native login and StoreKit UI are not yet implemented.
Cognito authorization-code flow is configured for a public native client; the native implementation
must use PKCE S256. API routes require scoped access tokens and live Cognito subject/session checks.
Deleted-account tombstones block new cloud work and concurrent projection writes. Retain minimal
purchase ownership after deletion; deletion does not cancel Apple subscriptions. Apple authorization
revocation and retention/support policies remain launch prerequisites.

Keep cloud foundation and billing deployable without the gated alignment image via a separate CDK
entry point in the existing infrastructure package. Separate account, subscription and event tables
from temporary alignment content. A server-created UUID binds StoreKit purchases; a subscription
chain has one owner. Missing/foreign bindings and Family Sharing fail closed pending explicit recovery
policy. Billing originally used Apple's official SDK with reviewed packaged roots and online checks.
The 2026-12-17 decision above replaces the SDK. Always reconcile
current App Store Server API status on purchase sync/events; never derive current access from a
historical signed transaction or notification arrival order. Save ownership and projection with an
account-state condition and subscription revision in one transaction.

Persist verified minimal notification metadata before acknowledgment; dispatch from the DynamoDB
stream with bounded retries/dead letters, and repair through paginated scheduled SQS tasks. No raw
signed payloads or content in logs/storage. For initial development, reconcile after 30 minutes and
mark unexpired projections stale after 60 minutes. Expiry is checked on every read/admission. These
freshness defaults do not approve a subscription tariff, allowance, reset or production retention
policy. All compute features remain disabled until durable usage policy/admission is implemented.


## 2026-11-01 — Durable subscription operations and client recovery

Implement the remaining paid-cloud code behind explicit configuration and independent translation/alignment
admission switches, default false. A normal app has no bundled cloud endpoint. Do not infer production
products, prices, quotas or budgets: a reviewed product map and Apple configuration are operator inputs.
UTC calendar months apply to both monthly and annual products. One successful context/word operation
or alignment job consumes one feature unit. All active products share account/period counters at the
highest eligible limit; upgrades, policy changes and renewals never erase usage. Trials inherit their
product's allowance; offers require release review. Reserve transactionally against current account and
subscription revision/freshness/expiry plus account/global concurrency, frequency and daily admission.
Release failed, cancelled and uncertain user reservations; keep global admission counts to bound cost.

Metadata and temporary input are written in the same transaction. A KEYS_ONLY stream dispatches IDs
through SQS, with independent paginated recovery. Claim is the conservative provider-submission boundary:
a duplicate or abandoned running request is never submitted again. Lost responses become outcome_unknown,
with user allowance released and internal cost uncertainty retained. Strict Responses schemas, bounded
UTF-16 excerpts, fixed endpoints/model allowlist/prompts/output limits and store:false apply on the server.
This is not an exactly-once inference or zero-provider-retention promise. Effective policy IDs hash the
full limits/model/prompts/schemas; incompatible accepted requests cancel before submission. Kill switches
preserve compatible admitted work and result retrieval. Already running work uses its pinned invocation.

Native login uses Cognito's public authorization-code client with PKCE S256 and exact state/callback
checks. Keychain session refresh coalesces; sign-out/account changes invalidate in-flight results and
late refreshes. Billing activation precedes StoreKit finish, with updates/current entitlements/unfinished
recovery and a verified-purchase guard against repurchase invitations. Personal-key mode remains explicit;
subscription errors never load/fall back to that key. The existing listening-choice feature requires
personal-key mode. A local metadata-only, protected/non-backup request ledger persists keys before POST;
unknown/pending keys survive relaunch and policy changes, known successful caches separate effective policy,
and a corrupt ledger blocks creation of new intents. Clearing a terminal intent is an explicit user action.

Verify Apple identity notifications independently from App Store signatures. Durable consent-revocation
floors reject older Cognito auth_time values even after recovery; only a later explicit Apple sign-in can
restore a revoked account with the same StoreKit UUID. Older events cannot undo newer sign-in; permanent
deleted accounts cannot reactivate. Delete cloud data even when Apple token revocation is unavailable,
using an explicit manual-revocation choice/instructions. Preserve minimal account/chain ownership for
conflict protection. No automatic legacy adoption, cross-account transfer or Family Sharing is supported;
formal support/recovery policy remains a launch gate.

Translation input is removed at terminal settlement; result recovery is 24 hours, pending input 10 minutes
and abandoned running claims 120 seconds. Separate content scans issue deletes after access expiry; TTL
is a fallback. Content PITR is disabled and organization-wide backups must exclude temporary content.
Operational translation/paid-alignment/idempotency and notification metadata is 90 days; minimal account/
chain ownership and revocation floors persist. Metadata PITR/retention require operator review. Existing
anonymous alignment metadata remains seven days. No source text, result, raw purchase/token or key enters
ordinary logs/queues. Server content cleanup follows deletion, and already saved local dictionary stays local.

Paid alignment uses account-only v2 routes, server-bound owner and an authority namespace unusable by v1
capabilities. Check current access on creation/upload renewal/start; retain original-period reservation and
settle once transactionally with existing alignment finalization/expiry. Preserve global admission, private
version-pinned S3 objects, one-attempt worker, manifest finalization and independent cleanup. Persist scan
progress to avoid cleanup starvation. Paid assembly requires the exact worker image plus a reviewed six-
language quality/runtime/memory/cost report. No anonymous route exists in that stack; alignment workers have
no billing/provider secret access. Real benchmarks, Apple sandbox/TestFlight/production acceptance and all
deployment remain unexecuted; code/runbooks do not constitute release approval.

Before StoreKit checkout, require an authenticated server catalogue of configured products/allowances with purchases enabled. Show server allowances alongside Apple prices/periods; block checkout for a disabled or unconfigured service, and suppress repurchase when a verified current purchase needs recovery.


## 2026-11-10 — Bound the private operator audio pilot

The first stage supports Polish audio only, with an actual FFprobe duration at most 300 seconds.
This is a user-selected narrower release envelope. Enforce it in operator admission and the worker,
not just the dashboard. Its image-matched benchmark requires three full-length Polish runs and
reviewed quality, timing, memory and cost. The subscription/anonymous six-language and 60-minute
contracts retain their existing limits and benchmark requirements. Missing evidence still blocks
publication; a local smoke test does not establish Fargate cost or alignment quality.


Native pilot measurements use a separate temporary, bootstrap-free CloudFormation assembly with
one-off Linux/x86_64 Fargate tasks (2 vCPU, 8 GiB), private encrypted/versioned S3 evidence and scoped
execution/task roles. It creates no API or ECS service. Authorize actual cloud execution separately;
keep raw evidence locally before deleting only this tagged stack. The controller starts three cold
runs, attempts to stop each after 20 minutes, and the engine has a 15-minute alarm. Benchmarking
cannot accept its own listening quality or replace unmeasured cloud billing with local zero cost.


## 2026-11-10 — Accept measured private pilot with a listening-check waiver

Following the authorized native Fargate benchmark, the user accepted the Polish ≤300-second pilot
result and explicitly skipped manual checks for now. The first strict run failed; three runs of
the existing `allow_untimed_words=true` mode completed with byte-identical SRTs, preserving 626 words
and flagging 15. The release report records `qualityAccepted=true` as this scoped user acceptance,
with a waiver method and no claim that manual listening was performed. Raw measurements remain
unaltered and output review flags stay accurate. Stage-two/broader-language requirements are not
waived. The temporary benchmark stack was deleted after retaining evidence; image/report readiness
checks pass. CDKToolkit and the application API remain undeployed.

## 2026-11-11 — Curated library uses the private operator boundary

Catalog and download-link endpoints reuse JWT scope validation, live Cognito GetUser, and the
pinned operator subject. Manually pasted access tokens use a separate device-only Keychain item;
no credentials or refresh tokens are collected. S3 GET links live for 900 seconds and remain bearer
credentials until expiration. A separate retained/versioned storage stack survives operator
compute releases. Catalog publication follows successful content-addressed archive uploads.
The iOS client verifies length/SHA-256 on disk and reuses the existing ZIP import review/commit
workflow, preserving its synchronization and vocabulary checks. Bundled configuration defaults
to the deployed operator API; builds may override BookLibraryAPIBaseURL.


## 2026-11-11 — Separate local and release signing entitlements

Debug uses an empty PersonalTeam.entitlements file to support free Personal Team device builds.
Release retains ForeignLanguageLearner.entitlements with Sign in with Apple for native account
reauthentication. Native Apple recovery must be tested with the paid-team Release configuration;
this does not bypass Apple membership or web-service configuration requirements.
## YouTube source actions, artwork and resume (2026-11-16)

Use the persisted video ID as the authoritative YouTube marker, expose `isYouTube`, and
store a canonical source URL; older items derive the URL from the ID without migration.
The importer may start at the mobile homepage for search. Capture preserves the actual
caption-track language, including `tlang` for translated captions; the review does not
offer a language relabeling picker that could disguise English text as Polish.

Subtitle replacement is an explicit reviewed update of the same video only. Preserve
item identity, artwork, playback time and dictionary text/language/history, clear obsolete
cue indices, reset text scroll/completion, and change the resource revision. Flush unrelated
model changes first and restore the prior transcript/metadata on save failure.

Download only public thumbnail artwork from the video-ID-derived YouTube image CDN URL,
trying maximum then standard quality. Decode/downsample through BookCoverService into
the item's existing local cover file. Artwork is optional and uses no YouTube API key.
Video/audio remain streamed, and backups retain their existing metadata-only scope.

Persist actual playback samples every five seconds and at lifecycle boundaries. Initial
and buffering states do not publish timestamps. Seek to the saved time on readiness and
request autoplay; display a manual Play hint when YouTube reports autoplay blocking.

## 2026-11-16 — Shared Wolne Lektury catalog and chapter imports

Keep access behind the existing operator boundary. Provider metadata, source files and
prepared books are shared rather than owned by the requesting user. Derive the shared
job identity from provider book ID, source version and pipeline version; atomic admission
and worker leases let concurrent callers observe the same processing job and progress.
Run one worker. Publish complete catalog generations atomically; refresh only through
POST /v1/catalog/refresh for now, without a schedule.

Download source text/audio only when requested, cache in S3, preserve attribution, and
retain prepared artifacts separately from expiring job artifacts. Preserve original audio
chapters with chapter-local alignment timestamps. Existing ready books join the catalog.
Top-level books appear on genre shelves; nested works remain searchable and accessible
through their collections. Use a dark catalog, detail-first import and persistent status.
While active, the application completes pending downloads; after suspension, pending jobs
resume on reopening. Do not replace an existing local book or reading progress silently.

Keep current size/track validation until paid entitlements and large-book resource limits
are defined. Allow review-marked results with visible status. See DEFERRED_DECISIONS.md
for pre-release work. The separate Practice tab is removed; dictionary practice remains.


## 2026-11-16 — Shared provider catalog and chapter-preserving imports

Operator authentication gates discovery/import/refresh; provider metadata, source media and prepared results are global rather than user-owned. A deterministic source-book/version/pipeline identity maps concurrent callers to one durable job. Existing lease/heartbeat/recovery and fenced writes guard processing; snapshot publication checks the refresh lease transactionally. One worker processes queued jobs.

Catalog metadata uses complete DynamoDB generations and a conditional active pointer; refresh is manual API only, with no schedule. Capture provider resource validators in the source version. Fetch text/audio on demand to the 30-day source cache; publish ready packages into the independent retained library bucket. Missing cached results can be regenerated. Do not merge existing curated books and provider editions by title.

Preserve source chapter boundaries and names. Project full-book aligned words onto chapter-local timelines; clip boundary words without dropping source tokens and flag uncertain chapters for review. Preserve source notices separately from alignment text. Imported source IDs prevent local duplicates and preserve existing reading/vocabulary data.

The first operator version retains 100 MB input and 100 output-chapter limits and returns explicit validation errors. Do not infer paid entitlement from a client flag. Release decisions for paid limits/charging, long-book capacity, source updates and cache reuse remain deferred; see docs/FUTURE_IMPROVEMENTS.md.

UI: Catalog follows Library, replacing the standalone Practice tab. Genre shelves use broad categories while retaining provider genres. Nested works are shown through collection details and global search. No large promotional banner.

## 2026-11-16 — Practice entry after adding Catalog

Keep Catalog in the former Practice tab position. Expose PracticeHomeView through
the Dictionary toolbar so listening practice, resume, round setup and cooldown
settings remain reachable. Dictionary quick start and Learn remain available.
UI scenarios enter practice through this navigation link rather than a tab.
Backend discovery uses the repository import root so mocks and production imports
share the canonical backend package identity.

## 2026-11-17 — Benchmark evidence moves out of manual deployment gates

Do not require a hand-maintained benchmark JSON to prepare or deploy operator or paid
alignment. Cloud Control and CDK no longer validate qualityAccepted, language/run counts,
image-matched measurement reports or their runtime/memory/cost thresholds. Keep image
compatibility, source/release verification, security and runtime admission limits.
Existing report paths remain accepted for saved-config and old-tag compatibility; current
CDK ignores them. Measurements remain useful evidence, not proof created by deployment.
Design digest-bound automated benchmarks and quality acceptance in the release pipeline
later, as tracked in DEFERRED_DECISIONS.md. Do not fabricate evidence to pass deployment.

## 2026-11-17 — One client download boundary for book archives

Use BookDownloadService for built-in library and synchronized/catalog ZIP results.
Keep authenticated metadata requests in their existing services; never forward their bearer
token to artifact storage. Validate AWS S3 destinations centrally for global and eu-north-1
regional/dual-stack endpoints, including path-style URLs. Preserve signed URLs verbatim.
Apply the same destination policy to redirects and cloud uploads; reject URL credentials,
fragments, nonstandard ports, other services/Regions and lookalike host suffixes.

Accept only positive download sizes up to 4 GiB and a 64-digit SHA-256. Verify actual bytes
and checksum before moving a downloaded temporary file into an owned ZIP; remove temporary
files on HTTP, integrity or cancellation failure. ZIP contents remain the importer's concern.
The separate input-upload limits and server signing/storage configuration are unchanged.

## 2026-12-14 — .NET exam migration boundary

Build the student exam website around the same revision-pinned attempts and server-owned grading/deadlines as iOS. Use a separate authenticated student projection that excludes keys and rubrics; keep the local authoring preview private. The first website scope is catalog, sitting exams and results, free after email/password login; Apple login is deferred. Port server business logic to .NET, while Python-dependent processing can remain in Python. The AWS site stack is isolated until integration and acceptance are complete.


## 2026-12-18 — Thirty-day operator refresh token for Cloud Control checks

Supersedes "keep the current backend token lifetimes" from the native operator session decision
(2026-11-11) for the operator client only. Raise its refresh token validity from 1 day to 30 days;
access and ID tokens stay at 15 minutes, and Cognito access tokens cannot exceed one day anyway.
`operator-login --session-output` saves only the client ID and refresh token in a new mode-600
file. Cloud Control accepts that file where it accepts an access token file, mints a 15-minute access
token at test time and keeps it only in memory until a minute before expiry. Smoke checks then need a
password sign-in once a month instead of before every deploy.

Trade-off: the session file and the operator app's Keychain refresh token are 30-day credentials for
the operator account, including paid model calls. Token revocation stays enabled; a password change
or revocation ends them, and an expired session fails tests (admission stays paused) rather than
falling back to anything else. A separate low-privilege test user was rejected as extra
infrastructure for little gain while one operator exists.

## 2026-12-19 — Catalog refresh on a schedule and after stale-source imports

The catalog used to refresh only on an explicit operator request, so it went stale
silently: when Wolne Lektury moved audio to object storage, imports failed with
`SOURCE_UNAVAILABLE` until someone refreshed by hand. Refresh the catalog weekly
(Monday 03:00 UTC) through the existing book dispatcher, which only admits the shared
refresh job; the worker walks the catalog as before. A catalog import that fails with
`SOURCE_UNAVAILABLE` or `SOURCE_CHANGED` also admits the refresh, unless one is running
or finished in the last six hours, so a book the provider really removed cannot make
every retry walk the whole catalog. The import itself still fails; the user retries
after the refresh. The dispatcher gains `dynamodb:PutItem` on the jobs table only.

## 2026-12-19 — Exam admin website and exams on the web

The exam UI moves to the website; iOS keeps catalog cards that open
`/admin/exams/{id}` in `SFSafariViewController` until a student mode exists. The first
web scope is a private admin site for one owner (Cognito group `exam-admins`, user
created by hand, self sign-up off). Revisions stay immutable: edits go to a draft
(JSON Patch over stable `@id` paths, optimistic version) and publication builds a new
revision through dry-run and explicit commit; old attempts keep their revision. Notes
(`question`/`info`/`issue`), pins and drafts live only in the site database (SQLite
locally, the exam DynamoDB table in AWS, drafts gzip-compressed in the item) and never
in ExamSources. The canonical variant is the newest package unless pinned; an admin
publication outranks every source package it was based on. Data-quality fields become
system markers through one flag dictionary. Exam materials are copyrighted, so the site
is private, `noindex` and uses signed file links. Full plan: `docs/EXAM_ADMIN_WEB_PLAN.md`.

## 2026-12-20 — The book capacity controller drains stale queue pointers while idle

Dispatch is at least once, and duplicate pointers are routine: the recovery replay resends a
queued job every minute until the worker claims it. A running worker acknowledges a pointer to
a terminal job, but a copy left when the worker stops (paused, or scaled in before it polled)
had no reader, because the controller decides only from durable job state and terminal jobs
are not demand. Waking Fargate to acknowledge it would spend compute on nothing, so the
controller deletes such pointers itself, but only while no worker task exists or is wanted and
no job is runnable or leased, so it never competes with a worker for live messages. It
deletes only after a strongly consistent read shows the job terminal and releases anything
else immediately. Scale decisions still never use SQS depth; the controller's SQS rights are
consume-only on the book queue.

## 2026-12-20 — Book queue pointers are sent under a dispatch reservation

The duplicates above had one root cause: the recovery replay re-sent a pointer for every queued
job every minute, although a pointer waiting in the queue is not lost (14-day retention), and
on a cold start the stream outbox and recovery both sent one. Sending is now guarded by a
conditional write on the job record: the sender moves `ready_at` (the Recovery index sort key)
from "due" to now + 30 minutes, conditioned on the job being dispatched, unleased, with attempts
left and `ready_at <= now`; only the winner sends. `ready_at` therefore means "when this job is
next owed a pointer": the lease expiry while a worker holds it, otherwise the end of the last
send's reservation. The reservation does not bump the revision, so it never fences a worker's
claim. Known losses give the reservation back at once (a failed send, a pointer a paused worker
drops); an unknown loss (the dispatcher dying between reservation and send, a pointer that ends
in the DLQ) waits out the 30-minute window, far above the 2-minute visibility timeout × 5
receives before redrive. At-least-once is kept: recovery still re-sends after the window, so the
idle sweep of terminal pointers stays. Scaling still reads only lease and attempt state, never
`ready_at` or SQS. Rejected: dedup by SQS FIFO (5-minute window, no help against a pointer
waiting 80 minutes) and a separate `enqueued_at` attribute (the index would still return every
queued job each minute).

## 2026-12-20 — UI tests do not drive the system file picker

`.fileImporter` shows a remote view served by a separate DocumentManager process. On a cold CI
simulator its sheet can stay blank for more than 30 s, and its Browse/Cancel buttons can be
missing from snapshots taken through the app, so a test that waits for or taps them is flaky
regardless of timeouts. UI tests check only that the app presented the importer
(`assertFileImporterPresented` in `Tests/UI/AppNavigationSupport.swift`) and arrange their
other checks so the picker does not have to be dismissed. Tests that switch tabs right after
launch first wait for the startup task (`waitForLibraryStartup`) and use `selectTab`, which
verifies the selection and repeats the tap only while the tab is still not selected.

## 2026-12-20 — Cloud Control operation progress: stage marks and streamed output

Operation records carry a `phases` list of `{id, at}` marks written by the server as each release step starts
(prepare: verify, baseline, source, worker, package, synth, review; deploy: verify, baseline, worker, pause,
deploy, checks, resume; tests: probes; refresh: refresh). The panel owns the stage names and weights and
derives durations, the progress bar and the remaining-time estimate (median of the last five successful runs
of the same action) from these marks; per-stack deployment progress is read from the CDK output in the log.
External command output is streamed into the record's log in batches about once a second rather than
appended after exit; the journal still keeps only the tail and redacts each chunk. The panel stays a static,
dependency-free page under the same CSP (no inline scripts or styles); no new endpoints were added.

## 2026-12-21 — The account sign-in is the operator pool's Google sign-in

The app had two Google sign-ins: the account (direct Google OAuth, identity only, no tokens kept) and a separate
operator login for the built-in library through the Cognito pool. They are merged: the account signs in through the
pool's hosted Google login and keeps the Cognito session, and the operator role is the pool's `operator` group, as
before. The app reads `cognito:groups` from the ID token only to choose the library routes; the backend stays the
authority on every call. Profiles are still keyed on the Google subject, taken from the ID token's `identities`
claim. The pool's Google identity provider uses the web OAuth client, so while its consent screen is in Testing only
listed test users can sign in; publishing the app needs that client verified and in production.

## 2026-12-21 — Model requests only through the backend; fallback key and provider alarms

The app is to ship no OpenAI key path and no prompts: personal-key (BYOK) mode, the client model/reasoning
choice and prompt overrides go (app change in a follow-up). The backend chooses the model (`gpt-5-mini`, minimal reasoning) and owns every
prompt, including listening answer choices. Prompts can change without an app release and are not readable from
the app binary. Translation bodies that name a model are rejected rather than ignored, so a stale client fails
visibly. Exam assessments are out of scope and keep their contract's settings.

The provider secret may hold a second key, `fallback_api_key`, ideally from another OpenAI project, and
`fallback_model` (default `gpt-5-nano`, the cheapest supported model). A request is repeated once on it only
when the primary was refused before doing work: 401/403, 429 (quota or rate limit) or an unavailable model.
5xx and timeouts stay unknown outcomes and are never repeated, and invalid output is not retried, so the
fallback never duplicates paid work. Every failed attempt and fallback answer is a CloudWatch embedded metric
in `FLL/Inference` (no metric filters or extra IAM), with alarms on the existing topics: any key, quota, model
or secret failure, sustained rate limiting, any fallback failure and any fallback answer (degraded quality).

## 2026-12-21 — One checklist for the move to production

Actions needed for the release were scattered across docs ("Not done yet", "Deferred before release", stage 2 of the
rollout, release setup) and some lived only in conversation, such as publishing the Google consent screen.
`docs/PRODUCTION_CHECKLIST.md` is now the single list. Any change that reveals or leaves a release action adds it
there in the same PR (rule in `AGENTS.md`); done items are ticked with a date, not deleted.

## 2026-12-21 — One account backend; roles are Cognito groups; trial is a lifetime request count

The deployed operator stack becomes the one account backend instead of building the separate subscription
backend. Every Google sign-in is a user; Cognito groups only grant roles (`operator` today), because group
claims change only on the next token. Allowances and the trial live in DynamoDB and are checked on each request.

The free trial is 100 model requests per person for life (variant 1 of the trial analysis), on the cheapest
model. It is counted in the same transaction as admission and refunded when the request fails, so a provider
outage does not use it up. The counter key is a hash of the external identity (`Google:{subject}`), not the
Cognito subject, and has no TTL: deleting the account must not reset the trial, and the stored key does not
reveal the Google subject. A shared daily cap over all trial users bounds cost from mass account creation.
Sign in with Apple comes later and will hash `SignInWithApple:{subject}` the same way.


## 2026-12-21 — 365-day refresh token for the account sign-in

Supersedes the 30-day refresh token of 2026-12-18. Since the operator pool's client became the app's only
sign-in, its refresh token validity decides how often every learner signs in again. Cognito counts it from
sign-in, not from last use, so 30 days meant a monthly sign-in even for daily users. Raise it to 365 days;
access and ID tokens stay at 15 minutes, so group changes still reach the app within 15 minutes.

Refresh token rotation (sliding sessions) was not chosen: Cognito rotates only through the
`GetTokensFromRefreshToken` API, while the app and `operator-login` refresh at the hosted `/oauth2/token`
endpoint, so rotation would mean reworking both refresh paths.

Trade-off: a stolen refresh token (from a device Keychain or the Cloud Control session file) is usable for up to a
year instead of a month, and the token carries `aws.cognito.signin.user.admin`. Sign-out revokes it, token
revocation stays enabled, and removing or disabling the pool user ends it. If the operator's session file
needs a shorter life again, give Cloud Control its own app client rather than shortening every learner's
session.

## 2026-12-21 — Remove the subscription backend instead of keeping it beside the account backend

The subscription backend (Apple accounts, StoreKit, monthly allowances, async SQS translation, paid alignment)
was never deployed, and the shared account backend replaced its role. Keeping both meant two auth models, two
translation paths in the app and dead release tooling. Under the pre-release policy it is deleted outright,
with no compatibility code; git history keeps it for reference. A paid plan will be designed on the account
backend: entitlements in DynamoDB next to the trial counter, roles in Cognito groups, purchases verified by
the same backend. Sign in with Apple will be added to the same Cognito pool.

## Bulk catalog alignment runs locally (2026-12-23)

Aligning the whole Wolne Lektury catalog (about 1800 hours of audio) is a one-off bulk job. It runs on a
development Mac through `BookWorker catalog-align`, not through the Fargate queue: the same pipeline and archive
format, CPU inference about nine times faster per process than the 2-vCPU task, and no Fargate spend (about
$100 estimated for the catalog). The cloud worker's role is set by "Catalog books arrive aligned" below. Running the queue
worker locally against AWS was rejected because the capacity controller starts Fargate for any live lease.
Local results are published by writing the archive to the library bucket and the import job directly in its
terminal success status, never `queued`, so no cloud compute is triggered and the app's existing import and
download path is unchanged.

## 2026-12-23 — Free tier: 3 catalog and 3 own books for life, counted by the server

The first release sells "free locally, paid cloud" with one change to the study behind it: own books are limited too. A
person may add 3 catalog books and 3 own books for free, ever; adding and deleting counts. Premium lifts both limits.

- An own book is any imported audio, text or package. YouTube videos, new files for an existing book, the built-in free
  book and restoring a backup are not counted.
- A lifetime count is reliable only on the server and per person, so adding a book now needs Google sign-in and a
  connection. A counter in the device Keychain was rejected: it starts again on every device. Guests keep the built-in
  book, the tour and what they already have.
- The server stores the ids of the books that took a place, not a number, so a lost response or a retry never costs a second
  place. The key is the trial key, so a new account of the same person shares the count.
- Books added with Premium take no free place. When Premium ends, books on the device stay.
- Cloud alignment of own books was operator-only at first; it is open to every account since the decision below.

These defaults for guests and what counts as an own book were chosen by the implementer and await the owner's
confirmation.

## 2026-12-23 — Catalog books arrive aligned; cloud alignment is for own uploads

Decided by the owner: every new catalog book is added with its alignment already prepared by the local run. Adding a
catalog book is then only a download of a finished package, the same for every user, and costs no compute. Cloud alignment
exists for personal uploads, where nobody can prepare the result in advance.

- A spending cap on catalog imports, considered earlier, is not needed once only prepared books are offered.
- Books that a metadata refresh brings in or changes stay unavailable to ordinary accounts until a local run publishes them.
- The server enforces it, not the app: for ordinary accounts the catalog list omits unprepared books and the import route
  refuses them (`409 BOOK_NOT_PREPARED`) without taking a free place. Only the operator can start cloud alignment of a
  catalog book.

## 2026-12-23 — Every account can align its own books; adding a book is audio plus text

Decided by the owner: ordinary accounts align their own files, 3 for free and more with the subscription. The owner proposed 10
books a month but asked to keep a number the plan already had, and it had one: 20 audio hours a month. Hours also follow the
compute cost, while one book can last 20 minutes or 50 hours.

- The 3 free alignments are the 3 lifetime own-book places, not a second counter: an aligned book is an own book.
- A failed alignment gives the place back. A book the learner deletes does not.
- Added by the implementer as cost guards: one alignment at a time and 10 new requests a day per person.
- The hours limit is checked before the start and the length is known after it, so the last book may pass the limit.
  Measuring audio on the device was rejected as a limit, because the client could report anything.
- Decided by the owner: the interface is about choosing audio and text. Uploading archives for new books is dropped, and
  several audio files are selected directly. ZIP stays as the internal format of uploads and prepared books, and for adding
  synchronization or word timings to a book already in the library.

## 2026-12-23 — Premium is granted from the App Store's current state, and only the backend grants it

- A signed purchase or notification only names a subscription. Its state is read from the App Store Server API each time, so
  no event log, queue or ordering is needed. Storing events and replaying them, as the removed backend did, was rejected.
- The stub of the App Store is never in deployed code, not even behind a setting: a wrong setting would let anyone forge Premium.
  Tests replace the network and Apple's certificate authority below the real verifier instead.
- A subscription belongs to the app account that bought it (`appAccountToken`), not to the Apple Account. Buying again from another
  account moves it. Sharing one subscription between several accounts was rejected.
- The token is derived from the person, not stored, so recreating the account keeps the subscription.
- Decided by the owner: Premium has 1000 model requests a month. They are counted apart from the lifetime trial, so what is left of the
  trial is still there after Premium ends, and per calendar month rather than per billing period, as the synchronization hours are.
- Prices and the subscription trial were not decided here; they await the owner.

## 2026-12-23 — Configurable alignment worker limit, queue place and time estimate

The number of alignment workers is a deployment setting, not a code constant: CDK context `bookWorkerLimit` (1..10,
default 1), passed to every book Lambda as `BOOK_WORKER_LIMIT`, and allowed in Cloud Control's context. It stays 1 until
the App Store release and becomes 5 at release (5 × 2 vCPU fits the project's Fargate quota of 12 vCPU). Scale-to-zero,
the single actuator and the durable leases are unchanged; one more worker is woken per runnable job up to the limit, a
foreign task takes a slot, and the target never exceeds the limit (leased tasks keep scale-in protection, so ECS stops
only idle ones). Starvation now counts only when no worker claims a job (`claimed_at`) for 15 minutes, so a running long
book does not count as a failed launch for the others. Lease claims stay conditional writes: of several workers only one
wins a job (tested with five concurrent claims).

Waiting jobs show their place in the queue and a "servers busy" flag; every job owed compute shows an estimate of the time
left. The time model lives in one server class, `BookEstimate`: 7 s + 0.44 × audio length on 2 vCPU (390 books, r = 0.99),
split 5/90/5 % into preparing, aligning and packaging; queue wait is simulated over the slots. Aligning progress follows the
engine's `Transcribed window`/`Aligned passage` lines instead of jumping from 35 to 85 %. Why: with several people sharing
the service a waiting book must say why it waits and for how long; the coefficients will change with the 4/8 vCPU
measurements, so they are in one place.
