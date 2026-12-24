---
title: "CI compiles the iOS device Release only for iOS changes"
date: 2026-12-24
status: accepted
---

# CI compiles the iOS device Release only for iOS changes

The device Release job ran on every push and the aggregate gate always required it. When GitHub had no macOS runner, the
job was cancelled, CI failed, and a commit without any iOS change got no backend release tag.

The job now follows the same selection as the simulator unit tests (`run_ios_tests`, `CiCoverage.cs`). The gate requires
`success` when it is selected and `skipped` otherwise, so a cancelled job on an iOS change still fails CI. A backend tag
therefore no longer says that the iOS app at that commit compiles: an earlier iOS commit may have failed CI. This is
acceptable because the tag selects backend code only, and the iOS publication (`publish.yml`) is a manual run, which
always selects the iOS jobs.

Rejected: tagging by the backend job alone. It would also cover commits that change both the app and the backend, but
Cloud Control accepts only a fully successful CI run, and that check would have to be weakened. For such commits rerun
the failed jobs; the tag is created after the rerun succeeds.

This changes the "device Release is always required" part of
[UI tests before merge, unit/Release checks after merge](2026-11-02-ui-tests-before-merge-unit-release-checks-after-merge.md)
and of [path-scoped UI coverage](2026-11-02-path-scoped-ui-coverage.md); the rest of both stands. How CI works: `docs/IOS_CI.md`.
