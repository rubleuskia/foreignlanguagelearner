---
title: "Local activity history and counting"
date: 2026-10-28
status: accepted
---

# Local activity history and counting

Activity is a fourth native tab with a language filter shared with Dictionary/Practice. Unlike training availability, its selector also includes historical activity languages after source deletion. Periods use the current device calendar/timezone with Monday-based weeks. Charts show hourly reading-word buckets for a day and daily buckets for weeks/months. Comparisons use the same elapsed portion of the preceding period. The calendar marks any recorded reading, audio or phrase-level change; a streak can end yesterday while today is unfinished.

New words are distinct canonical-language/form pairs, assigned to the earliest existing reading-knowledge date; they describe completed reading, not proven recall. Phrase promotions and reaching level 4 are distinct phrase counts within the selected period. A phrase can generate multiple promotion events, shown separately, and appears in one highest-attained-level lane. Manual promotion and preview marking-known count and are disclosed. Demotions record practice activity but do not inflate advancement; undo marks its event reverted in the same save as restoring the level. No phrase history is guessed from current levels or legacy last-change timestamps.

The additive SwiftData UserActivityEvent model stores level transitions and growing per-reader-session/day time records, independently of source models so deletion retains history. Level capture shares the existing transaction save and rollback. Time samples monotonic wall time each second while a reader is foreground or its player is actually playing in the background, never playback positions or playback-rate-adjusted duration. A foreground open reader counts as reading, including ordinary pauses. Samples over five seconds or inconsistent with the wall clock are excluded as suspension/clock changes. Foreground/audio overlap counts once; midnight samples split by local day. Saves flush every fifteen seconds and at scene changes/disappearance; unexpected termination can lose the final unflushed seconds.

Library backup v1 gains optional validated activity records with stable UUIDs; time merges by maximum duration for the same session/day and undo tombstones merge by logical OR. Other identity fields must match. Old backups do not invent or clear local history. Dictionary-only backups keep their existing dictionary/reading scope. No cloud analytics or service is added.
