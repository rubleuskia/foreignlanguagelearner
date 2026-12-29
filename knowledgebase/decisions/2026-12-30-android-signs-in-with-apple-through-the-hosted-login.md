---
title: "Android signs in with Apple through the hosted login"
date: 2026-12-30
status: accepted
---

# Android signs in with Apple through the hosted login

Premium belongs to the app account, and an account made with Sign in with Apple on an iPhone could not be opened on Android, which
offered Google only. Part of the Premium rules the owner approved on 2026-12-29: Android gets an Apple button beside Google wherever
it offers a sign-in.

- **The same hosted login as iOS** (`identity_provider=SignInWithApple`, the same app client, callback `fll://operator/callback` and
  scopes), in a Chrome Custom Tab. Nothing new is configured in Cognito or at Apple; the stack must have the `appleSignIn…` settings,
  as it has since 2026-12-25.
- **The profile on the device is named as on iOS**: `apple-` and the first 16 bytes of the SHA-256 of `apple|subject`, so the same
  account has the same identity in both apps.
- **An Apple and a Google account of one person stay two accounts**, as decided for iOS: Apple may give a relay address, so they are
  never joined by email.
- **"Switch account" signs in with the provider of the open account;** another provider is reached through "Sign out".
- **The stored session carries its provider and has no default**, so a session saved by an earlier test build is not read and the
  person signs in once more. The app is not published; a default of Google would have been a compatibility layer.

The alternative, Apple's own JavaScript or a native library for Android, was not taken: Apple has no Android SDK, and the hosted login
already does the exchange.

Not tried on a device: Apple's page in the Custom Tab and the return to the app
([checklist](../../docs/PRODUCTION_CHECKLIST.md)). See [accounts](../../docs/ACCOUNTS.md).
