# Accounts and per-account storage

## What a learner sees

- Without signing in the app works as before: everything belongs to the **guest** profile.
- Settings → **Account** → **Sign in with Google** opens Google's account chooser in a system sheet.
  After sign-in the app reloads on that account's own data. This is the app's only sign-in: there is no separate
  library or operator login.
- An account in the Cognito group `operator` also sees the whole built-in library and can use the operator
  backend (exams, sync reports); everyone else, signed in or not, gets the free books.
- When the cloud session ends (revoked, or 365 days after sign-in, however often the app is used), the account
  stays on screen with its data and
  the section offers **Sign in again**.
- **Switch Google account** signs in with another account; **Sign out** returns to guest data.
  Account data is never deleted by signing out: it reappears on the next sign-in with the same account.

## What is isolated

Per profile (guest and each Google account separately):

- the SwiftData store: books, dictionary, learning progress, reading vocabulary, activity, sentence translations;
- book files and import/delete journals (`Library`, `ImportStaging`, `ImportJournals`, `LibraryTrash`,
  `DeleteJournals`, `ResourceJournals`);
- derived data: the vocabulary index and the activity / vocabulary-position caches;
- learning preferences in UserDefaults with prefixes `source-language.`, `learning.` and `onboarding.`.

Shared by the device: interface language, reader appearance (`reader.*`), the personal OpenAI key, translation
model/prompt settings, the account's cloud session,
diagnostics and the content caches (catalog, word explanations).

Unfinished "Audio and text" books are kept per profile in `CloudAlignment/Drafts/<profile>`; they are not moved with the guest.

Layout: guest keeps the original locations (`Application Support/default.store`, `Application Support/Library`, …);
an account uses `Application Support/Profiles/google-<hash>/` and `Caches/Profiles/google-<hash>/`. The hash is
SHA-256 of the Google subject, so directory names do not contain the raw identifier. Code obtains every
profile-owned path from `ProfileStorage.url(_:)`; a new profile-owned location must be added to
`ProfileStorage.Item` / `CacheItem`, otherwise it is shared by all profiles and is not moved with the guest.

Inactive profiles keep their scoped UserDefaults values in `ProfileDefaults.plist` in their own root; the
standard defaults always hold the active profile's values.

## Guest data on the first sign-in

When a learner signs in and all of these hold, the app asks once:
"Move guest data to this account?"

- the current profile is the guest and has learning data (a book, dictionary entry, read word or activity);
- the Google account has no data on this device yet;
- guest data has not been moved before on this device (`account.guest-transferred.v1`).

**Move to account** moves the guest store, book files and learning preferences into the account, deletes guest
projections and caches (they rebuild), and marks the transfer as done: the guest starts empty and the question
is not asked again. The move is all-or-nothing: if any entry fails, already moved entries go back to the guest.
**Keep with guest** leaves the data with the guest; the question can appear again for the next new account.
Data is never merged into an account that already has data on this device.

This is how the existing test phone moves its pre-account data into a Google account.

## Google sign-in

- Google through the Cognito pool of `ForeignLanguageLearnerOperator-prod`: hosted login with
  `identity_provider=Google`, authorization code with PKCE (`S256`) and `state`, scopes
  `openid email profile aws.cognito.signin.user.admin`, callback `fll://operator/callback`, in an ephemeral
  `ASWebAuthenticationSession`. No Google SDK; the app never sees Google's own tokens.
- Any Google account can sign in: Cognito creates a pool user `Google_<subject>` without a role. The profile is
  keyed on the Google subject from the ID token's `identities` claim, so the profile directory does not depend on
  the pool. `cognito:groups` decides only which library routes the app calls; the backend checks the group on
  every request.
- `AccountSession` keeps the Cognito session (access and refresh tokens, subject, email, name, operator flag) in
  the Keychain (`com.rubleuskia.foreignlanguagelearner.account`), refreshes access tokens and re-reads the group
  on each refresh. The refresh token lives 365 days from sign-in (`RefreshTokenValidity` in `OperatorStack`); a
  refresh does not extend it, because the client has no refresh token rotation. Sign-out revokes the refresh token. The active profile (id, email, name) is kept in
  UserDefaults (`account.active-profile.v1`).
- Cancelling at the "Move guest data" question ends the new account's cloud session, so the guest never runs
  with another account's session.
- Sign-in is refused while a catalog download is running, so a download cannot land in the wrong profile.
- No Apple Developer Program membership is needed; a free Personal Team build works.

### Google client

The app needs no Google client ID of its own. The pool's Google identity provider uses the **Web application**
client described in [the operator guide](OPERATOR_CLOUD.md#google-oauth-client-for-the-operator-pool); while its
consent screen is in Testing, every Google account that signs in must be a test user.

## Not done yet

- Sign in with Apple (needs a paid Apple Developer team) and the App Store rule that requires it next to Google.
- Server-side accounts and sync: data stays on the device; a profile is not backed up or synced anywhere.
- Deleting an account's local data from the device (besides deleting the app).
