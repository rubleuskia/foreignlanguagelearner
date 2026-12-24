---
title: "Live tests sign in as a synthetic Cognito user"
date: 2026-12-24
status: accepted
---

# Live tests sign in as a synthetic Cognito user

Model features could be tested live only after a person signed in with Google, so a deleted OpenAI key went unnoticed for days. Agents now
test them as `live-test`, a user of the production pool without the operator role.

The app client additionally allows `ALLOW_ADMIN_USER_PASSWORD_AUTH`. `AdminInitiateAuth` needs AWS credentials of the project, whose holder
controls the pool anyway, so the public surface does not grow: there is still no public password or SRP flow. The password is random for every
run and not stored, so there is no secret to leak or rotate.

Debug builds accept a session file from their own container; release builds do not contain (iOS) or refuse (Android) that path. Opening it
switches cloud analysis on. This is the one exception to
[consent only by the user's own switch](2026-12-24-consent-to-cloud-analysis-is-given-only-by-the-users-own-switch.md): the test user is no person.

Rejected: keeping a person's refresh token (agents would act as that person, possibly an operator); a separate stage (more to run, and it would
not check the production key and settings); a bypass of authentication in the backend (a hole in production).
