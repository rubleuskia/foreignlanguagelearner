---
paths:
  - "android/**"
---

# Android app

- Build, modules, tests, emulator and release: `android/README.md`. JVM tests:
  `./gradlew :core:test :data:testDebugUnitTest :network:testDebugUnitTest :playback:testDebugUnitTest :app:testDebugUnitTest`;
  `./gradlew detekt lint` before a PR.
- The app copies the iOS app function for function; the phase plan, the inventory and the deliberate differences
  (ML Kit, Custom Tabs, share intent, Material 3, Room) are in `docs/ANDROID_IMPLEMENTATION_PLAN.md` and
  `knowledgebase/decisions/`.
- Kotlin rules (typed JSON through `@Serializable`, Room repositories return entities, Compose screens without business
  logic): `docs/CODING_RULES.md`.
- Strings in `android/*/src/main/res/values*/strings.xml` are generated from the iOS `Localizable.strings` by
  `tools/android-strings/`; change the iOS strings and regenerate.
- Golden fixtures in `Tests/Fixtures/` are the compatibility contract with iOS; `core` tests read them.
