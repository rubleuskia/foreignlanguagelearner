---
title: "Sign in with Apple goes through the hosted login"
date: 2026-12-24
status: accepted
---

# Sign in with Apple goes through the hosted login

App Review guideline 4.8 requires Sign in with Apple next to Google. The iOS app opens it like Google's sign-in: the Cognito hosted login with
`identity_provider=SignInWithApple`. The button is Apple's own (`ASAuthorizationAppleIDButton`).

- One session, one kind of token and one backend check for both providers. The native Apple sheet would need a second way to turn an Apple
  token into a Cognito session.
- Google and Apple accounts of one person are not joined. Apple may give a relay address, and joining by email would let one account take over another.
- Cognito does not keep Apple's refresh token, so account deletion cannot revoke it. We follow the fallback in Apple's TN3194: delete the data and
  tell the person how to unlink the app in iOS Settings. If App Review asks for revocation, deletion will need a fresh Apple authorization.
- The button is always shown. A switch that hides it until the provider is deployed could be forgotten and fail the review.
- iOS only: Google Play has no such rule. An Apple account and its Premium therefore do not work on Android.
