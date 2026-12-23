---
title: "Android activity chart on a Compose `Canvas`; the statistics cache also refreshes on every write"
date: 2026-12-23
status: accepted
---

# Android activity chart on a Compose `Canvas`; the statistics cache also refreshes on every write

The Activity dashboard has one bar chart (new reading words per hour or per day) with a tapped-bar annotation. It is
drawn on a Compose `Canvas` with `drawText`, not with Vico or another chart library (the plan listed both). A
library would add a dependency and its own theming, axis and selection model for one chart whose look is fixed by
the iOS screen; the custom drawing is about 150 lines, uses the theme colours directly and keeps the bucket
geometry trivially testable. If a second, interactive chart ever appears, revisit.

The statistics cache keeps the iOS shape (`core.activity.ActivityStatisticsCache`: a snapshot loaded once, a disk
copy in `Caches/Activity/statistics-v1.json`, an explicit refresh), but on Android every write through
`ActivityHistoryRepository` marks the snapshot stale and the dashboard's view model also observes the Room table, so
a practice answer or a saved reading session shows up without pull-to-refresh. iOS lets the screen go stale until the
user pulls because SwiftData has no cheap change signal; Room's `Flow` is that signal, and the reload is bounded by
the same coalescing loader. The disk file format is unchanged and byte-compatible.

The time recorder gets the process lifecycle from `ProcessLifecycleOwner` through one app-wide `ActivityTracking`
facade that the reader and playback screens will inject (`startReading`, `startListening`, `stop`), instead of each
screen wiring its own lifecycle observer as the iOS view modifier does: one session at a time, reading counts in the
foreground, listening in the background too, and a profile switch cancels the driver with the profile scope.
