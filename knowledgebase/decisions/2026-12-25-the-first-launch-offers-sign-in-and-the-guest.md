---
title: "The first launch offers sign-in and the guest"
date: 2026-12-25
status: accepted
---

# The first launch offers sign-in and the guest

A new installation of the iOS app opens on `SignInWelcomeView`: Sign in with Apple, Sign in with Google, or continue as a
guest, with a note that some features are not available to a guest. Before, the app opened the guest's library at once, and a
learner found the account only in Settings, although the whole catalog and translations with context need it.

- The screen is shown once per device (`account.welcome-shown.v1`, not a per-profile key). Signing out still leads to the
  guest's library: the account's own message promises that.
- An account stays optional. Making it mandatory was not considered: free books, own books and practice work without one.
- The Google button follows Google's branding (its colours, an untinted "G") and has the size and corners of Apple's, so
  neither provider is more prominent. Both screens use the same `SignInButtons`.
- Signing in does not turn on cloud analysis: [each account has its own consent](2026-12-24-each-account-has-its-own-consent-to-cloud-analysis.md).
  When to ask for it is an open question in `docs/IOS_FEEDBACK_2026-12-25.md`.
