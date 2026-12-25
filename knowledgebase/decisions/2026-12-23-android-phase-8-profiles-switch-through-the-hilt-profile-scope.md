---
title: "Android phase 8: profiles switch through the Hilt profile scope and the guest moves, never merges"
date: 2026-12-23
status: accepted
---

# Android phase 8: profiles switch through the Hilt profile scope and the guest moves, never merges

> The relaunch of the activity is replaced by
> [the decision of 2026-12-25](2026-12-25-the-files-of-a-profile-are-touched-only-after-its-stores-are-closed.md); the rest holds.

On iOS a profile switch drops the `ProfileSession` (SwiftData container, vocabulary index), moves files, then builds
a new session and SwiftUI rebuilds the tree. On Android the counterpart is the Hilt `ProfileComponent`: `AccountModel`
(`android/app/ui/account`) closes the active scope through `ProfileScopes` (which first stops `LibraryStartup`, the
job that reads the database and the vocabulary index), moves or deletes files while nothing holds them, records the
new profile and opens a fresh scope. Screens and view models cannot be re-pointed at a new scope, so the completed
switch relaunches the activity (`AccountHost`: a new task with `FLAG_ACTIVITY_CLEAR_TASK`); `Activity.recreate()`
would keep the view models and their flows on the closed database. Other choices:

- The guest transfer *moves* the guest's owned entries (`default.db` with its WAL and SHM, `Library`, the journals,
  staging, trash, `ProfileDefaults.preferences_pb`) into an empty account exactly once per device
  (`account.guest-transferred.v1`); the derived `VocabularyIndex` and the caches are deleted and rebuilt. A copy
  would leave two diverging libraries, and iOS moves too. Profile settings need no capture/restore step as on iOS:
  each profile's DataStore file lives in its own root and the scope opens the right one.
- The active profile is stored under the iOS key `account.active-profile.v1` as the same JSON; at launch the stored
  account wins, a kept cloud session without a stored profile is adopted, and an account whose cloud session ended
  stays on screen ("Sign in again") so its local data is not hidden.
- "Enable cloud analysis" (`contextAnalysis.cloudEnabled`) is a device setting, not a profile setting: on iOS the key
  sits in the standard defaults outside the profile-scoped prefixes. `CloudAnalysisAvailability` reads a `StateFlow`
  kept in step with the DataStore so the check never blocks a request.
- "Switch Google account" opens Cognito's `/logout` first (a Custom Tab keeps the hosted-UI cookies) and starts the
  sign-in when the activity resumes after the redirect; without a cloud session the sign-in starts at once.
- "Delete account data from this device" exists only on Android for now: it signs out and removes `Profiles/<id>/`.
  Deleting the Cognito user and server data still needs the shared backend route in the production checklist.
