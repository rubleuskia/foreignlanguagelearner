# Accounts and per-account storage

## What a learner sees

- The first launch of the iOS app shows a screen with **Sign in with Apple**, **Sign in with Google** and **Continue as a guest**
  (`SignInWelcomeView`). It is shown once per device; a sign-out leads to the guest's library, not back to it.
- Without signing in everything belongs to the **guest** profile.
- On iOS the page of a catalog book, **Ask** in the reader and "How to get translations" offer a guest the same sign-in (`SignInSheet`). An account whose session has ended is offered "Sign in again" in Settings and on the Premium page. After a
  sign-in on the page of a book the catalog opens on that book again (`CatalogModel.bookToReturnTo`): a change of account rebuilds every screen.
- Settings → **Account** → **Sign in with Google** or **Sign in with Apple** opens the provider's page in a system sheet (iOS) or a
  Chrome Custom Tab (Android). After sign-in the app reloads on that account's own data. There is no separate library or operator login.
  On Android both buttons stand wherever the app offers a sign-in: the account page, Settings, "How to get translations", feedback and the
  Premium page.
- A Google and an Apple account of one person are two accounts, each with its own data, free requests and Premium. They are never
  joined by email: Apple may give a private relay address. The same Apple or Google account is the same account in both apps, so
  Premium bought on an iPhone with an Apple account works on Android after **Sign in with Apple**.
- An account in the Cognito group `operator` also sees the whole built-in library and can use the operator
  backend (exams, sync reports); everyone else who signs in chooses three books of the catalog; a guest only sees it.
- When the cloud session ends (revoked, or 365 days after sign-in, however often the app is used), the account
  stays on screen with its data and
  the section offers **Sign in again**.
- **Switch account** (Android: **Switch Google account** for a Google account) signs in with another account; **Sign out** returns to
  guest data. On Android the switch signs in with the provider of the open account; the other provider is reached through **Sign out**.
  Account data is never deleted by signing out: it reappears on the next sign-in with the same account.

## What is isolated

Per profile (guest and each account separately):

- the SwiftData store: books, dictionary, learning progress, reading vocabulary, activity, sentence translations;
- book files and import/delete journals (`Library`, `ImportStaging`, `ImportJournals`, `LibraryTrash`,
  `DeleteJournals`, `ResourceJournals`);
