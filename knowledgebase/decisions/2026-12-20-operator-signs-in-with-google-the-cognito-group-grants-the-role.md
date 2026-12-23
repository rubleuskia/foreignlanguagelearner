---
title: "Operator signs in with Google; the Cognito group grants the role"
date: 2026-12-20
status: accepted
---

# Operator signs in with Google; the Cognito group grants the role

Replace the operator's Cognito username/password with Google as the only sign-in of the operator pool.
The pool keeps its retained resources; the app client allows only the hosted authorization code grant
with PKCE (`identity_provider=Google`, callbacks `fll://operator/callback` for the app and
`http://localhost:53180/callback` for `operator-login`) and token-endpoint refresh. A Google OAuth
**web** client is required because Cognito is the confidential party; its secret lives in Secrets
Manager (`{"client_secret"}`) and only its ARN reaches CDK. Membership in the Cognito group `operator`
grants the role (`cognito:groups` in the access token, plus the live `GetUser` subject check); the
`OPERATOR_USERNAME` comparison and the first-login subject pin are removed. Data starts clean: the
Google user is a new Cognito subject and earlier operator data is not migrated. The app's account
Google sign-in stays separate from the operator sign-in for now.
