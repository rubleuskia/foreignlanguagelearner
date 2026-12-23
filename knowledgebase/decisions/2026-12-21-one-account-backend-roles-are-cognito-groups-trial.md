---
title: "One account backend; roles are Cognito groups; trial is a lifetime request count"
date: 2026-12-21
status: accepted
---

# One account backend; roles are Cognito groups; trial is a lifetime request count

The deployed operator stack becomes the one account backend instead of building the separate subscription
backend. Every Google sign-in is a user; Cognito groups only grant roles (`operator` today), because group
claims change only on the next token. Allowances and the trial live in DynamoDB and are checked on each request.

The free trial is 100 model requests per person for life (variant 1 of the trial analysis), on the cheapest
model. It is counted in the same transaction as admission and refunded when the request fails, so a provider
outage does not use it up. The counter key is a hash of the external identity (`Google:{subject}`), not the
Cognito subject, and has no TTL: deleting the account must not reset the trial, and the stored key does not
reveal the Google subject. A shared daily cap over all trial users bounds cost from mass account creation.
Sign in with Apple comes later and will hash `SignInWithApple:{subject}` the same way.
