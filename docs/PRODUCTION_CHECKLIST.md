# Production release checklist

Everything that must be done before the first App Store publication. The app is not published yet
(see `AGENTS.md`). Each item says why it is needed and where the details are. When an item is done,
tick it, add the date and what was done, and keep it in the list.

Any change that leaves an action for the release (a setting in an external console, a store form,
a secret, a deployment step, a legal page, a limit to measure) adds an item here in the same PR.

## Sign-in and accounts

- [ ] **Publish the Google OAuth consent screen of the operator pool's client.** Since #145 the app's
  only sign-in goes through the Cognito pool, whose Google provider uses the web OAuth client. While
  its consent screen is in **Testing**, only listed test users (at most 100) can sign in; everyone
  else gets a Google error and stays a guest. Google Cloud Console → Google Auth Platform → Audience →
  Publish app. Scopes are only `openid email profile` (non-sensitive), but a public app needs an app
  name, home page, privacy policy link and authorized domains, and brand verification if a name and
  logo are shown. See [accounts](ACCOUNTS.md) and [the operator guide](OPERATOR_CLOUD.md#google-oauth-client-for-the-operator-pool).
- [ ] **Deploy the operator stack with the 365-day refresh token.** The pool client's refresh token was
  30 days from sign-in, so every learner had to sign in again each month however often they used the app.
  The CDK now sets 365 days; it takes effect only after `OperatorStack` is deployed (Cloud Control plan
  and deploy), and refresh tokens issued before that keep their 30 days, so signed-in devices and the
  Cloud Control session file need one more sign-in. See [accounts](ACCOUNTS.md) and the decision of
  2026-12-21 in `knowledgebase/DECISIONS.md`.
- [ ] **Add Sign in with Apple next to Google.** App Store Review Guideline 4.8 requires an equivalent
  privacy-focused login when a third-party login is offered. Needs a paid Apple Developer team and an
  Apple identity provider in the pool. See [accounts](ACCOUNTS.md#not-done-yet).
- [ ] **Let users delete their account in the app.** Guideline 5.1.1(v): an app that creates accounts
  must offer account deletion. Signing in creates a Cognito user `Google_<subject>`; deletion must
  remove it (and its server data) and the local profile.
- [ ] **Register `fll://operator/callback` as a sign-out URL of the pool's app client.** The Android app's
  "Switch Google account" opens Cognito's `/logout?client_id=…&logout_uri=fll://operator/callback` to drop the
  hosted-UI cookies that a Chrome Custom Tab keeps (`CognitoLogin.logoutUrl`, decision of 2026-12-23). Cognito only
  redirects to a registered sign-out URL; the client in `infra/dotnet/ForeignLanguageLearner.Infrastructure/OperatorStackParts.cs`
  has `CallbackUrls` but no `LogoutUrls`, so until it is added and `OperatorStack` is deployed the logout page shows a
  Cognito error and the learner closes the tab by hand, after which the sign-in starts anyway.
- [ ] **Check the hosted login domain.** The pool's login page is `fll-operator-<account>.auth.eu-north-1.amazoncognito.com`;
  decide whether ordinary users should see an "operator" domain or a custom domain.

- [ ] **Decide what follows the free trial.** Since the shared account backend, every Google user gets
  `trialRequests` (100) model requests on `gpt-5-nano`; after that only operators can translate. A paid plan
  or a larger allowance must exist before release, or users hit `TRIAL_EXHAUSTED` with nothing to buy.
- [ ] **Measure trial cost and set `trialDailyLimit`.** The default of 1000 requests per day for all trial users
  together is a guess; set it from measured token usage and the OpenAI project budget. Keep prepaid credits
  without auto-recharge on the provider project. See [the operator guide](OPERATOR_CLOUD.md#what-is-included).

## Apple and App Store

- [ ] Enroll in the Apple Developer Program, register the final bundle identifier, create the App Store
  Connect record, certificates, profiles and the API key; configure the `app-store` GitHub environment.
  See [releasing](RELEASING.md).
- [ ] Replace the placeholder app icon and verify on a physical device.
- [ ] App Store metadata, screenshots, privacy disclosures (privacy nutrition label), age rating and
  export compliance. See [releasing](RELEASING.md#publish).
- [ ] Privacy policy, terms and support pages reachable over https (also needed for the Google consent
  screen).

## Google Play (Android app, after the plan's phase 12)

- [ ] Create the app `com.rubleuskia.foreignlanguagelearner` in Play Console, enrol in Play App Signing and keep the
      upload key outside the repository; CI signs nothing yet (`android/` builds an unsigned Release). Why: the package
      name is fixed in `android/app/build.gradle.kts` and cannot change after publication.
- [ ] Replace the placeholder launcher icon (`android/app/src/main/res/drawable/ic_launcher_foreground.xml`) with the
      real artwork and add the Play listing assets.
- [ ] Fill the Data safety form: learning data stays on the device (`allowBackup="false"`, data extraction rules
      exclude everything); only request texts reach the backend. Same privacy policy as iOS.
- [ ] Decide on ML Kit: devices without Google Play services get no on-device translation
      (`docs/ANDROID_IMPLEMENTATION_PLAN.md`, 4.1); state it in the listing or ship an alternative.
- [ ] Account deletion in the app is a Google Play requirement; it needs the shared backend route listed above. The
      Android Settings already offer "Delete account data from this device" (sign-out plus removal of `Profiles/<id>/`);
      the Cognito user and its server data stay until that route exists, so the listing must not call it account deletion.
- [ ] Check the Google sign-in on a real Android device against the production pool: the Custom Tab opens the hosted
      UI, the callback returns through `CognitoCallbackActivity`, "Switch Google account" (after the sign-out URL above)
      and the guest transfer. Why: `AccountSectionTest` renders the screen from state values; the browser round trip is
      checked only by hand (`android/README.md`, "Profiles").
- [ ] Run the Compose instrumented tests before a release build: `./gradlew :app:pixel7Api35DebugAndroidTest` (Gradle
      managed device, downloads the `aosp-atd` API 35 image once) or `./gradlew :app:connectedDebugAndroidTest` on a
      booted emulator. Why: CI runs only the JVM tests; the library, onboarding and built-in-library flows are checked
      on a device by hand.
- [ ] Confirm that the anonymous free-book routes answer the Android client (`BuiltinLibraryService` calls
      `GET /v1/library/free-books` and `/free-books/{id}/download` on the operator API without a token) and that the
      download hosts are in `S3ArtifactUrl`'s allowlist. Why: a host change in the stack silently breaks every download.

## Backend and content

- [x] **Replace the watermarked bundled covers.** (2026-12-22: the six JPEGs in `App/Resources/Covers` were
  Unsplash+ preview photographs with tiled watermarks, visible on every book card; they are now original
  illustrations drawn by a script, with no third-party licence. If photographic covers are wanted later,
  license them first and keep the filenames, which are stored identifiers.)

- [ ] Paid service, if it ships in the first release: there is no paid service in the code any more
  (the unreleased subscription backend was removed). Design it anew on the shared account backend:
  App Store Connect products, StoreKit purchase and restore, server-side verification and per-account
  allowances. See [cloud rollout](CLOUD_ROLLOUT.md#stage-2--paid-service-not-implemented).
- [ ] Catalog items deferred before release: measured large-book limits, entitlement policy, mobile
  download policy, source update UX, cache cleanup, full localization, accessibility and production
  acceptance. See [catalog](CATALOG.md) and [future improvements](FUTURE_IMPROVEMENTS.md).
- [ ] Record target-region (eu-north-1) prices and measured alignment runtime. See
  [alignment architecture](AWS_ALIGNMENT_BACKEND_ARCHITECTURE.md) and [benchmarks](ALIGNMENT_BENCHMARKS.md).

## On publication day

- [ ] Record the first publication date (in `AGENTS.md` and `knowledgebase/PROJECT.md`). From then on
  breaking changes need migrations; see the pre-release policy in `AGENTS.md`.
