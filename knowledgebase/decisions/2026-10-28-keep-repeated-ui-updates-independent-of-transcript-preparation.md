---
title: "Keep repeated UI updates independent of transcript preparation"
date: 2026-10-28
status: accepted
---

# Keep repeated UI updates independent of transcript preparation

Audio controls in dictionary details, selection translation, practice and the boundary editor resolve sources from immutable value snapshots on a detached worker. Snapshot identity includes source text/ranges, manual overrides, source resources, resource revision and timing-sidecar filenames; it excludes translations, notes, playback positions and completion flags. SwiftData objects remain on their owning executor. Reuse the completed result for an unchanged request, hide stale controls while a different request loads, and discard results from cancelled presentations.

Transcript reading/parsing in the book reader and construction of legacy reader documents run on workers when the resource/chapter changes, rather than on playback updates. Prepared word-explanation rows are tied to their actual text/context/language input, independently of disclosure expansion. Library search owns its local state below dictionary phrase-count aggregation so keystrokes do not regroup all saved phrases. Saved audio selection lookup searches the saved cue plus enough following words to complete a cross-cue selection, preserving ambiguity and exact-range rules without scanning the rest of the chapter.
