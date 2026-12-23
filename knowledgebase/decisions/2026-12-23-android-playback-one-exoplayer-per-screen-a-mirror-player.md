---
title: "Android playback: one ExoPlayer per screen, a mirror player behind the media session, clips stop by position"
date: 2026-12-23
status: accepted
---

# Android playback: one ExoPlayer per screen, a mirror player behind the media session, clips stop by position

The Android player keeps the iOS shape rather than adopting the Media3 "one player, one session, controllers in
the UI" template: every screen that plays sound (the book reader, the selection dock, the dictionary entry, the
practice card) gets its own `PlaybackController` on its own ExoPlayer, as every iOS view has its own `AVPlayer`,
and one of them is the "now playing" owner. The `MediaSession` therefore does not wrap any ExoPlayer: its player is
`NowPlayingPlayer`, a `SimpleBasePlayer` that mirrors the owner's `State` (title, book, clip-relative elapsed time
and duration, play intent, rate) and forwards play/pause, seek and ±10 s to `PlaybackController.performRemote`,
exactly what `MPNowPlayingInfoCenter` and `MPRemoteCommandCenter` did. Switching the session's player when the
owner changes, or routing every screen through one shared ExoPlayer, would have needed either a second state
machine or a redesign of the iOS flows that the reader screens copy. Audio focus and `ACTION_AUDIO_BECOMING_NOISY`
are handled in the shared `AndroidPlaybackAudioSession`, not by ExoPlayer's own handlers, so an interruption pauses
the owner through the same path as the iOS session notifications and clears the play intent the same way.

Clips: a phrase `[start, end)` sets `ClippingConfiguration.endPositionMs` (the hard stop `forwardPlaybackEndTime`
gave AVPlayer) and the controller's 200 ms tick stops 30 ms before `end`, marks the clip as reached and replays
from `start` on the next play; positions stay absolute in the file, so the reader's highlighting and the stored
timings need no translation. Seek completion is derived from the player state after `seekTo` (ready or ended means
settled, idle with an error means failed), since Media3 has no seek callback. Playback positions go through a
`PlaybackPositionStore` interface with an in-memory default; the data layer implements it on the library
repository in a later PR, so the controller never sees Room.
