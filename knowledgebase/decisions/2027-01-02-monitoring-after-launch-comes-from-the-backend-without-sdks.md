---
title: "Monitoring after launch comes from the backend: no third-party SDK in the first public build, purchase events are logged"
date: 2027-01-02
status: accepted
---

# Monitoring after launch comes from the backend: no third-party SDK in the first public build, purchase events are logged

Decided by the owner on [the monitoring plan](../../docs/MONITORING_PLAN_2027-01.md) (variant A).

- **The first public build has no crash or analytics SDK and sends no telemetry.** The prepared store answers ("No analytics, no advertising ID") and the
  privacy policy stay as they are. Crashes are read in Xcode Organizer, App Store Connect and Android vitals. What this cannot show (why people leave
  the Premium page, local imports, speed on other people's phones) is accepted. Rejected for now: an own telemetry route and a vendor SDK; both change the declarations.
- **The apps name their build, and nothing else, in the `X-Client` header**: platform, version, build number, release or debug. It is the same for everyone who
  has that build, so it identifies no person and no phone. It goes to the app's backend only.
- **Purchase events may be logged, for observability only.** The lines carry no person, token or transaction id and are kept for one week; metrics and alarms
  are made from them. What a person is entitled to still comes only from the current state at the store
  ([2026-12-23](2026-12-23-premium-is-granted-from-the-app-store-s-current-state-and-only.md)): no code may read these lines to grant or take away Premium.
- **"Uploads of new books" counts own books sent to the cloud and catalog books added to a library.** Books imported on the device without the cloud are not
  counted: the backend does not see them, and a counter in the app would be telemetry.
