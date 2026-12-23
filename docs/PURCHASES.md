# Premium purchases

Status (2026-12-23): written and tested against stubs, not deployed and not on sale. Nothing here has met the real App Store
yet; the steps before that are in the [production checklist](PRODUCTION_CHECKLIST.md#premium-purchases). iOS only: Android
neither sells Premium nor enforces the book limits.

## What Premium changes

| | Free | Premium |
| --- | --- | --- |
| Catalog books | 3 for life | no limit |
| Own books | 3 for life | no limit |
| Audio synchronization | within the 3 own books | 20 hours a month |
| Cloud translations and explanations | 100 requests for life | the same 100: undecided, see the checklist |

Products: `com.rubleuskia.foreignlanguagelearner.premium.monthly` and `….premium.yearly` in one subscription group. The ids are
listed in `PremiumProduct` (app) and `AppleOptions.Products` (CDK). Prices come from the App Store; the local StoreKit file
uses the proposed $5.99 and $39.99 with a 7-day trial on the yearly plan.

## Flow

1. `GET /v1/me` returns `library.purchases: {app_account_token, products}` when the backend is configured for the App Store.
   Without it the app says Premium is not on sale.
2. The app buys with StoreKit 2 and attaches `appAccountToken`, a UUID derived from the person (SHA-256 of the trial key).
3. The app sends the signed transaction to `POST /v1/purchases/apple`. The backend checks Apple's signature, certificate
   chain and revocation (OCSP), the product and the token, then reads the subscription from the App Store Server API and
   stores until when it gives Premium. The answer is the new `library`.
4. Only then does the app finish the transaction. After a lost connection StoreKit delivers it again, and the app
   repeats step 3 at the next launch.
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

## Records

In the operator account table, without a TTL:

- `entitlement:{trial key}`: `revision` and `periods` (`source` `apple`, `google` or `grant`, `id`, `product_id`, `expires_at`,
  `verified_at_ms`). Premium lasts until the latest `expires_at`. Periods are separate, so refunding one subscription does not end
  another one or a gift from the owner.
- `purchase:{environment}:{original transaction id}`: `person`, whose subscription it is.

The table has no point-in-time recovery. Lost Apple periods return when the app reports its purchases; gifts do not.

## Configuration

CDK context, also accepted by Cloud Control:

| Key | Value |
| --- | --- |
| `appleApiSecretArn` | Secrets Manager secret `{"private_key": "<.p8 PEM>", "key_id": "…", "issuer_id": "…"}`. Setting it puts Premium on sale. |
| `appleEnvironments` | `Sandbox` (default) or `Production,Sandbox`. A released app needs both: App Review and TestFlight buy in Sandbox. |
| `appleAppId` | the numeric Apple ID of the app, required for `Production` |

While `Sandbox` is accepted, anyone with a Sandbox or TestFlight account of this app gets Premium without paying.

## Testing without Apple

No setting makes the backend accept unsigned or locally signed purchases: a stub in the deployed code would let anyone forge
Premium. Stubs exist only in test projects and Debug builds.

| Where | What is replaced | What is real |
| --- | --- | --- |
| `FakeAppStore`, `AppleCertificateFixture` (.NET tests) | Apple's network and certificate authority | signature, chain and OCSP checks, status rules, DynamoDB Local |
| `PremiumModelTests` | App Store and backend | purchase, restore and recovery logic |
| `StoreKitPurchaseStoreTests` | App Store, by Apple's local StoreKit testing | the StoreKit client |
| `--premium-fixture` (Debug app, UI test) | App Store and backend | the screens and the own-book limit |
| scheme **Premium StoreKit** | App Store by `Tests/StoreKit/Premium.storekit`, and the backend | the system purchase sheet |

`--book-limit-fixture` shows the same limit with Premium not on sale.

`StoreKitPurchaseStoreTests` is skipped on the iOS 26.5 simulator, where Apple's local StoreKit testing
[does not work](https://developer.apple.com/forums/thread/826364); the scheme is affected too. On 2026-12-23 the same tests
passed against iOS 17.2 in a throwaway project built from `PurchaseStore.swift`.
