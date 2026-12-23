---
title: "Timed transcript model"
date: 2026-09-16
status: accepted
---

# Timed transcript model

The implementation uses “transcript segment” for a timed subtitle passage. SRT and WebVTT are the synchronized formats; TXT stays selectable but untimed. Highlighting is cue-level rather than word-level, while the subtitle utility preserves word timing in JSON for inspection and future work.

Audiobook subtitle times are always local to one physical track. Global playback time is calculated from unrounded verified track durations with half-open track intervals; editable offsets are not stored. Full-book TXT has no inferred audio boundaries. Timed selection stores local cue bounds only when it also stores a `sourceTrackID`; a missing track ID on a multi-track source makes phrase audio unavailable rather than guessing the first track.
