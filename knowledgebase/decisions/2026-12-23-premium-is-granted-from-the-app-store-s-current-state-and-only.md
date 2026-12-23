---
title: "Premium is granted from the App Store's current state, and only the backend grants it"
date: 2026-12-23
status: accepted
---

# Premium is granted from the App Store's current state, and only the backend grants it

- A signed purchase or notification only names a subscription. Its state is read from the App Store Server API each time, so
  no event log, queue or ordering is needed. Storing events and replaying them, as the removed backend did, was rejected.
- The stub of the App Store is never in deployed code, not even behind a setting: a wrong setting would let anyone forge Premium.
  Tests replace the network and Apple's certificate authority below the real verifier instead.
- A subscription belongs to the app account that bought it (`appAccountToken`), not to the Apple Account. Buying again from another
  account moves it. Sharing one subscription between several accounts was rejected.
- The token is derived from the person, not stored, so recreating the account keeps the subscription.
- Decided by the owner: Premium has 1000 model requests a month. They are counted apart from the lifetime trial, so what is left of the
  trial is still there after Premium ends, and per calendar month rather than per billing period, as the synchronization hours are.
- Prices and the subscription trial were not decided here; they await the owner.
