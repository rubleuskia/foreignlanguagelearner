---
title: "Optional word timings refine phrase playback without changing reader cues"
date: 2026-10-19
status: accepted
---

# Optional word timings refine phrase playback without changing reader cues

Timed book tracks may reference a schema-v1 word-timing JSON sidecar through optional `wordTimings`. Bind it to track ID, normalized parsed subtitle text and exact audio SHA-256, validate every token and local finite ordered time, and preserve explicit zero-duration tokens. Keep ordinary cue text/highlighting for reading. Selection audio uses the first and last selected spoken-word boundaries only when every selected spoken word has a usable duration; otherwise label the existing cue range Play context. Never interpolate speech timing from character/word counts or infer timing for untimed full-book TXT.

Update phrase audio attaches validated sidecars to an existing book with immutable source/track/media identity, completion and progress. Publish uniquely named files before updating model references; a failed save restores track/dictionary values and removes the prepared files. An interruption before the save can leave unreferenced sidecars but cannot replace old media or timing references. Resolve saved selections conservatively within their recorded first cue, using a saved precise range to disambiguate repeated occurrences; ambiguous old ranges remain unchanged. New selections and successful explicit updates persist refined audio bounds through the existing dictionary backup fields. A bounded, file-revision-keyed document cache avoids parsing chapters on playback ticks. Word-level alignment improves granularity but does not certify acoustic accuracy.

Follow audio resolves contiguous layout through the destination cue and lays out its viewport before clamping the scroll target. If UITextView still exposes an older, smaller content height, raise it to the measured TextKit extent. Keep follow requests keyed by cue/document/viewport rather than estimated content-size changes, so scroll animations do not restart during lazy layout.

Phrase cards display remaining cooldown as a render-time snapshot in days/hours/minutes, rounded up to a whole minute. They use the same saved transition date and current global intervals as round selection, without a periodic timer; level 4 has no countdown.
