---
title: "Backup identity of activity events is compared at millisecond precision on both platforms"
date: 2026-12-24
status: superseded
superseded_by: 2026-12-24-backup-dates-are-rounded-to-the-millisecond.md
---

# Backup identity of activity events is compared at millisecond precision on both platforms

A library backup carries the activity history (reading time and level changes). On restore, an event whose id is
already on the device must be the same event; otherwise the backup is rejected with "Conflicting activity identity."
That check compares the event's fields, and the date among them.

iOS stores dates as `Double` seconds (SwiftData), Android as epoch milliseconds (Room, `Converters.kt`). A backup
written on an iPhone carries sub-millisecond dates; once restored on Android and read back, the date is truncated to
the millisecond, so a second restore of the same backup on Android, and a backup that travelled iPhone → Android →
iPhone, failed as a conflict (QA 2026-12-23, PAR-01).

Decision: both platforms compare the dates of activity events truncated to the millisecond (floor, as
`Instant.toEpochMilli` does); everything else stays an exact comparison. The stored precision does not change:
iOS keeps its `Double`, Android its milliseconds, and the backup JSON keeps fractional seconds.

Alternatives considered:

- Store microseconds or nanoseconds on Android. The backup JSON encodes dates as a `Double` of seconds, whose
  precision near the current epoch is about a quarter of a microsecond, so a round trip through the file would still
  not be exact, and the comparison would stay fragile.
- Truncate every date on iOS at creation. It would change what the iOS app has stored and still leave the event
  identity dependent on how each platform writes a `Double`.

The millisecond is the coarsest precision either platform persists, so comparing there makes the identity
independent of the store and of the number of restores.
