---
title: "Independent paid-cloud foundation and verified subscription projection"
date: 2026-11-01
status: accepted
---

# Independent paid-cloud foundation and verified subscription projection

Adopt Cognito with Sign in with Apple for recoverable cloud identity, while retaining personal-key
translation as an explicit separate mode. Native login and StoreKit UI are not yet implemented.
Cognito authorization-code flow is configured for a public native client; the native implementation
must use PKCE S256. API routes require scoped access tokens and live Cognito subject/session checks.
Deleted-account tombstones block new cloud work and concurrent projection writes. Retain minimal
purchase ownership after deletion; deletion does not cancel Apple subscriptions. Apple authorization
revocation and retention/support policies remain launch prerequisites.

Keep cloud foundation and billing deployable without the gated alignment image via a separate CDK
entry point in the existing infrastructure package. Separate account, subscription and event tables
from temporary alignment content. A server-created UUID binds StoreKit purchases; a subscription
chain has one owner. Missing/foreign bindings and Family Sharing fail closed pending explicit recovery
policy. Billing originally used Apple's official SDK with reviewed packaged roots and online checks.
The 2026-12-17 decision above replaces the SDK. Always reconcile
current App Store Server API status on purchase sync/events; never derive current access from a
historical signed transaction or notification arrival order. Save ownership and projection with an
account-state condition and subscription revision in one transaction.

Persist verified minimal notification metadata before acknowledgment; dispatch from the DynamoDB
stream with bounded retries/dead letters, and repair through paginated scheduled SQS tasks. No raw
signed payloads or content in logs/storage. For initial development, reconcile after 30 minutes and
mark unexpired projections stale after 60 minutes. Expiry is checked on every read/admission. These
freshness defaults do not approve a subscription tariff, allowance, reset or production retention
policy. All compute features remain disabled until durable usage policy/admission is implemented.
