---
title: "Audio-session work and player callbacks"
date: 2026-10-29
status: accepted
---

# Audio-session work and player callbacks

Playback category changes and audio-session activation/deactivation run on one shared actor, away from the UI executor, because synchronous media-server calls can stall. Controllers publish play intent immediately and wait for activation before allowing seeks or rate changes to start audio. Pause, close and file replacement invalidate the activation generation; late success or failure cannot restart playback or alter a newer presentation. Now Playing ownership follows play intent immediately, so system Pause also cancels a pending start; closing another controller must not deactivate the current owner.

Periodic time, end and seek callbacks enqueue UI-executor tasks before accessing controller/player state. They retain item/seek generation checks, allowing end-of-track handlers to replace items after leaving AVFoundation callbacks. Closing an unopened player does not deactivate the shared session. Translation and dictionary saving remain independent of audio preparation and playback.
