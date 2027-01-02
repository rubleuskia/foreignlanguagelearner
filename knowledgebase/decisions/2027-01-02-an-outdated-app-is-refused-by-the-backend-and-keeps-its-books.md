---
title: "An outdated app is refused by the backend and keeps the books on the device"
date: 2027-01-02
status: accepted
---

# An outdated app is refused by the backend and keeps the books on the device

A published build cannot be taken back, and the check cannot be added to a build already installed, so it is in the first public build of both apps.

- **The backend decides, by the `X-Client` header, and answers `426 UPDATE_REQUIRED`.** The plan proposed a field in `GET /v1/me` that the app compares itself.
  Then a guest needs a second place for it, every screen has to ask first, and a broken build has to be trusted to obey. A refusal covers every route at once.
- **It blocks, it does not remind** (the owner's choice): the catalog, translations and Premium are closed. Books already on the device open as before; the message never
  covers the reader. Rejected: a dialog over the whole app, which would take away what works without the network.
- **Three things are always served:** reporting a purchase already paid for, deleting the account and feedback. Refusing them would cost the person money or a right.
- **No header, an unreadable one and debug builds are served.** Stores and `live-test` send none, and a development build has no store version. The check retires
  builds, it does not protect anything: whoever forges the header gains nothing that the account does not already allow.
- **No minimum is set by default.** See [how to raise it](../../docs/OPERATOR_CLOUD.md#app-version).
