---
title: "Stable transitions and indivisible phrases"
date: 2026-10-31
status: accepted
---

# Stable transitions and indivisible phrases

Use UIPageViewController's native scroll transition with retained current/neighbor controllers. Do not replace page roots, clear the page cache or apply a competing page jump during a transition. Defer vocabulary/highlight updates until completion; coalesce programmatic audio destinations. Cancelling a manual swipe retains the visible controller and disables audio following without an extra reset animation.

Page boundaries prefer whole timed subtitle cues (the playback/highlight unit), or whole sentences for untimed text. Move a cue that would straddle the bottom to the next page. A cue larger than an empty page occupies that page alone with vertical overflow; never silently split its audio ownership or hide the remainder. All selections retain original UTF-16 offsets.

Follow audio lives in the bottom footer again. Reserve its footer space while it is hidden; in compact height share the page-number row so toggling following cannot change page geometry or disturb a gesture/selection.
