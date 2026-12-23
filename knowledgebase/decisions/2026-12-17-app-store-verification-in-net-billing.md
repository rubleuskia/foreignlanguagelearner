---
title: "App Store verification in .NET Billing"
date: 2026-12-17
status: accepted
---

# App Store verification in .NET Billing

The .NET Billing service replaces the official Python SDK with a C# verifier
using reviewed, packaged Apple roots and Bouncy Castle's OCSP implementation.
Validate ES256 JWS, the StoreKit and Apple intermediate certificate extensions,
the app identity and environment, and each non-root certificate's online status.
Require an authorized responder, a matching certificate ID and a fresh signed
response. Cache successful status for at most 15 minutes within OCSP expiry.
Retry unavailable responders via the existing service and queue behavior.

Keep the existing DynamoDB keys, account ownership conditions and webhook
payload boundaries. Use a separate Billing Lambda artifact. Confirm the
packaged DER root hashes before publication and retain credentials in
Secrets Manager.
