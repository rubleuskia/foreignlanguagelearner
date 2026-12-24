# Third-party notices

## iOS app

### ZIPFoundation

The iOS app uses ZIPFoundation 0.9.19 to inspect and stream ZIP entries during local audiobook import.

ZIPFoundation is Copyright © 2017–2024 Thomas Zoechling and the ZIPFoundation contributors and is distributed under the MIT License. The source and license are available at <https://github.com/weichsel/ZIPFoundation/tree/0.9.19>.
The app shows the notice in Settings → **Licenses** (`App/Views/LicensesView.swift`); add every new shipped library there too.

## Android app

The libraries below are the dependencies declared in `android/gradle/libs.versions.toml` and the modules'
`build.gradle.kts`; versions are the pinned ones. Everything that ships in the app is distributed under the Apache
License 2.0 unless noted; test and build tooling is listed separately and is not part of the app.

### Shipped in the app

| Library | Version | Use | Licence |
| --- | --- | --- | --- |
| Kotlin standard library, Jetpack Compose compiler plugin, kotlinx.serialization plugin (JetBrains) | 2.2.21 | language and compiler | Apache-2.0 |
| kotlinx.coroutines (`core`, `android`, `play-services`) | 1.10.2 | asynchronous work; the Play Services bridge awaits ML Kit tasks | Apache-2.0 |
| kotlinx.serialization JSON | 1.9.0 | the portable formats shared with iOS (book package, dictionary JSON v3, library backup) and the backend requests | Apache-2.0 |
| AndroidX: Core KTX 1.16.0, AppCompat 1.7.1, Activity Compose 1.10.1, Lifecycle 2.9.4, Navigation Compose 2.9.8, Room 2.7.2, DataStore Preferences 1.1.7, Browser (Custom Tabs) 1.8.0, ExifInterface 1.4.1 | see list | app shell, navigation, database, settings, the Cognito sign-in tab, cover orientation | Apache-2.0 |
| Jetpack Compose (BOM 2025.06.01): UI, Foundation, Material 3, Material 3 adaptive navigation suite, Material icons extended, UI tooling preview | BOM 2025.06.01 | every screen and the reader text engine | Apache-2.0 |
| AndroidX Media3 (`exoplayer`, `session`, `ui`) | 1.8.1 | audio and video playback, the media session notification and lock-screen controls | Apache-2.0 |
| Google ML Kit on-device Translation (`com.google.mlkit:translate`) | 17.0.3 | on-device translation (en/fr/es/de/it/pl → ru); the language models are downloaded by Google Play services at the learner's request | Google APIs Terms of Service and the ML Kit Terms of Service (<https://developers.google.com/ml-kit/terms>); closed source |
| Google Play Billing Library (`com.android.billingclient:billing`) | 9.2.1 | buying Premium in Google Play | Android Software Development Kit License (<https://developer.android.com/studio/terms.html>); closed source |
| Apache Commons Compress | 1.28.0 | reading and writing ZIP packages (CRC, unix modes, streaming) | Apache-2.0 |
| OkHttp (Square) | 4.12.0 | HTTP client for the account backend, S3 downloads and the catalog | Apache-2.0 |
| Dagger Hilt (`hilt-android`) and AndroidX Hilt Navigation Compose | 2.57.2 / 1.2.0 | dependency injection, the per-profile component | Apache-2.0 |

The Android app also contains, copied at build time from this repository, the six bundled covers
(`App/Resources/Covers`, original illustrations) and the iOS key map of
`tools/android-strings`; none of these is third-party.

Apache License 2.0 text: <https://www.apache.org/licenses/LICENSE-2.0>. The Kotlin and AndroidX distributions carry
their own `NOTICE` files; where a library's `NOTICE` adds attributions they apply to the app's distribution as well.

### Tests and build only (not shipped)

| Library | Version | Use | Licence |
| --- | --- | --- | --- |
| Robolectric | 4.15.1 | JVM tests of Room, SQLite and the Compose screens | MIT |
| JUnit 5 (Jupiter, Platform) | 5.14.5 | `core` tests | EPL-2.0 |
| JUnit 4 | 4.13.2 | Android module tests | EPL-1.0 |
| AndroidX Test (`core-ktx`, `runner`, `junit`, Espresso core), Compose UI test (`ui-test-junit4`, `ui-test-manifest`), Hilt testing | 1.6.1 / 1.6.2 / 1.2.1 / 3.6.1, BOM, 2.57.2 | Robolectric and instrumented tests | Apache-2.0 |
| OkHttp MockWebServer | 4.12.0 | network client tests | Apache-2.0 |
| Android Gradle Plugin 8.13.2, KSP 2.2.21-2.0.5, Hilt Gradle plugin, detekt 1.23.8 with `detekt-formatting` (ktlint rules) | see list | build, annotation processing, static analysis | Apache-2.0 (ktlint: MIT) |
| `r0adkll/upload-google-play` (GitHub Action) | 1.1.5 | uploads the bundle to Google Play from `publish-android.yml` | MIT |

Not used, although the implementation plan once listed them: AppAuth-Android (the sign-in uses Custom Tabs with the
iOS Cognito client directly) and Vico (the activity chart is drawn on a Compose `Canvas`).
