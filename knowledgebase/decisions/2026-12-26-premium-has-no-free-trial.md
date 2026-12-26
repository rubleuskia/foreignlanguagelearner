---
title: "Premium has no free trial"
date: 2026-12-26
status: accepted
---

# Premium has no free trial

Decided by the product owner on 2026-12-26. The yearly plan was to start with 7 free days; that was a proposal, never on sale.
Both plans are now paid from the first day, in the App Store and in Google Play.

- What a learner can try without paying stays: three catalog books, three own books and 100 model requests for life.
- A trial gave the whole Premium quota to a person who may never pay, up to $2.24 of alignment and model requests
  ([the economics](../../docs/PREMIUM_ECONOMICS_2026-12.md)). That open question is closed with it.
- The code that read and showed a trial is removed, not switched off. On Android the app sells only the plain price of a base plan, so an
  offer created in Play Console by mistake is not sold unexplained. On iOS the App Store applies an introductory offer by itself: do not
  create one in App Store Connect.

Code: `App/Services/PurchaseStore.swift`, Android `premium/PlayPlans.kt`. How purchases work: [purchases](../../docs/PURCHASES.md).
