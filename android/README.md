# Android app

The Android client of Foreign Language Learner: a functional copy of the iOS app (`App/`) on Kotlin and Jetpack
Compose. The plan, the inventory of what is copied and the phases are in
[`docs/ANDROID_IMPLEMENTATION_PLAN.md`](../docs/ANDROID_IMPLEMENTATION_PLAN.md). This directory is phase 0: the
Gradle skeleton, the four-tab shell, the theme, generated string resources, profile storage and CI.

## Modules

| Module | What lives there |
| --- | --- |
| `core` | Pure Kotlin/JVM: models, portable formats, algorithms. No Android dependencies; JUnit 5 tests run in seconds. |
| `data` | Room (`default.db` per profile), DataStore (device and profile), `ProfileStorage` folder layout, Keystore-backed `SessionSecrets`, the Hilt `ProfileComponent`. |
| `network` | Cognito, API clients, S3 downloads (phase 5+). Empty for now. |
| `playback` | Media3 player and service (phase 4). Empty for now. |
| `reader` | Pagination, selection, underlines (phase 3). Empty for now. |
| `app` | Compose screens, navigation, theme, DI, resources, manifest. |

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
./gradlew :core:test :data:testDebugUnitTest      # unit tests (JVM, no device)
./gradlew detekt                                   # static analysis and formatting; add --auto-correct to fix formatting
./gradlew lint                                     # Android lint (errors fail the build)
./gradlew assembleDebug                            # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease                          # what CI builds; unsigned
```

Run on the emulator or a connected device:

```bash
"$ANDROID_HOME/emulator/emulator" -avd fll-phone &
./gradlew installDebug
adb shell am start -n com.rubleuskia.foreignlanguagelearner/.MainActivity
```

The first Gradle run downloads the wrapper distribution and dependencies; later runs use the build cache and the
configuration cache (`gradle.properties`).

## Strings

Every user-visible string comes from the iOS localizations. `tools/android-strings/convert_strings.py` converts
`App/{ru,en,pl}.lproj/Localizable.strings` into `app/src/main/res/values{,-en,-pl}/strings.xml` and records the
mapping iOS key → Android resource name in `tools/android-strings/keys.json`. Do not edit `strings.xml` by hand: change
the iOS strings, run the script and commit all of it. CI runs the script with `--check`. Android-only strings go to
`app/src/main/res/values/strings_android.xml`.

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

## CI

The `android` job in `.github/workflows/ci.yml` runs on Ubuntu with JDK 17 and the Gradle cache only when the change
touches `android/`, `Tests/Fixtures/` or `tools/android-strings/` (selection in
`tools/deployment/dotnet/ForeignLanguageLearner.Release/CiCoverage.cs`); the `Build and test` gate requires it when selected.
