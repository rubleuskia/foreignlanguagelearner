---
title: "The App Store upload is built with Xcode 27; the tests stay on Xcode 26 until the xcode-27 image runs simulators normally"
date: 2026-12-26
status: accepted
---

# The App Store upload is built with Xcode 27; the tests stay on Xcode 26 until the xcode-27 image runs simulators normally

Apple warned (ITMS-90725) that from April 2027 App Store Connect accepts only builds made with the iOS 27 SDK. The job of
`publish.yml` and the device Release job of `ci.yml` therefore run on GitHub's `xcode-27` image with `DEVELOPER_DIR` set to
Xcode 27.2. The minimum iOS stays 18.0: the SDK decides what the app is built against, not where it runs.

- **Another image, not another path.** GitHub keeps one major Xcode per image, so `macos-26` will never get Xcode 27; it lives
  on the image with the label `xcode-27` (macOS 27).
- **Xcode 27.2, not the image default.** The default is 27.1, whose simulator runtime has only the iPhone Duo; 27.3 is on the
  image only as a release candidate, and GitHub ties the simulator hangs of that image to it
  ([runner-images 15374](https://github.com/actions/runner-images/issues/15374)). Move to 27.3 when the image has its release.
- **The XCTest jobs stay on `macos-26` with Xcode 26.6 for now.** The aim was one Xcode for the tests and the upload: an app
  linked with a newer SDK gets the new behaviour of system frameworks, so tests built with the old one describe another app. On
  the image of 2026-12-26 (20261216.0451.1) it did not work: a booted simulator overloads the runner
  ([runner-images 15553](https://github.com/actions/runner-images/issues/15553)), a boot took 2–5 minutes, `xcodebuild` 3–4
  minutes to start, and the unit discovery missed its 240-second deadline twice. The owner chose to build the upload with
  Xcode 27 now and to move the tests when GitHub ships the fixed image. Rejected: waiting with everything (uploads would keep
  the old SDK for no gain), and moving everything now (the tests gate Publish iOS, so no build could be uploaded). Raising the
  deadlines was not tried: with the runner that slow the UI shards would not fit their 25 minutes either.
  The device Release job compiles the whole app with Xcode 27 on every iOS change, so code that Xcode 27 rejects is still found.
- **Tests run on an ordinary iPhone.** Xcode 27.2 has a second iOS 27.2 runtime that holds only the foldable iPhone Duo, and its
  identifier (`iOS-27-2-iPhone19-4`) sorted above the general one, so the tests would have moved to the Duo unnoticed. `IosCi.cs`
  now takes the newest general runtime, with versions compared as numbers. Testing on the Duo too is a separate decision.

A change to `.github/workflows/ci.yml` is now an iOS input (`CiCoverage.cs`): it runs the unit tests and the device Release,
and in a pull request into `main` also the UI tests. Before, a pull request that changed only the workflow ran no iOS job at
all, so a new Xcode would have been merged untested and found out at the next change to the app. The price is the full iOS
run for every edit of `ci.yml`, also one that touches only the backend or Android job; such edits are rare. `publish.yml` is
not an input: it runs only by hand, and its run always includes the tests.

This changes the Xcode and runner part of [project and release tooling](2026-09-16-project-and-release-tooling.md) and the
"CI tooling does not select UI" part of [path-scoped UI coverage](2026-11-02-path-scoped-ui-coverage.md); the rest of both
stands. How CI works: `docs/IOS_CI.md`; the release: `docs/RELEASING.md`; what is left: `docs/PRODUCTION_CHECKLIST.md`.
