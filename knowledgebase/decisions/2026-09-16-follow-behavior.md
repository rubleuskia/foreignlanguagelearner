---
title: "Follow behavior"
date: 2026-09-16
status: accepted
---

# Follow behavior

Automatic transcript following pauses during manual scrolling or text selection. The learner can resume it with “Follow audio.” Overlapping timed segments use the most recently started segment until it ends; gaps have no highlight.

Follow measures the first visual line of the active cue using TextKit 1 after layout. During playback it leaves that line stationary within 35–60% of the usable viewport, otherwise moving it to 40% with native interruptible scroll animation. Geometry changes recalculate the destination without animation; Reduce Motion disables animation. The follow cache includes content size and measured line geometry, and is recorded before scrolling to avoid reentrant layout. Long cues remain cue-level: no within-cue timing is inferred. A user-created nonempty selection pauses playback once and disables follow; moving selection handles does not repeat the pause. Explicit Follow clears the selection and returns to the reading anchor without starting playback. Playback resume and seek actions also invalidate the previous follow destination. Document identity includes cue ranges and source mappings so equal transcript text with changed timing cannot reuse stale highlight or scroll state.
