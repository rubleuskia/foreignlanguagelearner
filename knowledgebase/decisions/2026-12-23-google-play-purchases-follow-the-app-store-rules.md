---
title: "Google Play purchases follow the App Store rules; the backend acknowledges them"
date: 2026-12-23
status: accepted
---

# Google Play purchases follow the App Store rules; the backend acknowledges them

How it works: [purchases](../../docs/PURCHASES.md#google-play-flow). The rules it follows:
[Premium is granted from the App Store's current state](2026-12-23-premium-is-granted-from-the-app-store-s-current-state-and-only.md).

- The same rule: a purchase token or notification only names a subscription, Google's API says what it gives, and only the backend grants it.
- The backend acknowledges a purchase, not the app. Google refunds an unacknowledged purchase after three days, so nobody pays for Premium
  they did not get. Acknowledging in the app was rejected: it could come before the backend knows the purchase.
- One Play subscription with two base plans instead of two products as in the App Store: Google then handles the change of a plan and one
  trial per person. The app recognizes plans by billing period.
- `google_purchases` is a field of its own in `GET /v1/me`, because a store can be configured without the other and each app must sell only
  through its own.
- The purchase token is a credential, so records keep only its hash.
- The app uses the plain Billing Library, not its Kotlin extension, which needs a newer Kotlin than the project.
