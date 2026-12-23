---
title: "Device-verified Google accounts with isolated local profiles"
date: 2026-12-20
status: accepted
---

# Device-verified Google accounts with isolated local profiles

Sign-in exists to keep several learners' data apart on one device; learning data stays local. Google is the
first provider because it needs no paid Apple Developer team. The app runs Google OAuth (code + PKCE, nonce) itself
and checks the ID token claims on the device; it stores no Google tokens. The profile id is
`google-` + SHA-256 of the subject, so a later Cognito federation can map the same Google user to the same
profile. Learning data (SwiftData store, book files, journals, vocabulary index, derived caches and the
`source-language.`/`learning.`/`onboarding.` preferences) is per profile; interface, reader appearance, personal
OpenAI key, translation settings, operator library and cloud sessions are per device. The guest keeps the
original storage layout, so no migration runs for guests. Guest data moves into an account only once per device,
only into an account without local data, only after the learner confirms, and never merges. Sign in with Apple,
server accounts and sync remain future work; the existing paid-cloud Apple/Cognito account stays separate.
