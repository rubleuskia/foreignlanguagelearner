# Production release checklist

Everything that must be done before the first App Store publication. The app is not published yet
(see `AGENTS.md`). The order of the iOS steps is in [the publication guide](APP_STORE_PUBLICATION_GUIDE.md) (in Russian). Each item says why it is needed and where the details are. When an item is done,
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
- [x] **Deploy the operator stack with the 365-day refresh token.** The pool client's refresh token was
  30 days from sign-in, so every learner had to sign in again each month however often they used the app.
  The CDK now sets 365 days; it takes effect only after `OperatorStack` is deployed (Cloud Control plan
  and deploy), and refresh tokens issued before that keep their 30 days, so signed-in devices and the
  Cloud Control session file need one more sign-in. Done: on 2026-12-25 the pool's client had 365 days. See [accounts](ACCOUNTS.md) and the
  decision of 2026-12-21 in `knowledgebase/DECISIONS.md`.
- [x] **Add Sign in with Apple next to Google in the code.** App Store Review Guideline 4.8 requires an equivalent privacy-focused login
  when a third-party login is offered. Done 2026-12-24 for the iOS app, the CDK stack and Cloud Control. See [accounts](ACCOUNTS.md#sign-in).
- [ ] **Sign in with Apple on a real Android device against the live pool:** sign in with an Apple Account that already has an account
  from the iPhone (the same books of the cloud and the same Premium must appear), once with "Hide My Email", sign out, sign in again,
  use "Switch account", and delete a test account (the notice must say how to stop using Apple with the app). Why: the Android button
  (2026-12-30) uses the same app client and callback as iOS and is tested with stand-ins only; Apple's page in a Chrome Custom Tab and
  the return through `fll://operator/callback` were not tried.
- [x] **Turn on Sign in with Apple before the App Store build.** Create the App ID capability, the Services ID and the key in the Apple Developer
  portal, put the key in Secrets Manager, set the four `appleSignIn…` settings and deploy `OperatorStack`:
  [the operator guide](OPERATOR_CLOUD.md#sign-in-with-apple-for-the-operator-pool). Then sign in on a device with a real Apple Account, once with
  "Hide My Email", sign out, sign in again (the same data must return), and delete the account. Why: until the deploy the button ends in an
  error, which App Review rejects, and Cognito's acceptance of the key was not tried without a real one. Done 2026-12-25: deployed with
  v0.0.1-backend.553; on an iPhone with the TestFlight build the owner signed in, signed out and in again, deleted the account (its Cognito
  user was gone) and signed in with "Hide My Email" (the pool got a private relay address).
- [x] **Let users delete their account in the app.** Guideline 5.1.1(v): an app that creates accounts
  must offer account deletion. Done 2026-12-24 in the code of both apps and the backend: Settings → Account → "Delete account"
  calls `DELETE /v1/me` and then removes the local profile. See [accounts](ACCOUNTS.md#deleting-an-account).
- [ ] **Deploy recognition of catalog books among own files, then fill its index.** Deploy `OperatorAlignment` (the route
  `POST /v1/catalog/recognize`) and release the worker image of this change, then run
  `catalog-index --table <BooksCatalog table> --jobs-table <BooksRequests table> --library-bucket <library bucket>` once, and again after
  the last `catalog-publish` of the local run. Then download one book's MP3 files and text from wolnelektury.pl, choose them in
  Library → + → Audio and text in each app, and check that the app offers the catalog book and uploads nothing. Why: until the index
  is filled nothing is recognized, and the worker of an older image does not compare the files.
- [ ] **Deploy account deletion and try it on a real account.** Deploy `OperatorStack`, then `OperatorAlignment` (the route is there), and
  release the worker image of this change; then delete a test Google account in each app and check that the Cognito user, its `Feedback` items,
  its jobs and `books/user-…/` files are gone. Why: until the deploy the button only shows an error, and an older worker image sends the queue
  message of a deleted account's job to the dead-letter queue, which raises an alarm.
- [x] **Deploy `OperatorStack` with the sign-out URL `fll://operator/callback`** (`LogoutUrls` in `OperatorStackParts.cs`). Android's "Switch
  Google account" opens Cognito's `/logout?client_id=…&logout_uri=fll://operator/callback` to drop the hosted-login cookies of the Chrome
  Custom Tab. Why: Cognito redirects only to a registered sign-out URL; until the deploy the logout page shows an error, the learner closes
  the tab by hand and the sign-in starts anyway. Done: on 2026-12-25 the pool's client had this URL registered.
- [ ] **Check the hosted login domain.** The pool's login page is `fll-operator-<account>.auth.eu-north-1.amazoncognito.com`;
  decide whether ordinary users should see an "operator" domain or a custom domain.

- [ ] **Put Premium on sale before the release**, see [Premium purchases](#premium-purchases). Why: after `trialRequests` (100) model
  requests a free user gets `TRIAL_EXHAUSTED` and has nothing to buy until then.
- [x] **Restore or replace the OpenAI key.** Why: the secret `open-ai-key` that the operator Lambda reads was scheduled for deletion on
  2026-12-20 with a 7-day recovery window, so after about 2026-12-27 it can no longer be restored. Every model request since then fails with
  `credential_unavailable` (7 on 2026-12-22 and 2026-12-23). On 2026-12-24 the secret was restored with a new primary and a fallback key; the
  first `live-test backend` ([live testing](LIVE_TESTING.md)) showed that OpenAI accepts both keys but had retired the models. Done
  2026-12-25: with v0.0.1-backend.523 `live-test backend` got 4 answers of 4 from `gpt-6-luna` on the primary key.
- [x] **Subscribe an email address to the alarm topic and confirm it.** Why: the topic had no subscriber, so on 2026-12-22…24 the alarms about
  the unreadable key and the retired models fired and nobody was told. Done 2026-12-25: the owner's address
  is confirmed and a test message was published. See [the operator guide](OPERATOR_CLOUD.md#create-and-exercise-the-operator).
- [x] **Deploy the daily model check and read its first result.** Why: the field `shutdown_date` is known only from OpenAI's documentation. In the
  `model_checked` lines `dated_models` must be above 0; at 0 the check cannot warn before a shutdown. Done
  2026-12-25 with v0.0.1-backend.523: the check passed, `dated_models` was 37 on both keys, and neither `gpt-6-luna` nor `gpt-6.1-terra` had a
  shutdown date. See [the operator guide](OPERATOR_CLOUD.md#daily-model-check).
- [ ] **Finish the live test of the model features on iOS and Android.** Why: translation in context, word explanations and
  sentence questions had only been tested with stubs. These tests spend OpenAI credits.
  `live-test ios` and `live-test android` open the app signed in ([live testing](LIVE_TESTING.md)); the Google sign-in and switching cloud
  analysis on by hand still need a person once. On each platform:
  - translate a word and a phrase in context, save it to the dictionary, and check the meaning against the sentence (Polish and English
    books; translations are only into Russian);
  - open "Explain" for a word in the reader and in practice: definition, meaning here and examples; open it again and check that no second
    request is made;
  - ask a question about a sentence, a suggested one and a typed one; check the answer and the remaining daily count;
  - with cloud analysis switched off, as a guest and with no network: no request is sent and the message says what to do;
  - repeat a request that failed, and check that a used-up trial (`TRIAL_EXHAUSTED`) and the daily question limit are explained;
  - on the backend: `ProviderFailure` stays at zero, answers fit the 18-second timeout, and token usage is written down for the limits below.
    If a fallback key is set, check it once with a primary key that is refused (`FallbackServed`).

  Result of 2026-12-25, on both apps with the test user and `gpt-6-luna`: all of the above passed except what is listed next; the defects found are in
  [the report](qa-2026-12-24-run4/live-model.md). Answers took 0.8 to 2.5 seconds, 219–396 input and 38–179 output tokens a request.
  Still to check: an English book, a used-up trial, the daily question limit, the fallback key (`FallbackServed`),
  no network on a real iPhone, and on Android the explanation of a word in practice. Its explanation in the reader passed later that day, as did a guest
  who asks for a translation, on both apps ([the fifth run](qa-2026-12-25-run5/live.md)).
- [x] **Fix the seven major defects of the fifth QA run in both apps.** Why: they close the app, lose a translation or stop a book in the background, and
  review or the first users would meet them. Done 2026-12-25; what changed and how each was checked is in
  [the report](QA_REPORT_2026-12-25_RUN5.md). Its smaller defects are still open.
- [ ] **Ask about a phrase that runs over a line break of the subtitles, on iOS with the real model.** Why: the fix of R5-IOS2-01 is covered by a unit
  test only.
- [ ] **On a real iPhone with the Apple language pack installed, restore a backup with several phrases without a translation.** Why: only the first was processed
  until a restart (R5-IOS1-04). It was fixed on 2026-12-25, but the simulator has no pack, so no translation by Apple has been seen after the fix. Also try
  "Translate again" on a phrase that has a translation.
- [x] **Shorten the first request after a pause, and stop refusing simultaneous requests by mistake.** Done 2026-12-25 (`v0.0.1-backend.542`): on production
  the first request of a new instance takes about 1 second plus the model's time, before 4 to 4.5 (12 starts), and 48 of 48 translations sent 12 at a time
  succeeded, before 11 of 12. Details: [capacity](OPERATOR_CLOUD.md#capacity).
- [x] **Deploy `BooksApi` with 1024 MB and measure the first opening of the catalog.** Done 2026-12-25 (`v0.0.1-backend.545`): 2.1 to 2.4 seconds on a new
  instance, before 5.3, and 0.2 to 0.5 on a running one, before 0.4 to 1.0, seen from a Mac. The function itself needs 1 second of the first, before 4.7.
- [ ] **Check the download key on the real bucket before deploying the server of 2027-01-02.** With a presigned address of any book: the query has
  `X-Amz-SignedHeaders=host;x-download-key`; a request without the header and with another value answers 403; with it, a `Range` request goes on.
  Then on devices: a broken download is resumed on iOS (`resumeData` must keep the header; otherwise use own `Range` requests) and on Android.
  Why: the signature is tested only locally, and a mistake here stops every book download. See
  [the download address](BOOK_LIBRARY.md#the-download-address).
- [ ] **Deploy `OperatorStack` and `OperatorAlignment` with three books of one's choice together with the app builds that know them.** Start Cloud
  Control from the same version and remove `freeLibraryBooks` from its settings: the new version does not know it. First delete the old test records
  `books:catalog:*` in the operator table (after looking at them): books of December in `book_ids` would take places. Then open the first page of
  `GET /v1/catalog/public-books` without a token: it must have `popular` with 20 ids, `plan`, and no `popular_books_missing` in the log. Why: the builds before the change need
  `library.free_catalog_books` and the routes `free-books`, which are gone.
- [ ] **After that deployment check the limits on the live backend:** a fourth book answers `403 CATALOG_BOOK_LIMIT`, a work shorter than 10 minutes is
  still added, and the record of the account has the id, date and grounds of every book. Why: tested with DynamoDB Local only.
- [ ] **Listen to the 20 popular books against their text:** the beginning, the middle and the end. Why: they are offered to every new person, and the
  387 books aligned in AWS were never checked by ear; *Katarynka* is marked `review-required`.
- [ ] **Check the rights to the popular books:** the licences of the recordings and the status of the translations in the USA
  ([decision](../knowledgebase/decisions/2027-01-02-three-books-of-ones-choice-from-the-whole-catalog.md)).
- [ ] **Deploy `OperatorAlignment` with the open catalog before an app build that shows the catalog to guests.** Cloud Control must be started from the
  same version: an older one refuses the two routes without a sign-in. Then open `GET /v1/catalog/public-books` without a token, and the Catalog tab as
  a guest. Why: until the deploy a guest sees an error above the free books. See [CATALOG.md](CATALOG.md).
- [x] **Publish *Katarynka* in the built-in library and deploy `OperatorStack` with the three free books.** Done 2026-12-26: `v0.0.1-backend.575` already had
  the list, the package of `wl-katarynka-3dab91e1` was added to the library, and `catalog.json` keeps the other nine. Without a token the API lists the three
  books and gives a working download link for each. Details: [BOOK_LIBRARY.md](BOOK_LIBRARY.md#katarynka-2026-12-26). Why:
  [the decision](../knowledgebase/decisions/2026-12-25-a-guest-gets-three-free-books-whose-rights-are-clear-everywhere.md).
- [x] **As a guest, download each of the three free books in the app, and listen to *Katarynka* against its text.** Obsolete since 2027-01-02: a guest downloads nothing, and no books are named as free ([decision](../knowledgebase/decisions/2027-01-02-three-books-of-ones-choice-from-the-whole-catalog.md)). Why it was here: only the API was checked after the
  publication, and the package is marked `review-required`: nobody has confirmed its synchronization by ear.
- [x] **Look at the covers of the three free books on a device** (*Alicja*, *Katarynka*, *Robinson Crusoe*), in the catalog and in the library after
  adding them, on iOS and Android. They come from the catalog of Wolne Lektury, whose metadata declares the three pictures public domain. Why: they are
  the first books a guest sees. Obsolete since 2027-01-02: a guest downloads nothing, and no books are named as free ([decision](../knowledgebase/decisions/2027-01-02-three-books-of-ones-choice-from-the-whole-catalog.md)).
- [ ] **Deploy the backend that names unexpected errors in its log**, then look for `operator_api_error`. Why: one `POST /v1/context-analyses` answered
  500 on 2026-12-25 before it reached the model, and the deployed version logs no cause. The DynamoDB client does not retry (`MaxErrorRetry = 0`), so one
  lost connection may be enough.
- [x] **Measure request cost and set `trialDailyLimit`, `premiumRequests` and `premiumDailyLimit`.** Done in the code 2026-12-25: a request costs
  $0.000075 (on average 234 input and 55 output tokens on 72 requests), so `premiumRequests` is 5000 a month ($0.38) and `premiumDailyLimit`
  25,000 ($1.88 a day at most, enough for 150 subscribers); `trialDailyLimit` stays 3000 ($0.23 a day). See
  [the economics of Premium](PREMIUM_ECONOMICS_2026-12.md).
- [ ] **Deploy `OperatorStack`, then `OperatorAlignment`, with the limits of 2026-12-25, and release the apps built for them.** Why: until
  then production gives Premium 1000 requests, aligns own files for free accounts within 100 MB and does not count downloads. The worker
  image must be rebuilt too: it is the worker that refuses a book longer than the hours left. An app older than the backend shows a
  general error where it should offer Premium.
- [x] **Deploy `OperatorStack` with `POST /v1/precise-translations` before an app build that has "More precise", then run `live-test backend`.** Why:
  without the route the button only shows an error. Done on 2026-12-31 through Cloud Control: `live-test backend` answered 5 of 5 requests, the
  precise one included, with no provider failure, and the model check of the primary key passed.
- [ ] **Check that the project of the fallback key may use `gpt-6.1-sol`, and compare the prices of Sol and Luna on OpenAI's pricing page.** Why:
  the model check covers Sol only on the primary key, so a precise translation may fail when the server switches to the spare key; and 30
  requests must not cost less than one precise translation ([benchmark](TRANSLATION_MODEL_BENCHMARK.md)).
- [ ] **Raise the premium ceiling before the 150th subscriber.** `premiumDailyLimit` (25,000) is shared by all Premium users; past it
  everyone gets `429 ADMISSION_UNAVAILABLE`. Why: it is a cost ceiling sized for the first months, not for growth.
- [ ] **Check the price of `gpt-6-luna` on OpenAI's own pricing page and keep prepaid credits without auto-recharge** on the provider
  project. Why: $0.10 / $0.50 per million tokens is confirmed only by third-party price lists, and every number of the economics depends on it.
- [ ] **Upload an own book of about 1 GB from a real iPhone and a real Android phone over mobile data.** Why: the 100 MB limit was removed
  on 2026-12-25 and the upload is still one request without resume; nobody has sent more than 100 MB from a phone. Note the time, what happens
  when the app goes to the background, and how much free space packing needs (the audio is copied, then packed).
- [ ] **Watch S3 data transfer in the first bill after the release** and set an AWS budget alert on it. Why: the daily download budget
  (5 GB a person) counts signed addresses, not bytes, and a person at the ceiling every day costs $13.50 a month.
- [ ] **Replace the assumed usage of a subscriber with measured usage** in [the economics of Premium](PREMIUM_ECONOMICS_2026-12.md) after the
  first month of sales. Why: the margin (71 % on the yearly plan for the "typical" subscriber) rests on guesses of 300 requests and 8 hours a month.
- [ ] **Set `questionDailyLimit` from measured cost.** The default of 30 sentence questions per person per day
  (`POST /v1/sentence-questions`, CDK context `questionDailyLimit`, settable from Cloud Control) is a guess; one
  question is about one model request on the trial model, with a longer answer than a translation. Measure the
  token usage of real questions and set the limit from it. See [the operator guide](OPERATOR_CLOUD.md#what-is-included).

## Apple and App Store

- [ ] **Deploy the operator stack with the `Feedback` table before an app build that has "Send feedback".** Why: until
  `/v1/feedback` exists the screen only shows an error. Deploy through Cloud Control, then send a message from each app and
  answer it on the page «Отзывы».
- [ ] **Declare feedback in the privacy forms of both stores:** the message text, app version, device model, OS version and
  language are stored with the account id, without expiry (App Store: user content and customer support; Play Data safety: other
  user-generated content). Why: the forms were described for an app that stores no messages.
- [x] **Wait for Apple to confirm the developer account** (created and paid by 2026-12-24). Why: the bundle identifier, Sign in with Apple, the
  agreements, the products and the upload all need it. Done 2026-12-25: the team is `MDKWDGFTGT`.
- [x] Register the final bundle identifier, create the App Store Connect record, the certificate, the profile and the API key. Done 2026-12-25 by the
  owner; the certificate and the profile were checked by a signed build. Both expire on 2027-12-25, so renew them before that.
- [x] **Configure the `app-store` GitHub environment** with its variables and secrets. Why: Publish iOS stops without them. See
  [releasing](RELEASING.md#github-setup). Done 2026-12-25 by the owner; the secrets have not been used by a run yet.
- [x] **Fix the signed archive of Publish iOS before its first run.** Why: `fastlane/Fastfile` passed the profile and the bundle identifier to every
  target, and the resource bundle of ZIPFoundation refuses a profile. Done 2026-12-25: only the app target gets them; the lane without its upload
  built a signed `.ipa` on a Mac. The first build, 0.1.0 (1.100), was uploaded from the Mac the same day and Apple
  processed it. Publish iOS on GitHub first uploaded a build on 2026-12-26, see the Xcode 27 items below.
- [x] **Build the App Store upload with Xcode 27 before April 2027.** Why: from then on App Store Connect refuses builds made without the iOS 27
  SDK, updates included; Apple warned about it (ITMS-90725) for builds 0.1.0 (1.100) and 0.1.0 (2.1), made with the iOS 26.5 SDK. Done
  2026-12-26: `publish.yml` and the device Release job of `ci.yml` run on the `xcode-27` image with Xcode 27.2. The minimum iOS 18 stays. See
  [Apple's notice](https://developer.apple.com/news/?id=k1mtkt1k) and [releasing](RELEASING.md#tooling-and-troubleshooting).
- [ ] **Move the XCTest jobs of CI to Xcode 27 as well.** Why: the tests run with Xcode 26.6 on `macos-26`, so they check an app linked with the
  iOS 26.5 SDK while the upload is linked with iOS 27.2, and system frameworks may behave differently. They stayed because a simulator overloads
  the runner of the current `xcode-27` image and test discovery misses its deadline
  ([runner-images 15553](https://github.com/actions/runner-images/issues/15553); measured on 2026-12-26, see [iOS CI](IOS_CI.md)). When GitHub
  announces the fixed image there, set `runs-on: xcode-27` and Xcode 27.2 in `ios-build` and `ios-tests` of `ci.yml`; the pull request runs
  the unit and UI tests on it. This also answers the StoreKit item below.
- [x] **Upload a build made with Xcode 27 through Publish iOS.** Why: CI only compiles an unsigned Release, so signing, the archive and the
  upload had not been tried on the new image. Done 2026-12-26: build 0.1.0 (4.1) was archived with Xcode 27.2 and `altool` confirmed the
  upload to TestFlight. Fastlane 2.238.0 still marked the job failed because of a harmless `ERROR` line of the new `altool`; `publish.yml`
  now installs Fastlane 2.243.0, which ignores it ([releasing](RELEASING.md#tooling-and-troubleshooting)).
- [ ] **Check build 0.1.0 (4.1) in App Store Connect.** Why: only Apple's side shows that the build was processed and that the ITMS-90725
  warning is gone. Look at TestFlight in App Store Connect and at the mail Apple sends after processing. The next Publish iOS run also
  shows whether the job itself ends green with Fastlane 2.243.0; no run has finished green yet.
- [ ] **Install Xcode 27 on the Mac and look through the screens on iPhone and iPad.** Why: an app built with a new SDK gets the new look and
  behaviour of system controls, and the UI tests do not judge appearance. The Mac has macOS 27.3.1 since 2026-12-26, which Xcode 27 accepts,
  and still Xcode 26.6. Until Xcode 27 is installed a build uploaded from the Mac carries the iOS 26.5 SDK.
- [ ] Replace the placeholder app icon and verify on a physical device. Why: App Review rejects placeholder content (guideline 2.1).
- [ ] **Fill the App Store privacy answers from `App/PrivacyInfo.xcprivacy`:** email, name, user ID, purchase history, other user content
  (texts for translation, uploaded books), audio data (uploaded recordings), customer support (feedback), other usage data (the
  counters of requests and taken books) and other diagnostic data (operators' sync reports), all linked to the user, for app functionality, no tracking. Why: the answers and the manifest must agree. A new kind
  of data sent from the device changes both.
- [ ] App Store metadata, screenshots, age rating and export compliance (`ITSAppUsesNonExemptEncryption` is `false`: the app uses only the
  system's HTTPS, Keychain and hashes). See [releasing](RELEASING.md#publish).
- [ ] **Publish the privacy policy, terms and support pages** over https (also needed for the Google consent screen). The policy names OpenAI, AWS
  and Google, what is sent to each, how long it is kept, how to delete the account and how to withdraw the consent to cloud analysis.

### Left from the App Review audit of 2026-12-24

Already done in the code: account deletion, Sign in with Apple, the privacy manifest, consent to cloud analysis only by the learner's own
switch, sync reports for operators only, no test switches in a release build, YouTube import withdrawn, the notice
before the upload of own files, sources and licences of catalog books, the licences screen on iOS, the trial price, the interface language of the
device. Still to do:

- [x] **Choose and set a replacement for the starter book *Mały Książę*** in the code. Done 2026-12-25: *Alicja w Krainie Czarów*
  (`carroll-alicja-w-krainie-czarow`). Lewis Carroll died in 1898; Wolne Lektury gives the translation under Licencja Wolnej Sztuki 1.3 and
  the recording under CC BY-SA 4.0. See [the decision](../knowledgebase/decisions/2026-12-25-the-first-run-book-is-alicja-w-krainie-czarow.md).
- [x] **Deploy `OperatorStack` with the new starter book and release the apps built with it,** then go through the first run on a device as a guest:
  download Alicja, take the tour. Why: the free book comes from the stack and the tour's book from the app. While only one is
  updated, a guest sees a free book without the "Start here" mark and the tour. Obsolete since 2027-01-02: a guest downloads nothing, and no books are named as free ([decision](../knowledgebase/decisions/2027-01-02-three-books-of-ones-choice-from-the-whole-catalog.md)).
- [ ] **Remove *Rok 1984* from the catalog, or leave out or hide it in the countries where it is protected.** It is one of the 20 popular books
  (`wl-orwell-rok-1984-fdc8bc68`). Orwell died in 1950, so the novel is free in the EU; in the USA the original of 1949 is protected until the end
  of 2044, and the free licence covers only the Polish translation and the recording. A lawyer should confirm the terms. Why: guideline 5.2.1;
  the catalog is the same in every country, like with *Mały Książę* below.
- [ ] **Remove *Mały Książę* from the built-in library and the catalog, or leave out the countries where it is protected.** It is still in
  `library/catalog.json` (`saint-exupery-maly-ksiaze`) and in the catalog of Wolne Lektury (`wl-saint-exupery-maly-ksiaze-29f5e716`). A weekly refresh
  brings a deleted catalog entry back, so the importer needs an exclusion list. Check the catalog for other authors who died after 1955 or
  were first published after 1930. Why: guideline 5.2.1; the free licence covers the Polish translation and the recording, not the
  French original of 1943, which is protected in the USA and France for years to come (a lawyer should confirm the terms).
- [ ] **Link the privacy policy, terms and support in Settings** of both apps, not only on the Premium screen, once the pages above have
  addresses. Why: guideline 5.1.1(i) asks for
  the policy inside the app.
- [ ] **Ask Wolne Lektury in writing** about a paid app and synchronized versions, and decide under which licence the changed versions are
  offered: the CC BY-SA and Licencja Wolnej Sztuki books ask for the same licence, and the apps say only that the book was changed. Why:
  guideline 5.2.1 and the [rules of use](https://wolnelektury.pl/info/zasady-wykorzystania/).
- [ ] **Try the subscription sheet from the account deletion dialog** with a sandbox purchase. Why: tests only check that the button is there.
- [ ] **Describe the catalog in both stores as it is:** three books of one's choice without Premium, up to 15 new ones a month with it, not an
  unlimited catalog. Why: guideline 2.3, and the description is part of the offer.
- [ ] **Add the history of catalog books to the privacy policy and the privacy forms of both stores:** the server keeps which catalog books a person added and when;
  after the account is deleted the list of books of 10 minutes or longer stays under a hash ([accounts](ACCOUNTS.md#deleting-an-account)).
  Why: the forms must name what is collected and kept.
- [ ] **State in the store description that translations are into Russian only.** Why: a reviewer or learner who reads another language must
  know it before installing (guideline 2.3).
- [ ] **Prepare the review access and Review Notes:** a demo account that signs in from an unfamiliar place, or a tested other way in; why
  a catalog book needs an account (the three chosen books belong to it, and the catalog is open without one; guideline 5.1.1(v)), with free
  places left on the demo account; why Premium needs an account (limits and Premium follow the account across devices); that AI answers come from OpenAI. Have the backend
  deployed and on the paid AWS plan, and the API limits raised, before submitting. Why: guideline 2.1 requires a working backend and full access.
- [ ] **Submit the first subscription together with the app version.** Why: Apple reviews the first subscription only with a new version.
- [ ] **Declare the trader status for the EU (DSA)** in App Store Connect and decide which address, phone and email to show. Why: subscriptions
  sold in the EU need it, and a trader's contacts are public on the app page.
- [ ] **Check by hand what the tests do not cover:** on iOS "Report a sync issue" is visible to an operator and hidden from others; saving the
  Cloud Control settings form in a browser keeps the `apple…` and `googlePlay…` settings.

## Premium purchases

The owner decided on 2026-12-24 that the first release sells Premium. The code is written and tested with stubs only (2026-12-23). Until these steps are done the app says Premium is not on sale.
See [purchases](PURCHASES.md).

- [ ] **Sign the Paid Applications Agreement, add bank and tax data, and apply for the Small Business Program** in App Store
  Connect. Why: without the agreement StoreKit returns no products; the program lowers the commission from 30% to 15%. Enrolment is by
  application, not automatic, and without it the yearly plan earns nothing from a subscriber who uses the whole quota
  ([economics](PREMIUM_ECONOMICS_2026-12.md)). Apply for the 15% tier of Google Play as well.
- [ ] **Deploy `OperatorStack` and `OperatorAlignment` with the rules of 2026-12-29 together with the app builds that know them.** The backend is
  deployed since 2026-12-30 (`v0.0.1-backend.608`); the app builds are still to be given to testers. Why:
  `GET /v1/me` no longer returns `library.catalog_books` and `personal_books` and returns `library.limits`, and
  `POST /v1/library/personal-books` is gone. An app built before the change cannot read the answer and cannot add an own book; an app built
  after it cannot read the answer of an older backend. Deploy the backend first, then give testers the new builds.
- [ ] **After that deployment check the free plan and the limits on the live backend:** `GET /v1/me` shows `library.limits` with the numbers of
  [the table](PURCHASES.md#limits); a page of parallel text of 4..6 sentences takes 2 from `model_requests`; `GET /v1/book-alignments/usage`
  answers; a book deleted from the cloud is gone from `GET /v1/book-alignments` and from the bucket (`books/user-…/{id}/` has no versions
  left). Why: these rules are tested with DynamoDB Local and stand-ins only.
- [ ] **Add the links to the Terms of Use and the Privacy Policy to the Premium page of the Android app** once the pages have addresses
  (see "Publish the privacy policy, terms and support pages" above). Why: the page shows the terms of the plan before the purchase
  buttons but no links, because the code base had no addresses on 2026-12-30; Google Play asks for the terms next to a subscription offer
  ([purchases](PURCHASES.md#when-premium-ends)).
- [ ] **Try Ask to Buy in the App Store Sandbox:** ask as a child account, open the Premium page again before the parent answers and after a
  refusal; it must not say "Premium is active". Why: with the local StoreKit and a stand-in backend it did (QA of 2026-12-30, 4 of 4). The local
  StoreKit handed over a transaction nobody had approved and the stand-in accepts any, so it is probably the test bench, which only Sandbox shows.
- [ ] **Subscribe to the alarms `TrialUnitsAlarm` and `PremiumUnitsAlarm`** (the SNS topic of the operator stack, like the other alarms)
  and, when one fires, raise `trialDailyLimit` or `premiumDailyLimit` in Cloud Control. Why: at 100% every user of that plan gets
  `429 ADMISSION_UNAVAILABLE` until the next UTC day; 25,000 a day is sized for 150 subscribers.
- [ ] **Review the limits in Cloud Control before the first sale** (`premiumRequests`, `premiumAlignmentHours`, `premiumStorageGigabytes`
  and the others of [the table](PURCHASES.md#limits)). Why: they are the offer the stores' texts and the Premium page describe; changing
  one later changes the offer for people who have already paid.
- [ ] **Try the end of Premium on real devices with a Sandbox subscription:** add catalog books with Premium, let it expire, and check on iOS and Android
  that all of them open, also in airplane mode, and are downloaded again after being deleted; that a person with one such book can add two more, and
  with three or more none. Why: this is tested with stand-ins only ([decision](../knowledgebase/decisions/2027-01-02-catalog-books-added-with-premium-stay-when-it-ends.md)).
- [ ] **Set the prices for Poland by hand in both stores: zł 29,99 a month and zł 199,99 a year** (approved by the owner on 2026-12-29).
  Leave the other countries on the stores' conversion of the US prices. Why: store prices in the EU include VAT (23% in Poland), so the
  converted $5.99 would leave $4.14 instead of $5.09; with these prices Poland leaves $4.99 and $2.78 a month at 15% commission
  ([economics](PREMIUM_ECONOMICS_2026-12.md)).
- [ ] **Create the subscription group and both products** with the ids from `PremiumProduct`, the prices $5.99 a month and $39.99 a year
  (approved by the owner on 2026-12-24), no introductory offer (no free trial, decided 2026-12-26), localized
  names and a review screenshot. Leave Family Sharing off unless decided otherwise. Why: ids cannot be reused, enabling Family
  Sharing cannot be undone, and the backend refuses family-shared purchases.
- [ ] **Create an In-App Purchase API key** (App Store Connect → Users and Access → Integrations) and store it in Secrets Manager in the
  format from [configuration](PURCHASES.md#configuration), never in Git. Why: the backend asks Apple about every subscription with it.
- [ ] **Deploy the operator stack with `appleApiSecretArn`**, first with `appleEnvironments` `Sandbox`, and for the release with
  `Production,Sandbox` and `appleAppId`. Why: setting the secret is what puts Premium on sale; App Review buys in Sandbox.
- [ ] **Set the notification URL** `https://<operator API>/v1/purchases/apple/notifications`, Version 2, for Production and Sandbox, and
  send a test notification. Why: refunds and renewals reach the backend only this way while the app is closed.
- [ ] **Buy, renew, cancel, refund, restore and use Ask to Buy with a Sandbox account on a real device.** Why: all tests so far replace Apple.
  Check also buying from a second Google account with the same Apple Account.
- [ ] **Link the privacy policy and terms of use on the Premium screen** and in the App Store description. Why: App Review requires both next
  to an auto-renewable subscription (guideline 3.1.2); the pages do not exist yet. The iOS page (2026-12-29) has the other disclosures
  before the plans (what closes when Premium ends, the daily limits, the cost of a page of parallel text) and no links: the app holds no
  address of either page, so the two links are added to `PremiumView` together with the addresses ([purchases](PURCHASES.md)).
- [ ] **Keep notifications apart from the API limits.** The public notification routes of both stores share 20 requests per second (burst 40) and 20 Lambda
  executions with the whole API ([capacity](OPERATOR_CLOUD.md#capacity)). Why: many renewals at once, or a flood of forged requests, would slow the app, and Apple gives up after five retries.
- [ ] **Decide about free Sandbox Premium.** While `Sandbox` is accepted, TestFlight testers get Premium without paying, since 2026-12-25
  including 20 hours of alignment a month (up to $1.86 each).
- [x] **Decide whether the 7-day trial of the yearly plan gives the whole quota.** Done 2026-12-26: there is no trial, the owner dropped it.
  Why it mattered: a person who never pays could use 20 hours of alignment and 5000 requests in the trial, up to $2.24.
- [ ] **Recheck the StoreKit tests on a simulator newer than iOS 26.5.** Why: Apple's bug makes `StoreKitPurchaseStoreTests` skip there, so CI does
  not check the StoreKit client. Tried on iOS 27.3 on 2026-12-26: they run, but the first process on a new simulator gets no certificate for
  local purchases, and the tests skip it. When CI moves to iOS 27, run them with `-retry-tests-on-failure -test-iterations 3
  -test-repetition-relaunch-enabled YES` or a second time, and check that they were not skipped.

### Google Play

Needs the app record and a first uploaded build from [the section below](#google-play-android-app). How it works: [purchases](PURCHASES.md#google-play-flow).

- [ ] **Create the payments profile** (Play Console → Settings → Payments profile) with bank and tax data. Why: without it subscriptions
  cannot be created.
- [ ] **Create the subscription** (Play Console → Monetize with Play → Products → Subscriptions) with the product id `premium` and two
  auto-renewing base plans, 1 month and 1 year; set the prices $5.99 and $39.99 (approved 2026-12-24) and add no offers: there is no free trial. Why: the backend
  accepts only this id, ids cannot be changed or reused, and the app shows only plans of one month and one year.
- [ ] **Create the service account that reads purchases:** in Google Cloud enable the Google Play Developer API and create a service account
  with a JSON key; in Play Console → Users and permissions invite its e-mail with "View financial data, orders, and cancellation survey
  responses" and "Manage orders and subscriptions" for this app. Use another account than the one that publishes builds. Why: the backend asks Google about
  every purchase and acknowledges it; Google refunds unacknowledged purchases after three days.
- [ ] **Put the JSON key in Secrets Manager** in the project's Region, never in Git. Its ARN is `googlePlaySecretArn`.
- [ ] **Create the notification channel** in Google Cloud Pub/Sub: a topic on which `google-play-developer-notifications@system.gserviceaccount.com`
  is Pub/Sub Publisher; a service account for the push; a push subscription to `https://<operator API>/v1/purchases/google/notifications`
  with authentication on, that service account and the audience `com.rubleuskia.foreignlanguagelearner`. Give
  `service-<project number>@gcp-sa-pubsub.iam.gserviceaccount.com` the role Service Account Token Creator on it. Why: the backend refuses pushes signed
  by another account or for another audience.
- [ ] **Deploy the operator stack with `googlePlaySecretArn` and `googlePlayPushAccount`.** Why: this puts Premium on sale in the Android app.
- [ ] **Turn the notifications on** (Play Console → Monetize with Play → Monetization setup → Real-time developer notifications): enter the
  topic and send a test notification, then check that Pub/Sub delivered it. Why: refunds and renewals reach the backend only this way while the
  app is closed.
- [ ] **Add licence testers** (Play Console → Settings → License testing) and with a build from a testing track buy both plans, cancel, restore,
  buy with the slow test card (pending), buy again after expiry in Google Play, refund, and buy for a second app account. Why: all tests so far replace Google.
  Testers are not charged, and a test month lasts 5 minutes.
- [ ] **Put the privacy policy and terms next to the offer** on the Android Premium screen as on iOS. Why: the pages do not exist yet.
- [ ] **Update the Data safety form** (purchase history is collected and tied to the account) and the content rating (digital purchases). Why: both were
  described for an app without purchases.

## Google Play (Android app)

The release machinery exists (`.github/workflows/publish-android.yml`, [releasing](RELEASING.md#android)); everything
below is an owner action in Play Console, Google Cloud or GitHub before the first upload.

- [ ] **Create the app `com.rubleuskia.foreignlanguagelearner` in Play Console** (developer account, the app record
      with its default language, "app", free). Why: the package name is fixed in `android/app/build.gradle.kts` and
      cannot change after publication, and the workflow addresses the app by it.
- [ ] **Enrol in Play App Signing and generate the upload key outside the repository** (`keytool -genkeypair …` in
      [releasing](RELEASING.md#signing-and-play-app-signing)); keep the keystore and both passwords in a password
      manager, never in Git. Google holds the app signing key; the first uploaded bundle registers the upload
      certificate. Why: a lost upload key costs a key reset through Play Console; a lost app signing key without Play
      App Signing would cost the package name.
- [ ] **Put the signing secrets in the GitHub environment `google-play`** (`ANDROID_UPLOAD_KEYSTORE_BASE64`,
      `ANDROID_UPLOAD_KEYSTORE_PASSWORD`, `ANDROID_UPLOAD_KEY_ALIAS`, `ANDROID_UPLOAD_KEY_PASSWORD`) and restrict the
      environment to `main`. Why: the workflow stops at "Validate configuration" without them; a build without them
      (the CI job, a developer machine) is signed with the debug key, which installs but is not accepted by Play.
- [ ] **Create the Play service account and grant it release access:** a service account in a Google Cloud project
      with a JSON key → `PLAY_SERVICE_ACCOUNT_JSON` in the same environment; Play Console → Users and permissions →
      invite the service account's e-mail with "View app information" and "Release to testing tracks" on this app
      only. Why: the workflow uploads through the Play Developer API; production stays a manual promotion in the console.
- [ ] **Make the first upload as a draft.** A new app is a draft until its first release is created in Play Console
      and the Play API refuses `completed` releases on it: run the workflow with `release_status` = `draft` and
      complete the release in the console, or upload the first bundle by hand. Why: otherwise the upload step fails
      after a successful build.
- [ ] **Check the target API level before the first upload.** Play requires new apps to target an Android version
      within a year of the latest release. API 35 was required from 31 August 2025 and the next level was expected from
      31 August 2026; that date has passed, so read the current requirement in Play Console or Google's target API level
      page before the upload and do not rely on this item for the number. `targetSdk`/`compileSdk` are 35 and
      `android/gradle/libs.versions.toml` pins the libraries that wait for SDK 36 (Media3 1.9+); bump them together.
- [ ] Replace the placeholder launcher icon (`android/app/src/main/res/drawable/ic_launcher_foreground.xml`) with the
      real artwork and add the Play listing assets.
- [ ] **Fill the store listing:** app name, short and full descriptions in ru/en/pl (the interface languages), phone
      and 7"/10" tablet screenshots, the 1024×500 feature graphic and the 512×512 icon, category, contact e-mail, and
      the privacy policy URL shared with iOS (the https pages in the Apple section). Why: Play does not let a release
      reach production without them.
- [ ] Fill the Data safety form: learning data stays on the device (`allowBackup="false"`, data extraction rules
      exclude everything); only request texts (the selected text and its bounded context for translations and
      explanations) reach the backend over TLS, and signing in gives the Google account identity to the Cognito pool
      ([accounts](ACCOUNTS.md)). No analytics, no advertising ID. Same privacy policy as iOS.
- [ ] **Declare the foreground services** in Play Console → App content → Foreground service permissions: `mediaPlayback` (a book plays with the
      screen off) and `dataSync` (a book the learner has asked for goes on downloading with the screen off, `DownloadService`). Each needs a
      description and a link to a video that shows it. Why: Play refuses a release that targets API 34 or later and uses a type that is not declared.
- [ ] **Complete the content rating questionnaire (IARC)** in Play Console → App content: no user-generated content
      shared with others, digital purchases (Premium), no web browser in the app. Why: an
      unrated app cannot be published, and the rating decides the countries.
- [ ] Decide on ML Kit: devices without Google Play services get no on-device translation
      (`docs/ANDROID_IMPLEMENTATION_PLAN.md`, 4.1); state it in the listing or ship an alternative.
- [ ] **Publish a web page for account deletion requests.** The in-app deletion Google Play requires is written (2026-12-24, see
      Sign-in and accounts above), but Play also requires a **web link** where users request deletion without the app (declared in
      the Data safety form, next to the privacy policy). The page must name what is deleted and what is kept, as in
      [accounts](ACCOUNTS.md#deleting-an-account).
- [ ] **Third-party notices:** `docs/THIRD_PARTY_NOTICES.md` lists the Android libraries and their licences; decide
      where the app shows them (Settings → About, or the listing), as Apache-2.0 asks for the notice to accompany the
      distribution.
- [ ] Check the Google sign-in on a real Android device against the production pool: the Custom Tab opens the hosted
      UI, the callback returns through `CognitoCallbackActivity`, "Switch Google account" (after the sign-out URL above)
      and the guest transfer. Why: `AccountSectionTest` renders the screen from state values; the browser round trip is
      checked only by hand (`android/README.md`, "Profiles").
- [ ] Run the Compose instrumented tests before a release build: `./gradlew :app:pixel7Api35DebugAndroidTest` (Gradle
      managed device, downloads the `aosp-atd` API 35 image once) or `./gradlew :app:connectedDebugAndroidTest` on a
      booted emulator. Why: CI runs only the JVM tests; the library, onboarding and built-in-library flows are checked
      on a device by hand.
- [ ] Confirm that the Android client downloads a book with the key of its address and that the
      download hosts are in `S3ArtifactUrl`'s allowlist. Why: a host change in the stack silently breaks every download.

## Backend and content

- [ ] **Decide on the 42 published books whose text is partly not narrated.** Why: in the first group whole pieces of the book have no audio, so
  the highlighting jumps over them. The groups and what to do with each are in [the triage](BOOK_TIMINGS_2026-12-31.md); check a repaired book with
  "Проверить книги" on the page "Эвалы" of Cloud Control ([evals](EVALS.md)).
- [x] **Replace the watermarked bundled covers.** (2026-12-22: the six JPEGs in `App/Resources/Covers` were
  Unsplash+ preview photographs with tiled watermarks, visible on every book card; they are now original
  illustrations drawn by a script, with no third-party licence. If photographic covers are wanted later,
  license them first and keep the filenames, which are stored identifiers.)

- [ ] **Move the AWS project to the paid plan before release.** The project (eu-north-1) is on the AWS free account plan
  (checked 2026-12-24 with `aws freetier get-account-plan-state`: $72.11 of credits left, plan ends 2027-05-01). A free plan
  ends after six months or when the credits run out, whichever comes first, and the account then closes automatically:
  the API, the library bucket and the workers stop, and the data is deleted after 90 days unless the plan is upgraded.
  Public traffic and up to 4 workers would use the credits up quickly. The project owner upgrades in AWS Settings →
  Billing; the remaining credits carry over to the paid plan. Then set a budget and alerts in Billing and Cost Management,
  and decide on a spend limit (a limit pauses the project when reached). The plan does not raise service quotas by
  itself: the Fargate vCPU quota is requested separately (see the item on 4 alignment workers).

- [ ] **Size the API limits again before a wider audience.** Production allows 20 requests per second (burst 40) and 20 at once since
  `v0.0.1-backend.538` (2026-12-25), with alarms at 80% of each ([capacity](OPERATOR_CLOUD.md#capacity)). The numbers are an estimate for 100 daily
  users, not a measurement: compare them with the real traffic of the first users, then raise the limits or serve the catalog from a cache, and measure
  download traffic.
- [ ] **Publish the prepared catalog.** Ordinary accounts see and import only books whose alignment is finished, so the
  catalog is as large as the published part of the [local bulk alignment](CATALOG.md#local-bulk-alignment). Finish it before
  the release, and repeat it when a weekly refresh brings new or changed books.
- [ ] **Release the worker image with personal jobs.** An older worker rejects jobs whose owner is not `system`, so own books of
  ordinary accounts would stay queued. Publish the image together with `OperatorAlignment`, then run one alignment from an
  ordinary Google account end to end.
- [ ] **Turn on 4 alignment workers at release.** Set `"bookWorkerLimit": "4"` in the `context` of `.cloud-control/config.json`,
  run Cloud Control plan and deploy (the worker image of this change must already be live). Each worker has 8 vCPU, so four
  of them fill the project's Fargate On-Demand vCPU quota in eu-north-1, which is 32 since 2026-12-24 (raised from 12 on
  support case 179806876800091). While four books align, no other Fargate task (a one-shot alignment, a benchmark) can start;
  raise the quota first if such tasks must run alongside, or for a fifth worker (40 vCPU). After the deploy, check that
  `BookScale` reports `limit: 4`, that the ConcurrencyAlarm threshold is 4 and that two books in a row run at the same time.
  Watch the Fargate cost: about $0.43 per worker-hour, up to four at once while books wait (decision
  `knowledgebase/decisions/2026-12-24-alignment-workers-run-on-8-vcpu-four-at-release.md`).
- [ ] **Recheck the alignment time estimate.** `BookEstimate` uses 7 s + 0.19 × audio length, measured on 8 vCPU with one
  book; the fixed part and the 5/90/5 split come from 2 vCPU, and the split between transcription and passages inside
  aligning is unmeasured. Compare `remaining_seconds` with real durations of the first production books and refit it.
- [x] **Deploy the change that removes the expiry of book files, and check the bucket after it.** Done 2026-12-30 with `v0.0.1-backend.608`:
  the bucket has the one rule `AbortIncompleteMultipartUploads`. The 30-day rule was removed from the
  live artifacts bucket by hand on 2026-12-29; a deployment from a commit before this change puts it back, and the files older than
  30 days are expired the next night (recoverable for 30 days from their old versions). After the deployment
  `aws s3api get-bucket-lifecycle-configuration` for the bucket must show one rule, `AbortIncompleteMultipartUploads`. Details:
  `knowledgebase/decisions/2026-12-29-book-files-in-s3-have-no-expiry.md`.
- [ ] **Describe uploads of own files to users.** Audio and text now leave the device for ordinary accounts: cover it in the privacy
  policy, the App Store privacy answers and the terms (the learner must have the right to the files). Neither the files nor the job records expire
  (decision `knowledgebase/decisions/2026-12-29-book-files-in-s3-have-no-expiry.md`): say that they are kept until the account is
  deleted, which removes both.
- [ ] **Bring the Android alignment screen to the iOS one.** It respects the limits, but still has three steps and accepts audio ZIPs instead of several
  audio files, while iOS does everything with one button. Why: both apps should explain the main way of adding a book in the same way.
- [ ] Catalog items deferred before release: measured large-book limits, entitlement policy, mobile
  download policy, source update UX, cache cleanup, full localization, accessibility and production
  acceptance. See [catalog](CATALOG.md) and [future improvements](FUTURE_IMPROVEMENTS.md).
- [ ] Long catalog books (2026-12-23): the worker image with the bounded-memory guided alignment and the
  catalog input bounds is deployed (v0.0.1-backend.438), *Wesele* (3.94 h, 107 tracks) succeeded on Fargate
  at about 1.4 GiB peak memory, and the other 159 long books are queued after the short ones. Still to do:
  record memory and run time of a book of tens of hours (for example *Hrabia Monte Christo*, 50.7 h) when
  the queue reaches it; peak disk needs Container Insights or a worker-side measurement. Deploy between long books: Cloud Control waits for the
  running book, which can take a day. See [catalog long books](CATALOG.md#long-books).
- [ ] Record target-region (eu-north-1) prices and measured alignment runtime. See
  [alignment architecture](AWS_ALIGNMENT_BACKEND_ARCHITECTURE.md) and [benchmarks](ALIGNMENT_BENCHMARKS.md).

## On publication day

- [ ] Record the first publication date (in `AGENTS.md` and `knowledgebase/PROJECT.md`). From then on
  breaking changes need migrations; see the pre-release policy in `AGENTS.md`.
