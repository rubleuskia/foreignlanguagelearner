---
title: "Every date in a backup or dictionary file is rounded to the nearest millisecond on both platforms"
date: 2026-12-24
status: accepted
supersedes: 2026-12-24-activity-events-are-the-same-event-at-millisecond-precision.md
---

# Every date in a backup or dictionary file is rounded to the nearest millisecond on both platforms

The superseded decision compared the dates of activity events truncated to the millisecond and left the dates themselves
alone. That was not enough: a file carries a date as a `Double` of seconds, which falls a hair below or above the
millisecond it stands for (16.270 reads as 16.269999981). Truncated, about half of all dates moved by one millisecond, so
Android rejected its own backup on the same phone with "Conflicting activity identity." (QA 2026-12-24, R2-PAR-01), and a
repeated restore on iOS added a second copy of the studied word sets.

Decision: both platforms round every date of the library backup and the dictionary file to the nearest millisecond when
they write it and when they read it (`Date.roundedToMilliseconds`, `Instant.roundedToMilliseconds`). Events and word sets
are compared after that rounding. Rounding gives the same `Double` for the same millisecond, whether it came from a number
or from ISO 8601 text.

Alternatives considered:

- Compare with a tolerance. Two different events a millisecond apart would count as one, and equality would stop being
  transitive.
- Round only on Android. A backup that iOS restores twice would still duplicate word sets, and a file that travels
  iPhone → Android → iPhone would still differ.
