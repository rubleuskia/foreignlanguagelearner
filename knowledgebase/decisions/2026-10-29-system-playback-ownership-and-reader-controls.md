---
title: "System playback ownership and reader controls"
date: 2026-10-29
status: accepted
---

# System playback ownership and reader controls

All audio uses the shared PlaybackController integration with MPNowPlayingInfoCenter and MPRemoteCommandCenter. The most recently played controller owns the app's system media session and pauses the previous owner through its coordinator. Pausing retains the session for remote resume; closing clears it only for its owner and does not deactivate another player's audio session. Register remote commands and audio interruption/route notifications once per app process, routing to a weak current owner. Book commands enter BookPlaybackController so playback intent, chapter progression and seeks stay consistent. Clip metadata and remote scrubbing use a zero-based clip timeline while the player retains source-file times. Publish actual playback rate, elapsed time, duration and human-readable book/chapter or phrase metadata. iOS controls presentation on Lock Screen, Control Center, Dynamic Island and compatible widgets; no widget extension or duplicate Live Activity is added.

A shared local reader.font-scale preference provides 75–175% text sizing in 12.5% steps in both reader implementations, composed with the system Dynamic Type size. Restyling waits for text selection to finish, keeps the visible passage when following is off and invalidates the audio-follow layout when needed. Compact-height phone layouts use a horizontal player and hide secondary vocabulary/tutorial chrome to preserve reading space; accessibility text sizes retain the vertical player. Practice reveal remains optional through a large accessible hint button and is also available by tapping the card; the translation region can hide the answer. Revealed cards display swipe direction hints alongside the existing answer buttons.
