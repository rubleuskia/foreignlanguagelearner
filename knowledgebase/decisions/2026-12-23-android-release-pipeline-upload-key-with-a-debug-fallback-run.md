---
title: "Android release pipeline: upload key with a debug fallback, run number as versionCode, testing tracks only"
date: 2026-12-23
status: accepted
---

# Android release pipeline: upload key with a debug fallback, run number as versionCode, testing tracks only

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
