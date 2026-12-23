---
title: "Android app on Kotlin and Compose, minSdk 26, same data and backend as iOS"
date: 2026-12-22
status: accepted
---

# Android app on Kotlin and Compose, minSdk 26, same data and backend as iOS

The second client is a native Android app in the same repository (`android/`), built on Kotlin 2.x, Jetpack Compose
with Material 3, Room, DataStore, Media3, ML Kit on-device translation, AppAuth against the same Cognito client and
callback, Hilt, kotlinx.serialization and Apache Commons Compress, as laid out in
[`docs/ANDROID_IMPLEMENTATION_PLAN.md`](../../docs/ANDROID_IMPLEMENTATION_PLAN.md) (section 3). minSdk is 26 (Android 8):
`java.time`, ICU `BreakIterator` and the adaptive icon are available without compatibility code, and the plan's
open question about Android 7 devices is answered in favour of the simpler codebase. targetSdk is 35. The portable
formats and the backend contracts are shared with iOS byte for byte; `core` is a pure JVM module so that the
compatibility tests run without a device. The guest-to-account transfer and the profile folder layout copy the iOS
rules (`ProfileStorage.swift`), with `default.db` and `ProfileDefaults.preferences_pb` in place of the SwiftData store
and the plist. Until the first Google Play publication, breaking changes in the Android app are acceptable without
migrations, as for iOS before the App Store.
