---
title: "Android phase 2: data layer copies the iOS services; UI tests on an emulator, not in CI"
date: 2026-12-22
status: accepted
---

# Android phase 2: data layer copies the iOS services; UI tests on an emulator, not in CI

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
