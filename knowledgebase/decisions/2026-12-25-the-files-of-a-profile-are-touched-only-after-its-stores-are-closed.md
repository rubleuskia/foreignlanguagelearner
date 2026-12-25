---
title: "The files of a profile are touched only after its stores are closed"
date: 2026-12-25
status: accepted
---

# The files of a profile are touched only after its stores are closed

Changing the account moves or deletes the files of a profile (guest transfer, account deletion). Moving a SQLite file under an open
connection leaves a store that does not open: on iOS a guest transfer during a library export did exactly that, because the switch
waited a fixed 300 ms. Both platforms now go through the same steps: take the screens away, end the work of the profile and wait
for it, close its stores, touch the files, open the next profile.

- **iOS** (`AccountModel.closeSession`): background reads of the store go through `ProfileStoreReads`, which can cancel them and wait;
  a read started past it is unknown to the switch. A weak reference to the `ModelContainer` tells that nothing holds the store. If it is
  still held after 5 seconds, a guest transfer is refused with the guest's data in place; signing out is not refused, since it moves nothing.
- **Android** (`ProfileScopeManager.close`, `ProfileScreens`): the view models of the profile's screens live in their own
  `ViewModelStore`, cleared before the profile closes; the close waits for running queries, last saves and imports. This replaces the
  relaunch of the activity in
  [the phase 8 decision](2026-12-23-android-phase-8-profiles-switch-through-the-hilt-profile-scope.md): with it a tap during the switch
  could ask for a profile that was not open and end the app, and the account page lost the result of the switch.

**Deletion is recorded before it is done.** Once the server has confirmed that the account is deleted, the device writes its id to
`account.files-to-delete.v1`. An app closed at any later moment opens the guest at the next launch, without the consent of the deleted
account, and deletes the files then. Signing in to that account again cancels the deletion. Nothing is recorded before the server
confirms, so an app closed while it waits for the answer keeps the account on screen.

Alternative considered: a longer fixed pause. It would still be a guess, and slower in the ordinary case, where the store closes in 50–140 ms.
