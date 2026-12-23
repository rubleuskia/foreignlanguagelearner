---
title: "Playback intent, speed and phrase sources"
date: 2026-09-22
status: accepted
---

# Playback intent, speed and phrase sources

The generated application Info.plist declares background audio, paired with the existing
`AVAudioSession` playback/spokenAudio category. Screen inactivity does not pause the reader.
Background playback is supported; lock-screen media controls remain outside this change.
Book reader controls use the active physical track's local position and duration; local seeks
are clamped to that track. The global timeline remains internal for persistence and cross-track
navigation. Legacy virtual-part timers display offsets from that part's start.

Playback keeps user intent separate from `AVPlayer.rate`, which may be zero while seeking or buffering. Pause clears intent so a pending seek cannot restart audio. Playback speed is owned by each controller, starts at 1×, survives pause and media open/close inside that controller, and is not persisted across screens or launches.

Phrase audio resolves only an entry's matching local source item and a finite range within the selected legacy file or exact multi-track track duration. Source identity includes the optional track ID; a multi-track entry without a valid track ID is unavailable rather than falling back to another track. Missing local media remains a text-only experience; the app does not substitute another library item or fetch media from the network.