- derived data: the vocabulary index and the activity / vocabulary-position caches;
- learning preferences in UserDefaults with prefixes `source-language.`, `learning.` and `onboarding.`;
- for an account, what the backend last said about Premium (`PremiumSnapshot.json` on iOS, `premium.snapshot.v1` in the profile's
  DataStore on Android), by which catalog books [close when Premium ends](PURCHASES.md#when-premium-ends). A guest has none.

Shared by the device: whether the first screen was shown, interface language, reader appearance (`reader.*`), the personal OpenAI key, translation
model/prompt settings, the account's cloud session,
diagnostics and the content caches (catalog, word explanations).

Unfinished "Audio and text" books are kept per profile in `CloudAlignment/Drafts/<profile>`; they are not moved with the guest.

Layout: guest keeps the original locations (`Application Support/default.store`, `Application Support/Library`, …);
an account uses `Application Support/Profiles/google-<hash>/` and `Caches/Profiles/google-<hash>/`. The hash is
SHA-256 of the provider and its subject (`apple-<hash>` for Apple), so directory names do not contain the raw identifier. Code obtains every
profile-owned path from `ProfileStorage.url(_:)`; a new profile-owned location must be added to
`ProfileStorage.Item` / `CacheItem`, otherwise it is shared by all profiles and is not moved with the guest.

Inactive profiles keep their scoped UserDefaults values in `ProfileDefaults.plist` in their own root; the
standard defaults always hold the active profile's values.

## Guest data on the first sign-in

When a learner signs in and all of these hold, the app asks once:
"Move guest data to this account?"

- the current profile is the guest and has learning data (a book, dictionary entry, read word or activity);
- the account has no data on this device yet;
- guest data has not been moved before on this device (`account.guest-transferred.v1`).

**Move to account** moves the guest store, book files and learning preferences into the account, deletes guest
projections and caches (they rebuild), and marks the transfer as done: the guest starts empty and the question
is not asked again. The move is all-or-nothing: if any entry fails, already moved entries go back to the guest.
**Keep with guest** leaves the data with the guest; the question can appear again for the next new account.
Data is never merged into an account that already has data on this device.

This is how the existing test phone moves its pre-account data into a Google account.

## Sign-in

- Google or Apple through the Cognito pool of `ForeignLanguageLearnerOperator-prod`: hosted login with
  `identity_provider=Google` or `SignInWithApple`, authorization code with PKCE (`S256`) and `state`, scopes
  `openid email profile aws.cognito.signin.user.admin`, callback `fll://operator/callback`, in an ephemeral
  `ASWebAuthenticationSession`. No Google SDK and no native Apple sheet; the app never sees the provider's own tokens.
- Any account can sign in: Cognito creates a pool user `Google_<subject>` or `SignInWithApple_<subject>` without a role. The
  profile is keyed on the provider and its subject from the ID token's `identities` claim, so the profile directory does not depend on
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
- The app itself needs no Apple Developer Program membership; a free Personal Team build works. The Apple provider of the pool does.
- Android uses the same app client, callback and scopes (`AccountConfig`, `CognitoLoginFlow`) and only changes `identity_provider`, so it
  needs no setting of its own in Cognito or at Apple. The session kept on the device names its provider (`AccountCredentials.provider`),
  and the profile is `google-…` or `apple-…` by the same rule as on iOS (`AccountProfile.account`).

### Google client

The app needs no Google client ID of its own. The pool's Google identity provider uses the **Web application**
client described in [the operator guide](OPERATOR_CLOUD.md#google-oauth-client-for-the-operator-pool); while its
consent screen is in Testing, every Google account that signs in must be a test user.

### Apple client

The pool's Apple provider uses a Services ID and a key of the Apple Developer team:
[the operator guide](OPERATOR_CLOUD.md#sign-in-with-apple-for-the-operator-pool). In a pool without it the Apple button ends in an error.

## Deleting an account

Settings → Account → **Delete account** in both apps, after a confirmation that names the consequences. The app calls `DELETE /v1/me`
and changes nothing on the device until the server has answered; after a failure the account stays and the deletion can be repeated.
Then it ends the session, opens the guest and removes the account's local profile (iOS also its alignment drafts).

`AccountDeletion` in `ForeignLanguageLearner.PrivateCloud` deletes, in this order:

1. the person's alignment jobs (`owner` = `user-{trial key}`); a worker still aligning one loses its lease and stops;
2. every version of the files under `books/user-{trial key}/`;
3. the person's feedback with the answers;
4. the Cognito user, with the person's own access token. It goes last, so a failed deletion can be repeated.

The link between the app and a person's Apple Account stays: Cognito keeps no Apple token, so the backend cannot call Apple's
`/auth/revoke`. For this case Apple's TN3194 asks to delete the data and direct the person to unlink the app; both apps show how after
the deletion (iOS: Settings of the device; Android: account.apple.com → Sign-In and Security → Sign in with Apple).

What stays, and why:

- the used free requests and what is used of the Premium limits (requests of the month, audio hours of the month, books of the day), under
  the trial key (a hash of the Google identity): otherwise deleting and recreating the account would give a new free trial or new hours;
- the catalog books of 10 minutes or longer that the person added, and those of each Premium month, under the same key: otherwise the free
  places would come back. When each book was added and on what grounds, and the short works, are deleted;
- the Premium periods and the owner of each subscription, under the same key: the store goes on charging, and signing in again returns
  Premium. The app cannot cancel a store subscription, and the confirmation says so;
- translation and other model requests, for at most a day (table TTL); point-in-time backups of `Feedback`, for at most 35 days;
- files a worker or an upload finishes writing during the deletion: the bucket's lifecycle removes them in at most 60 days.

Deleting the jobs also resets the count of alignment hours used this month. That is accepted: an attempt costs the person all their books.
Members of the `operator` group do not see the button and get `409 OPERATOR_ACCOUNT`: they own the shared library's jobs. Remove the
account from the group first. The route belongs to the `OperatorAlignment` stack, whose Lambda reaches the files.

## Not done yet

- Server-side accounts and sync: data stays on the device; a profile is not backed up or synced anywhere.
- Deleting only the local data of an account on iOS, keeping the account (Android has it).
