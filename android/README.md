# Android app

The Android client of Foreign Language Learner: a functional copy of the iOS app (`App/`) on Kotlin and Jetpack
Compose. The plan, the inventory of what is copied and the phases are in
[`docs/ANDROID_IMPLEMENTATION_PLAN.md`](../docs/ANDROID_IMPLEMENTATION_PLAN.md). Done so far: phase 0 (the Gradle
skeleton, the four-tab shell, the theme, generated string resources, profile storage and CI) and phase 2 (Room schema,
vocabulary index, file transactions, import, the built-in library and the library screens), phase 3 (the reader text
engine and the reader screen) and phase 4 (Media3 controllers, media session, book timeline, phrase audio, Room playback
positions, the reader's player bar).

## Modules

| Module | What lives there |
| --- | --- |
| `core` | Pure Kotlin/JVM: models, portable formats, algorithms. No Android dependencies; JUnit 5 tests run in seconds. |
| `data` | Room (`default.db` per profile, seven record types), the vocabulary index (`index-v1.sqlite`), DataStore (device and profile, the `reader.*` settings), `ProfileStorage` folder layout, file transactions and journals, import services, `LibraryRepository`, `RoomPlaybackPositionStore` and `ReadingProgressStore` (`data/playback`), Keystore-backed `SessionSecrets`, the Hilt `ProfileComponent`. |
| `network` | `BookDownloadService` (S3 allowlist, SHA-256), `BuiltinLibraryService` (anonymous and operator routes), `AccountSession` with the Cognito login (`CognitoLoginFlow`, Custom Tabs), `AccountTranslationClient` (context, questions, pages of parallel text) with `ContextAnalysisService`, `WordExplanationService` and `DiagnosticLog`, `SyncReportService`, the catalog and `CloudAlignmentClient` (alignment jobs, their usage and deletion, the Premium answer of `GET /v1/me`). |
| `playback` | `PlaybackController` on Media3 ExoPlayer, `PlaybackSessionService` with the `MediaSession` notification and lock-screen controls, `BookPlaybackController` on the `core` timeline, `PhraseAudioPlayer`, `PlaybackPositionStore` (phase 4). |
| `reader` | The reader text engine (phase 3): `ReaderText`, `BookTextPagination`, `VerticalTranscript`, `BookPagedTranscript`, selection with handles, the dock, the "Aa" menu, the chapter picker; `ReaderDemo` in the debug source set. |
| `app` | Compose screens and view models (library, book, reader, import wizard, built-in library, backup), navigation, theme, DI (`ReaderModule` binds the reader's dictionary and activity seams), the onboarding tips (`ui/onboarding`) and the first-run tour with its anchor registry (`ui/tour`, `ui/common/Anchors.kt`), Premium (`premium`, `ui/premium`; `src/debug` and `src/release` bind the purchase store), resources, manifest, UI-test fixtures. |

Application id `com.rubleuskia.foreignlanguagelearner`, minSdk 26, targetSdk 35. Hilt for DI, Compose BOM with
Material 3, Navigation Compose with typed routes, kotlinx.serialization, detekt (with ktlint formatting rules) as the linter.

## Prerequisites

- JDK 17 (`java -version`; any distribution: Temurin, Zulu).
- Android SDK with platform 35, build-tools 35.0.0 and platform-tools. `ANDROID_HOME` must point at it, or
  `android/local.properties` must contain `sdk.dir=…` (the file is ignored by Git).

Install everything from the terminal without Android Studio (macOS, Homebrew):

```bash
brew install --cask android-commandlinetools temurin@17
export ANDROID_HOME="$HOME/Library/Android/sdk"
SDKMANAGER=/opt/homebrew/share/android-commandlinetools/cmdline-tools/latest/bin/sdkmanager
yes | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses
"$SDKMANAGER" --sdk_root="$ANDROID_HOME" "platform-tools" "platforms;android-35" "build-tools;35.0.0" "cmdline-tools;latest"
```

Add `export ANDROID_HOME="$HOME/Library/Android/sdk"` and `export PATH="$ANDROID_HOME/platform-tools:$PATH"` to the shell
profile. Android Studio installs the same SDK to the same path and can open `android/` as a project.

For an emulator (optional, about 1.5 GB):

```bash
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "emulator" "system-images;android-35;google_apis;arm64-v8a"
echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -n fll-phone -k "system-images;android-35;google_apis;arm64-v8a" -d pixel_7
```

## Build, test, run

All commands run from `android/`:

```bash
./gradlew :core:test :data:testDebugUnitTest :network:testDebugUnitTest :playback:testDebugUnitTest :app:testDebugUnitTest   # JVM tests, no device
./gradlew detekt                                   # static analysis and formatting; add --auto-correct to fix formatting
./gradlew lint                                     # Android lint (errors fail the build)
./gradlew assembleDebug                            # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease                          # what CI builds; debug-signed without the upload key (see Release)
./gradlew :app:bundleRelease                       # app/build/outputs/bundle/release/app-release.aab, what Play receives
```

Run on the emulator or a connected device:

```bash
"$ANDROID_HOME/emulator/emulator" -avd fll-phone &
./gradlew installDebug
adb shell am start -n com.rubleuskia.foreignlanguagelearner/.MainActivity
```

Compose instrumented tests (`app/src/androidTest`, the Android counterpart of `Tests/UI`): on the Gradle managed
device, which downloads the `aosp-atd` API 35 image on first use, or on a booted emulator:

```bash
./gradlew :app:pixel7Api35DebugAndroidTest
./gradlew :app:connectedDebugAndroidTest
```

They are not part of CI. Debug builds read two intent extras, the counterpart of the iOS launch arguments: a boolean
`com.rubleuskia.foreignlanguagelearner.uitesting` wipes the guest profile, and the string array
`com.rubleuskia.foreignlanguagelearner.fixtures` names the fixtures to seed (`progressive-books`, `tutorial-book`,
`builtin-library`, `learning-ux`, `onboarding`, `russian-ui`, `book-limit`, `premium`, `premium-ended`, `cover-import`; see `UiTestFixtures`). Tips and the first-run tour show in a
UI test only with the `onboarding` fixture, as with `--onboarding-fixture` on iOS. `book-limit` is an account without Premium, which is not on sale,
`premium` the same account with a stand-in Google Play that sells Premium ([purchases](../docs/PURCHASES.md#testing-without-the-stores)),
`premium-ended` with `premium` and `progressive-books`: Premium has ended, and "Text example" is a catalog book that came with it and
does not open until Premium is bought again (`PremiumEndedFlowTest` runs it on the JVM),
`cover-import` opens the book wizard (a new book or a text replacement) on a prepared example text and checks it at once, as
`--cover-import-fixture` on iOS. To start the app in that state by hand:

```bash
adb shell am start -n com.rubleuskia.foreignlanguagelearner/.MainActivity --ez com.rubleuskia.foreignlanguagelearner.uitesting true --esa com.rubleuskia.foreignlanguagelearner.fixtures progressive-books
```

The first Gradle run downloads the wrapper distribution and dependencies; later runs use the build cache and the
configuration cache (`gradle.properties`).

## Strings

Every user-visible string comes from the iOS localizations. `tools/android-strings/convert_strings.py` converts
`App/{ru,en,pl}.lproj/Localizable.strings` into `app/src/main/res/values{,-en,-pl}/strings.xml` and records the
mapping iOS key → Android resource name in `tools/android-strings/keys.json`. Plural forms come from
`Localizable.stringsdict` as `<plurals>`; the `reader` module gets its own files with the keys listed in
`tools/android-strings/reader_keys.json`. Do not edit `strings.xml` by hand: change
the iOS strings, run the script and commit all of it. CI runs the script with `--check`. Android-only strings go to
`app/src/main/res/values{,-en,-pl}/strings_android.xml`. The six bundled covers (`App/Resources/Covers`) and
`tools/android-strings/keys.json` are copied into the build by `app/build.gradle.kts`; `BookLibraryMetadata.json` by
`network/build.gradle.kts`.

The interface language (`interface.language.v1` in the device DataStore, Russian by default) is applied with
`AppCompatDelegate.setApplicationLocales` at process start and when changed in Settings; `MainActivity` is an
`AppCompatActivity` so this works on API 26–32 too.

## Profiles

`ProfileStorage` in `data` mirrors the iOS layout: the guest lives at the root of `filesDir`/`cacheDir`, accounts in
`Profiles/<id>/`. Owned entries (`default.db`, `Library`, journals, staging, trash, `ProfileDefaults.preferences_pb`)
move with the guest into an empty account exactly once (`account.guest-transferred.v1`); the derived
`VocabularyIndex` and the caches (`Activity`, `VocabularyPositions-v1`) are deleted instead. `ProfileScopeManager`
opens the Hilt `ProfileComponent` for the active profile (its Room database and profile DataStore) and closes it before
a switch.

`AccountModel` (`app/ui/account`) decides which profile is open: at launch the account stored under
`account.active-profile.v1` (else the account of a kept Cognito session, else the guest), after a sign-in the profile of
the Google or Apple account (`SignInProvider` in `core`; the two buttons of `AccountControls`), after a sign-out the guest. A switch first takes every screen away and clears its view models
(`ProfileScreens`; "Switching account…" shows instead), then closes the scope, moves the guest's data when asked, records
the profile, opens the new scope and builds the screens anew: the learner returns to the account page and sees the
result there. The close waits for work started with `launchToTheEnd` or `keepingProfileOpen` (last saves of a screen,
imports) and for the queries still running; without an open profile `ProfileServices` ends its caller as cancelled. The
sign-in itself is `CognitoLoginFlow` in a Chrome Custom Tab (`fll://operator/callback` returns through
`CognitoCallbackActivity`); a tab closed without a callback is cancelled when the activity resumes.

## Premium and the limits of the server

The rules are in [purchases](../docs/PURCHASES.md); this is where they live in the app.

- **The answer of `GET /v1/me`.** `CloudAlignmentClient.libraryAllowance()` decodes `library` (`LibraryAllowance` with `PlanLimits`
  and `ModelRequests` from `core/premium`). `RecordingPremiumBackend` keeps every answer in the DataStore of the open profile as
  `PremiumSnapshot` (`premium`, the free books, `limits`, `model_requests`, `on_sale`), which is all the app has offline.
- **Numbers.** No text of the app has a number of a plan: the screens format the parameterized strings with `PlanLimits`. They read
  them from `LocalPremiumTerms` (`PremiumTerms(onSale, limits)`), which `ProfileShell` provides from the stored snapshot of the open
  profile (`ProfileScopeManager.premiumTerms()`); the Premium page prefers the fresh answer. Without limits (a guest, an account
  that was never online) the texts without numbers are shown.
- **On sale.** Premium is offered only while `library.google_purchases` is present: `PremiumState.onSale` on the Premium page and
  in Settings, `PremiumTerms.onSale` for `PremiumOfferButton`, the one "Get Premium" button of every other screen.
- **The Premium page** (`ui/premium/PremiumScreen.kt`) shows the requests used, with Premium also the hours and the cloud storage
  from `GET /v1/book-alignments/usage` (`PremiumModel.loadUsage`; its failure only hides those lines), and the terms a buyer is told
  above the purchase buttons.
- **Books in the cloud** (`cloud/CloudStorage.kt`, `ui/cloud/CloudStorageSheet.kt`): the person's own alignment jobs, largest first,
  each with "Delete from cloud". It opens from the Premium page and from the error of the alignment screen when the storage is full
  (`CloudAlignmentState.storageFull`); the book on the device is never touched.
- **A page of parallel text** is one request: `BookAutoTranslationCoordinator` (`data/translation`) sends the sentences of a page
  that have no cached translation through `PageTranslationGateway` → `AccountTranslationClient.translatePage`
  (`POST /v1/page-translations`), split by `PageTranslationLimits`, and stores each translation under its sentence. A sentence over
  1400 UTF-16 units goes alone through the single-sentence path, which refuses it as too long. `TRIAL_EXHAUSTED`,
  `MONTHLY_LIMIT_REACHED` and `DAILY_ATTEMPTS_REACHED` stop the queue of the book until it is opened again or a newer stored
  answer shows requests left (the app asks again when it comes to the foreground, at most once in 10 minutes).

Tests on the JVM: `CloudAlignmentClientTest`, `AccountTranslationClientTest` (the contract), `BookAutoTranslationCoordinatorTest`
(pages, cache, the stop), `CloudStorageTest`, `PremiumModelTest`, `CatalogBookGateTest` (what is kept), `PremiumTermsTest` (the screens).

## CI

The `android` job in `.github/workflows/ci.yml` runs on Ubuntu with JDK 17 and the Gradle cache only when the change
touches `android/`, `Tests/Fixtures/` or `tools/android-strings/` (selection in
`tools/deployment/dotnet/ForeignLanguageLearner.Release/CiCoverage.cs`); the `Build and test` gate requires it when selected.
It runs the JVM tests of every module, detekt, lint and the release build; the instrumented tests above are a manual step.

## Release

`:app:bundleRelease` builds the app bundle with R8 (`isMinifyEnabled`, `isShrinkResources`); the obfuscation map is
`app/build/outputs/mapping/release/mapping.txt`, the Android counterpart of the dSYM. The version comes from
`-PversionName=X.Y.Z -PversionCode=N` (`0.0.1 (1)` without them). The bundle keeps all three interface languages in
the base module (`bundle.language.enableSplit = false`), because the learner switches the language in Settings.

Signing is decided in `app/build.gradle.kts`: when `ANDROID_UPLOAD_KEYSTORE_PATH`, `ANDROID_UPLOAD_KEYSTORE_PASSWORD`,
`ANDROID_UPLOAD_KEY_ALIAS` and `ANDROID_UPLOAD_KEY_PASSWORD` are set (environment variables or `-P` properties of the
same names) the Release build is signed with that upload key; otherwise with the debug keystore, so every machine and
the CI job build Release without secrets. The upload itself is `.github/workflows/publish-android.yml` (manual run:
version, version code, Play track, release status), which decodes the keystore from the `google-play` environment
secrets, runs `bundleRelease`, uploads the bundle and `mapping.txt` to the testing track and keeps both as an artifact.
Procedure, Play App Signing and promotion: [`docs/RELEASING.md`](../docs/RELEASING.md#android); owner actions in
Play Console: [`docs/PRODUCTION_CHECKLIST.md`](../docs/PRODUCTION_CHECKLIST.md#google-play-android-app). Licences of
the libraries: [`docs/THIRD_PARTY_NOTICES.md`](../docs/THIRD_PARTY_NOTICES.md).
