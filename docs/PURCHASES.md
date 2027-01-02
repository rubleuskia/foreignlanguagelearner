# Premium purchases

Status (2026-12-29): written and tested against stubs, not deployed and not on sale. Nothing here has met the real App Store
or Google Play yet; the steps before that are in the [production checklist](PRODUCTION_CHECKLIST.md#premium-purchases). iOS sells through
the App Store, Android through Google Play. Premium belongs to the app account, so it works on both whichever store was paid.

The rules below were approved by the owner on 2026-12-29
([decision](../knowledgebase/decisions/2026-12-29-the-free-plan-is-three-books-and-premium-is-the-catalog-own-books-and-the-cloud.md)).
On 2027-01-02 the owner changed the rules of the catalog: [three books of one's choice](../knowledgebase/decisions/2027-01-02-three-books-of-ones-choice-from-the-whole-catalog.md)
and [books added with Premium stay](../knowledgebase/decisions/2027-01-02-catalog-books-added-with-premium-stay-when-it-ends.md). The tables below and the backend follow them. **The apps do not yet:** they read
`free_catalog_books`, mark books "Free" and "Premium", close catalog books after Premium and cannot read the new answers of the backend. What this page
says about the screens describes the apps as they are.

## What Premium changes

| | Free | Premium |
| --- | --- | --- |
| Catalog books of 10 minutes or longer | 3 of one's choice, for good; a guest signs in first | up to 15 new ones a calendar month (UTC); they stay after Premium |
| Shorter works of the catalog | no limit, with an account | no limit |
| Own books, new files for a book | not included: adding one opens the Premium page | no limit on their number |
| Synchronizing own audio and text | not included | 20 hours of audio a calendar month (UTC), 10 books a day, one at a time |
| Own books kept in the cloud | — | 10 GB; a new upload that does not fit asks to delete a book from the cloud first |
| Cloud translations, explanations, questions | 100 requests for life | 5000 a calendar month (UTC) |
| Questions about a sentence | 30 a day | 30 a day |
| Downloads of books | 5 GB a day | 5 GB a day |
| Reading, the dictionary, practice, translation on the device | no limit | no limit |

One request is one word, phrase or question. A page of parallel text is sent as one request and costs one request for every three
sentences ([page translation](PARALLEL_TEXT.md#6-backend-route-post-v1page-translations)). "More precise" on a phrase costs 30 requests,
because it uses a dearer model. Everything else runs on one model for everyone. There is no free trial,
no introductory offer and no Family Sharing.

What each of these costs and how the prices hold against it is in [the economics of Premium](PREMIUM_ECONOMICS_2026-12.md).

## Limits

Every number above is a setting of the backend (CDK context, also accepted by Cloud Control) and reaches the apps in
`GET /v1/me` as `library.limits`, so a limit changes with a deployment and without a new version of an app. The apps show these numbers
on the Premium page and never numbers of their own.

**In the iOS app** the numbers are `PlanLimits`, read from `library.limits` and kept with the stored answer of the profile
(`PremiumSnapshot.limits`), so the texts have them without a connection too; `PremiumModel.limits` is the one place the screens read. A
guest who has never signed in on the device has no numbers, and every text then leaves them out: the Premium page says "The whole catalog
and your own books", the note under the files of a synchronization and the sign-in sheets end before the sentence with the number. No
other user-visible text holds a number of a plan.

| Setting | Default | `library.limits` | What it bounds |
| --- | --- | --- | --- |
| `freeCatalogBooks` | 3 | `catalog_books` | catalog books an account chooses without Premium, for life |
| `premiumCatalogBooks` | 15 | `premium_books_per_month` | new catalog books a UTC month with Premium |
| `shortWorkMinutes` | 10 | `short_work_minutes` | catalog works shorter than this count in neither limit |
| `trialRequests` | 100 | `trial_requests` | model requests of an account without Premium, for life |
| `premiumRequests` | 5000 | `premium_requests` | model requests a UTC month with Premium |
| `questionDailyLimit` | 30 | `questions_per_day` | sentence questions a person a UTC day |
| `premiumAlignmentHours` | 20 | `alignment_hours` | audio hours of own books a UTC month |
| `alignmentDailyLimit` | 10 | `alignments_per_day` | own books sent for synchronizing a UTC day |
| `premiumStorageGigabytes` | 10 | `storage_gigabytes` | own books of one person in the cloud, uploads and results together |
| `downloadDailyGigabytes` | 5 | `download_gigabytes_per_day` | books a person may download a UTC day |
| `trialDailyAttempts`, `premiumDailyAttempts` | 150, 600 | — | model requests one person may send a UTC day, failed ones included |
| `trialDailyLimit`, `premiumDailyLimit` | 3000, 25,000 | — | requests of all free users and of all subscribers together a UTC day; an alarm at 80% |

`library.limits.page_sentences_per_request` (3) and `library.limits.precise_translation_requests` (30) are fixed in the code. The button
"More precise" shows its price also to a guest, so 30 is the one number the app falls back to when it has no limits yet. What a person has used: `library.catalog_books` and `library.catalog_month` for catalog books, `library.model_requests` for requests and
`GET /v1/book-alignments/usage` for hours, books of the day and storage ([cloud alignment](CLOUD_BOOK_ALIGNMENT.md#limits)).

## When Premium ends

| | After Premium |
| --- | --- |
| Catalog books the person added, on either plan | stay, and can be downloaded again |
| New catalog books | the free places not taken yet: books added with Premium take them too, so one such book leaves two places, three or more leave none (`403 CATALOG_BOOK_LIMIT`) |
| Own books, also those synchronized with Premium | stay open |
| Own books in the cloud | stay there and can be downloaded again or deleted from the cloud |
| Adding and synchronizing own books | `403 PREMIUM_REQUIRED`; a job already queued finishes, and its result can be downloaded |
| Cloud translations and explanations | what is left of the 100 free requests |

**The lock in the apps, to be removed with the new rules.** Both apps store the answer of `GET /v1/me` per profile. A catalog book (`builtinLibraryID`) not in `free_catalog_books` opens only while `premium` was true at the last answer and
no more than 7 days have passed since `premium_expires_at`; the apps refresh the answer when they come to the foreground and before they
refuse a book. After the 7 days without a connection the app asks for one. The apps keep the latest time they have seen, so a clock
set back changes nothing. A closed book offers Premium. Why: [the decision](../knowledgebase/decisions/2026-12-25-catalog-books-added-with-premium-close-when-premium-ends.md).

The lock is enforced by the apps; the files are in private storage and not encrypted. The audio of phrases saved from a closed book still
plays in the dictionary and in practice; its boundaries cannot leave the automatic clip by more than 10 seconds
([decision](../knowledgebase/decisions/2026-12-26-manual-phrase-audio-boundaries-stay-within-ten-seconds-of-the-automatic-clip.md)).

App Store products: `com.rubleuskia.foreignlanguagelearner.premium.monthly` and `….premium.yearly` in one subscription group. The ids are
listed in `PremiumProduct` (app) and `AppleOptions.Products` (CDK). Prices come from the App Store; the local StoreKit file
uses $5.99 a month and $39.99 a year, approved by the owner on 2026-12-24; in Poland the prices are zł 29,99 a month and zł 199,99 a year
(approved 2026-12-29), and other countries follow the stores' conversion of the US prices. Neither plan has a free trial
([decision](../knowledgebase/decisions/2026-12-26-premium-has-no-free-trial.md)). The prices assume the 15% commission of the
Small Business Program, which is applied for before the first sale ([checklist](PRODUCTION_CHECKLIST.md#premium-purchases)).

Google Play: one subscription `premium` with a monthly and a yearly base plan. The id is listed in `GooglePlayOptions` (CDK); the app
gets it from the backend and recognizes the plans by their billing period (`P1M`, `P1Y`), so base plan ids and offers can be changed in Play
Console without a release.

The used-up month (`429 MONTHLY_LIMIT_REACHED`) and the used-up attempts of a day (`429 DAILY_ATTEMPTS_REACHED`, "Too many requests today.
Try again tomorrow.") are plain messages without "Retry" in every model feature: Premium does not lift them.

When the free model requests are used up (`403 TRIAL_EXHAUSTED`), "Get Premium" stands in both apps where "Retry" is for other failures: under a translation, a
question, the explanation of a word, and in practice and on the page of a phrase. The first such failure after the app starts opens the Premium page by itself
(on iOS not on the page of a phrase, whose failure is an alert); if Premium is active when the page closes, the request is sent again. Saving a phrase never opens it.
On Android the line of the reader that replaces the automatic translations ([parallel text](PARALLEL_TEXT.md#1-parallel-text-modes)) has the
button too but never opens the page by itself, because the reader asked for nothing; and while Premium is not on sale the button is absent
everywhere and nothing opens.

Adding an own book, synchronizing own audio and text, and new files for a book need Premium. A guest and an account known to have no Premium
get the Premium page at once, in place of the import; after a purchase the import that was asked for opens. Before the files enter the library
the app asks `GET /v1/me` again; without a connection the last known Premium is enough. The built-in books, YouTube, restoring a backup and the
result of a synchronization that was already made are free of this check. Books imported on the device never reach the backend, so this is
checked by the apps against `library.premium`; synchronizing is checked by the backend too.

Before a purchase the Premium page says that catalog books close when Premium ends and own books stay open, how many questions and
gigabytes of downloads a day there are, and that a page of parallel text uses one request for every three sentences (the numbers from
`library.limits`). The links to the Terms of Use and the Privacy Policy belong there too; neither app shows them yet, because the
pages have no address ([checklist](PRODUCTION_CHECKLIST.md#premium-purchases)). "Get Premium" is shown only while the backend sells Premium
for the store of the app (`library.purchases` on iOS, `library.google_purchases` on Android): on iOS that holds for the plans of the
Premium page, the row in Settings, the button beside a failed translation, question or explanation, the alert on the page of a phrase,
the line in the reader, and the page that opens by itself after the first such failure. While Premium is not on sale the message of the
failure stands alone.

**What the Premium page shows of the use (iOS).** Without Premium: "Free requests: 40 of 100" (`library.model_requests`). With Premium:
"Requests this month: … of …", "Synchronization hours this month: 3.5 of 20" and "Your books in the cloud: 1.75 GB of 10 GB" with the row
"Manage cloud storage" (`GET /v1/book-alignments/usage`; sizes in units of 1000, as the backend counts gigabytes). An account without
Premium that still has books in the cloud sees the storage row and "Manage cloud storage" as well. The rows of the hours and the storage
are asked for after the page has its plans and are left out while that answer is missing. "Manage cloud storage" opens
[the books in the cloud](CLOUD_BOOK_ALIGNMENT.md#books-in-the-cloud-in-the-app).

The Android app keeps `limits`, `model_requests` and whether Premium is on sale with the stored answer of the profile, so the numbers and
the offer are the same offline; a guest and an account that was never online see the texts without numbers. The Premium page shows
"Free requests: N of M" without Premium and "Requests this month: N of M" with it, and with Premium the synchronization hours and the
cloud storage from `GET /v1/book-alignments/usage`, with "Manage cloud storage" ([storage](CLOUD_BOOK_ALIGNMENT.md#limits)). Without
Premium the storage line and the button appear only while the cloud still holds books of the person. Where each part lives:
[the Android README](../android/README.md#premium-and-the-limits-of-the-server).

## App Store flow

1. `GET /v1/me` returns `library.purchases: {app_account_token, products}` when the backend is configured for the App Store.
   Without it the app says Premium is not on sale.
2. The app buys with StoreKit 2 and attaches `appAccountToken`, a UUID derived from the person (SHA-256 of the trial key).
3. The app sends the signed transaction to `POST /v1/purchases/apple`. The backend checks Apple's signature, certificate
   chain and revocation (OCSP), the product and the token, then reads the subscription from the App Store Server API and
   stores until when it gives Premium. The answer is the new `library`.
4. Only then does the app finish the transaction. After a lost connection StoreKit delivers it again, and the app
   repeats step 3 at the next launch and whenever the Premium page is opened.
5. Renewals, refunds and billing problems arrive at `POST /v1/purchases/apple/notifications` (App Store Server Notifications
   V2). It is public, since Apple cannot sign in, but accepts only payloads signed by Apple.

The device and the notification say only *which* subscription changed. What it gives is always read from the App Store at that
moment, so repeated, late and reordered messages are harmless and no event log is kept. A missed notification is repaired
when the app reports its current purchases at launch.

| App Store status | Premium |
| --- | --- |
| subscribed | until the paid date |
| grace period | until the end of the grace period |
| billing retry, expired | ends now |
| refunded, revoked | ended at the refund |

| Error | Meaning |
| --- | --- |
| `503 PURCHASES_UNAVAILABLE` | the backend is not configured for the App Store |
| `409 PURCHASE_ACCOUNT_CONFLICT` | the subscription was bought for another account |
| `409 ACCOUNT_BINDING_REQUIRED` | bought outside the app, for example with an offer code in the App Store: no token, so no known owner |
| `400 INVALID_APPLE_SIGNATURE`, `UNSUPPORTED_PRODUCT`, … | not a purchase of this app |
| `503 APPLE_STATUS_UNAVAILABLE`, `APPLE_VERIFICATION_UNAVAILABLE` | Apple did not answer; the app or Apple repeats the message |

## Google Play flow

1. `GET /v1/me` returns `library.google_purchases: {account_id, products}` when the backend is configured for Google Play.
2. The app buys with the Play Billing Library and attaches `account_id` as the obfuscated account id. It is the same UUID as Apple's
   `app_account_token`.
3. The app sends the purchase token to `POST /v1/purchases/google`. The backend reads the subscription from the Google Play Developer API
   (`purchases.subscriptionsv2.get`), checks the product and the account, stores until when it gives Premium and answers with the new `library`.
4. The backend, not the app, acknowledges the purchase after storing it. Google refunds a purchase nobody acknowledged within three days, so
   a buyer who never got Premium gets the money back. The app reports unacknowledged purchases again at launch and when it returns to
   the screen.
5. Renewals, cancellations and refunds arrive at `POST /v1/purchases/google/notifications` (Real-time developer notifications through a Pub/Sub
   push subscription). It is public, but accepts only requests with Google's signed token for our push service account and the package name
   as the audience.

As with Apple, a message only names a subscription, and what it gives is read from Google at that moment.

| Google Play state | Premium |
| --- | --- |
| active, in grace period | until the expiry time |
| canceled | until the paid period ends |
| on hold, paused, expired | ends now |
| pending (cash, a parent's approval) | nothing yet; the app says it waits, and the purchase is reported once paid |

A refund without revocation in Play Console leaves the subscription active at Google, and so Premium. A subscription bought again in Google Play
itself carries the account of the expired one, which the backend uses. "Manage subscription" opens Google Play and is shown only on a device
whose Google account holds the subscription.

| Error | Meaning |
| --- | --- |
| `503 PURCHASES_UNAVAILABLE` | the backend is not configured for Google Play |
| `409 PURCHASE_ACCOUNT_CONFLICT` | the subscription was bought for another account |
| `409 ACCOUNT_BINDING_REQUIRED` | bought outside the app, and Google names no account |
| `400 INVALID_GOOGLE_PURCHASE`, `UNSUPPORTED_PRODUCT` | not a purchase of this app |
| `503 GOOGLE_STATUS_UNAVAILABLE` | Google did not answer; the app or Pub/Sub repeats the message |
| `401 INVALID_GOOGLE_NOTIFICATION` | the notification was not sent by our Pub/Sub subscription |

Google does not document which status code an unknown or very old token gets; 400, 404 and 410 are treated as "not a purchase".

## Records

In the operator account table, without a TTL:

- `entitlement:{trial key}`: `revision` and `periods` (`source` `apple`, `google` or `grant`, `id`, `product_id`, `expires_at`,
  `verified_at_ms`). Premium lasts until the latest `expires_at`. Periods are separate, so refunding one subscription does not end
  another one or a gift from the owner.
- `purchase:{environment}:{original transaction id}`: `person`, whose App Store subscription it is.
- For Google Play the id of a subscription is `google:{SHA-256 of the purchase token}`; the token itself is not stored.

The table has no point-in-time recovery. Lost periods return when the app reports its purchases; gifts do not.

## Configuration

CDK context, also accepted by Cloud Control:

| Key | Value |
| --- | --- |
| `appleApiSecretArn` | Secrets Manager secret `{"private_key": "<.p8 PEM>", "key_id": "…", "issuer_id": "…"}`. Setting it puts Premium on sale. |
| `appleEnvironments` | `Sandbox` (default) or `Production,Sandbox`. A released app needs both: App Review and TestFlight buy in Sandbox. |
| `appleAppId` | the numeric Apple ID of the app, required for `Production` |

| `googlePlaySecretArn` | Secrets Manager secret with the JSON key of the service account. Setting it puts Premium on sale in the Android app. |
| `googlePlayPushAccount` | e-mail of the service account that signs the Pub/Sub push requests, required with the secret |

Purchases of Google Play licence testers are always accepted: only accounts listed in Play Console can make them, and they are not charged.

While `Sandbox` is accepted, anyone with a Sandbox or TestFlight account of this app gets Premium without paying.

## Testing without the stores

No setting makes the backend accept unsigned or locally signed purchases: a stub in the deployed code would let anyone forge
Premium. Stubs exist only in test projects and Debug builds.

| Where | What is replaced | What is real |
| --- | --- | --- |
| `FakeAppStore`, `AppleCertificateFixture` (.NET tests) | Apple's network and certificate authority | signature, chain and OCSP checks, status rules, DynamoDB Local |
| `PremiumModelTests` | App Store and backend | purchase, restore and recovery logic |
| `StoreKitPurchaseStoreTests` | App Store, by Apple's local StoreKit testing | the StoreKit client |
| `--premium-fixture` (Debug app, UI test) | App Store and backend | the screens and the own-book limit |
| `FakeGooglePlay` (.NET tests) | Google's network and signing keys | the API client, token signature checks, state rules, DynamoDB Local |
| `PremiumModelTest`, `PlayPlansTest` (Android) | Google Play and backend | purchase, restore and recovery logic, the choice of plans |
| `PremiumFlowTest` (Android, JVM with Robolectric) | Google Play and backend | the import wizard, the Premium screen and the library: limit, purchase, added book |
| `PremiumTermsTest` (Android, JVM with Robolectric) | Google Play and backend | the numbers of the server on the screens, what is used, no offer while not on sale, the books in the cloud |
| fixtures `premium` and `book-limit` (Android Debug build, [how to start](../android/README.md#build-test-run)) | Google Play and backend | the whole app with the own-book limit |
| scheme **Premium StoreKit** | App Store by `Tests/StoreKit/Premium.storekit`, and the backend | the system purchase sheet |

`--book-limit-fixture` shows the same limit with Premium not on sale. The stub backend of both gives the numbers of the plans
(`PremiumUIFixture.limits`), so the screens under test show numbers from an answer, as in production; `--cloud-storage-fixture` adds two
own books kept in the cloud for the Premium page and the sheet "Books in the cloud".

On Android the stand-ins live in `app/src/debug`; `app/src/release` binds only the real Google Play and backend. `PlayPurchaseStore`, the
client of the Billing Library itself, has no automated test: Google offers no local store, so it is checked with licence testers.

`StoreKitPurchaseStoreTests` is skipped on the iOS 26.5 simulator, where Apple's local StoreKit testing
[does not work](https://developer.apple.com/forums/thread/826364); the scheme is affected too. The version alone decides: on a GitHub
runner the products load, but a purchase never returns, and the tests used to run the job into its timeout. On 2026-12-23 the same tests
passed against iOS 17.2 in a throwaway project built from `PurchaseStore.swift`.

On iOS 27.3 local StoreKit testing works, except in the first process after a simulator was created or erased: StoreKit logs `Failed to fetch
Xcode Test certificates … invalidApp` and calls every purchase unverified, so the tests skip. Waiting does not help; run them again.
