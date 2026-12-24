---
title: "Each account has its own consent to cloud analysis"
date: 2026-12-24
status: accepted
---

# Each account has its own consent to cloud analysis

The switch "Enable cloud analysis" was stored for the whole device. When one learner signed out and another signed in, analysis was
already on for the second one, who had never agreed, and deleting the account did not remove the consent. That contradicted
[consent is given only by the user's own switch](2026-12-24-consent-to-cloud-analysis-is-given-only-by-the-users-own-switch.md).
The product owner chose on 2026-12-24 between a consent per account, a reset at every sign-out and the shared switch.

- Every account starts with analysis off and keeps its own choice on this device, so a returning learner is not asked again.
- Deleting the account, or its data on this device, deletes the consent.
- Data moved from the guest into an account does not bring the guest's consent with it.
- This replaces the device-wide setting described in
  [Android phase 8](2026-12-23-android-phase-8-profiles-switch-through-the-hilt-profile-scope.md); the rest of that decision stands.
- iOS: the key is one of the profile's values in `ProfileDefaults`. Android: `DeviceSettings` keeps one key per profile next to the
  active profile, so the switch of the account and of its consent is one write.
