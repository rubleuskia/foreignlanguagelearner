---
title: "Deleting an account removes the sign-in last and keeps the used limits under a hash"
date: 2026-12-24
status: accepted
---

# Deleting an account removes the sign-in last and keeps the used limits under a hash

- One synchronous route, `DELETE /v1/me`, deletes jobs, files, feedback and then the Cognito user. With the sign-in last, any failure is
  repaired by pressing the button again. A queue or a state machine for the deletion was rejected: one person's data is small.
- The Cognito user is deleted with the person's own access token, so no Lambda has the right to delete users.
- The route is in the `BookApi` Lambda, because only it reaches the files; the operator stack cannot refer to the alignment stack, which
  depends on it. The Lambda may delete only under `books/user-*`.
- Used free places, limits and Premium stay under the trial key, a hash. Deleting them was rejected: recreating the account would give a
  new free trial, and a person whose subscription is still charged would lose Premium.
- The app deletes the local profile only after the server confirmed. The opposite order could leave a server account the learner believes deleted.
- Operators cannot delete their account in the app, because their jobs are the shared library's.
- A queue message whose person-owned job is missing counts as finished; a missing shared job stays an error.

Details: [accounts](../../docs/ACCOUNTS.md#deleting-an-account).
