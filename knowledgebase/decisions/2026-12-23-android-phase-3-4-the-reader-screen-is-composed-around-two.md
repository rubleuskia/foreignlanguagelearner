---
title: "Android phase 3/4: the reader screen is composed around two seams, dictionary and activity"
date: 2026-12-23
status: accepted
---

# Android phase 3/4: the reader screen is composed around two seams, dictionary and activity

`ReaderScreen` is one Compose screen over one `@HiltViewModel ReaderViewModel`; the view model owns the
`BookPlaybackController`, the transcript loading, the vocabulary marks, the completion flow and the reading state, and
the composables only render `ReaderUiState` and call back. Everything the reader needs from layers built by other PRs
goes through two small interfaces in `app/ui/reader/ReaderServices.kt`: `ReaderDictionaryActions` (is the selection in
the dictionary, add it with the track and audio range, undo, the quick translation flow, whether "Explain" has a sheet)
and `ReaderActivityTracking` (`startReading` / `startListening` / `stop`). `app/di/ReaderModule.kt` binds no-ops; the
dictionary and activity PRs replace the two `@Binds` lines with their coordinators and touch nothing else in the reader.
The profile services and the players are injected as `ReaderEnvironment` / `ReaderPlayers` for the same reason: the
view-model tests build them over in-memory Room and a fake `SimpleBasePlayer` without Hilt.

Other choices: the reader hides the shell's `TopAppBar` (like the import wizards) and draws its own, because the chapter
button, the "Aa" menu and the completion menu live there on iOS; playback positions are written by
`RoomPlaybackPositionStore` in one Room transaction (read, apply, upsert) so the track-end completion written by
`ReadingVocabularyStore` and the five-second autosave cannot lose each other's fields; the "Report a sync issue" item
shows the iOS thank-you alert without sending anything until the sync report client exists; the three reader settings
iOS does not persist (`reader.auto-translate`, `reader.differentiate-without-color`, `reader.follow-audio`) are
Android-only DataStore keys so a profile backup carries them, while iOS keeps auto-translation per session, reads
"differentiate without colour" from the system and always starts a chapter following the audio.
