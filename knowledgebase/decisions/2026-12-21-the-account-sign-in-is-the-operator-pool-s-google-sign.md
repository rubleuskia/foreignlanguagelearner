---
title: "The account sign-in is the operator pool's Google sign-in"
date: 2026-12-21
status: accepted
---

# The account sign-in is the operator pool's Google sign-in

The app had two Google sign-ins: the account (direct Google OAuth, identity only, no tokens kept) and a separate
operator login for the built-in library through the Cognito pool. They are merged: the account signs in through the
pool's hosted Google login and keeps the Cognito session, and the operator role is the pool's `operator` group, as
before. The app reads `cognito:groups` from the ID token only to choose the library routes; the backend stays the
authority on every call. Profiles are still keyed on the Google subject, taken from the ID token's `identities`
claim. The pool's Google identity provider uses the web OAuth client, so while its consent screen is in Testing only
listed test users can sign in; publishing the app needs that client verified and in production.
