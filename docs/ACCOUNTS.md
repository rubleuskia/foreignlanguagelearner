# Accounts and per-account storage

## What a learner sees

- Without signing in the app works as before: everything belongs to the **guest** profile.
- Settings → **Account** → **Sign in with Google** opens Google's account chooser in a system sheet.
  After sign-in the app reloads on that account's own data.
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
model/prompt settings, the operator library session, cloud alignment jobs, the Apple/subscription cloud session,
diagnostics and the content caches (catalog, word explanations).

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

- OAuth 2.0 authorization code with PKCE (`S256`), `state` and `nonce`, scopes `openid email profile`,
  `prompt=select_account`, in an ephemeral `ASWebAuthenticationSession`. No Google SDK and no client secret.
- The ID token comes straight from `https://oauth2.googleapis.com/token`; the app checks `iss`, `aud`, `exp`,
  `nonce` and a non-empty `sub`, and ignores an unverified email. The signature is not checked on the device:
  a backend that trusts this identity must verify the JWT against Google's keys itself.
- No Google tokens are stored. The active profile (id, email, name) is kept in UserDefaults
  (`account.active-profile.v1`).
- Sign-in is refused while a catalog download is running, so a download cannot land in the wrong profile.
- No Apple Developer Program membership is needed; a free Personal Team build works.

### Configure the client ID

1. In Google Cloud Console → APIs & Services → OAuth consent screen, configure the app (External, testing mode is
   enough; add test users).
2. Credentials → Create credentials → OAuth client ID → **iOS**, bundle ID `com.rubleuskia.foreignlanguagelearner`
   (or the one you sign with).
3. Put the client ID (`<number>-<suffix>.apps.googleusercontent.com`) into `GOOGLE_OAUTH_CLIENT_ID` in
   `project.yml`, run `bash scripts/bootstrap.sh` and build. The client ID is public, not a secret.

With an empty `GOOGLE_OAUTH_CLIENT_ID` the account section says Google sign-in is not configured and the app
runs as guest only.

## Not done yet

- Sign in with Apple (needs a paid Apple Developer team) and the App Store rule that requires it next to Google.
- Server-side accounts and sync: data stays on the device; a profile is not backed up or synced anywhere.
- Deleting an account's local data from the device (besides deleting the app).
