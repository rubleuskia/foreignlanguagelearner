---
title: "Remove the subscription backend instead of keeping it beside the account backend"
date: 2026-12-21
status: accepted
---

# Remove the subscription backend instead of keeping it beside the account backend

The subscription backend (Apple accounts, StoreKit, monthly allowances, async SQS translation, paid alignment)
was never deployed, and the shared account backend replaced its role. Keeping both meant two auth models, two
translation paths in the app and dead release tooling. Under the pre-release policy it is deleted outright,
with no compatibility code; git history keeps it for reference. A paid plan will be designed on the account
backend: entitlements in DynamoDB next to the trial counter, roles in Cognito groups, purchases verified by
the same backend. Sign in with Apple will be added to the same Cognito pool.
