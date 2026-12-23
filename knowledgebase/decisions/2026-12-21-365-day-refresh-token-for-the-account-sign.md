---
title: "365-day refresh token for the account sign-in"
date: 2026-12-21
status: accepted
---

# 365-day refresh token for the account sign-in

Supersedes the 30-day refresh token of 2026-12-18. Since the operator pool's client became the app's only
sign-in, its refresh token validity decides how often every learner signs in again. Cognito counts it from
sign-in, not from last use, so 30 days meant a monthly sign-in even for daily users. Raise it to 365 days;
access and ID tokens stay at 15 minutes, so group changes still reach the app within 15 minutes.

Refresh token rotation (sliding sessions) was not chosen: Cognito rotates only through the
`GetTokensFromRefreshToken` API, while the app and `operator-login` refresh at the hosted `/oauth2/token`
endpoint, so rotation would mean reworking both refresh paths.

Trade-off: a stolen refresh token (from a device Keychain or the Cloud Control session file) is usable for up to a
year instead of a month, and the token carries `aws.cognito.signin.user.admin`. Sign-out revokes it, token
revocation stays enabled, and removing or disabling the pool user ends it. If the operator's session file
needs a shorter life again, give Cloud Control its own app client rather than shortening every learner's
session.
