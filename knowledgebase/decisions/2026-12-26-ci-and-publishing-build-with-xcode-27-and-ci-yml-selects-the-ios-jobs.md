---
title: "CI and publishing build with Xcode 27 on the xcode-27 image, and a change to ci.yml selects the iOS jobs"
date: 2026-12-26
status: accepted
---

# CI and publishing build with Xcode 27 on the xcode-27 image, and a change to ci.yml selects the iOS jobs

Apple warned (ITMS-90725) that from April 2027 App Store Connect accepts only builds made with the iOS 27 SDK. The iOS jobs of
`ci.yml` and the job of `publish.yml` therefore run on GitHub's `xcode-27` image with `DEVELOPER_DIR` set to Xcode 27.2. The
minimum iOS stays 18.0: the SDK decides what the app is built against, not where it runs.

- **Another image, not another path.** GitHub keeps one major Xcode per image, so `macos-26` will never get Xcode 27; it lives
  on the image with the label `xcode-27` (macOS 27).
- **Xcode 27.2, not the image default.** The default is 27.1, whose simulator runtime has only the iPhone Duo; 27.3 is on the
  image only as a release candidate, and GitHub ties the simulator hangs of that image to it
  ([runner-images 15374](https://github.com/actions/runner-images/issues/15374)). Move to 27.3 when the image has its release.
- **Tests run on an ordinary iPhone.** The image has a second iOS 27.2 runtime that holds only the foldable iPhone Duo, and its
  identifier (`iOS-27-2-iPhone19-4`) sorted above the general one, so the tests would have moved to the Duo unnoticed. `IosCi.cs`
  now takes the newest general runtime, with versions compared as numbers. Testing on the Duo too is a separate decision.
- **Tests and the upload use the same Xcode.** Testing with Xcode 26 and publishing with Xcode 27 was rejected: an app linked
  with a newer SDK gets the new behaviour of system frameworks, so the tests would describe another app.

A change to `.github/workflows/ci.yml` is now an iOS input (`CiCoverage.cs`): it runs the unit tests and the device Release,
and in a pull request into `main` also the UI tests. Before, a pull request that changed only the workflow ran no iOS job at
all, so a new Xcode would have been merged untested and found out at the next change to the app. The price is the full iOS
run for every edit of `ci.yml`, also one that touches only the backend or Android job; such edits are rare. `publish.yml` is
not an input: it runs only by hand, and its run always includes the tests.

This changes the Xcode and runner part of [project and release tooling](2026-09-16-project-and-release-tooling.md) and the
"CI tooling does not select UI" part of [path-scoped UI coverage](2026-11-02-path-scoped-ui-coverage.md); the rest of both
stands. How CI works: `docs/IOS_CI.md`; the release: `docs/RELEASING.md`.
