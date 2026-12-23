---
title: "Thirty-day operator refresh token for Cloud Control checks"
date: 2026-12-18
status: accepted
---

# Thirty-day operator refresh token for Cloud Control checks

Supersedes "keep the current backend token lifetimes" from the native operator session decision
(2026-11-11) for the operator client only. Raise its refresh token validity from 1 day to 30 days;
access and ID tokens stay at 15 minutes, and Cognito access tokens cannot exceed one day anyway.
`operator-login --session-output` saves only the client ID and refresh token in a new mode-600
file. Cloud Control accepts that file where it accepts an access token file, mints a 15-minute access
token at test time and keeps it only in memory until a minute before expiry. Smoke checks then need a
password sign-in once a month instead of before every deploy.

Trade-off: the session file and the operator app's Keychain refresh token are 30-day credentials for
the operator account, including paid model calls. Token revocation stays enabled; a password change
or revocation ends them, and an expired session fails tests (admission stays paused) rather than
falling back to anything else. A separate low-privilege test user was rejected as extra
infrastructure for little gain while one operator exists.
