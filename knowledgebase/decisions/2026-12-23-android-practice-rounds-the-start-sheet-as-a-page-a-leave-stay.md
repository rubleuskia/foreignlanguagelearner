---
title: "Android practice rounds: the start sheet as a page, a Leave/Stay dialog on Back, the answer in one Room transaction"
date: 2026-12-23
status: accepted
---

# Android practice rounds: the start sheet as a page, a Leave/Stay dialog on Back, the answer in one Room transaction

The Android round keeps the iOS flow (start sheet → preview of new phrases → recall cards → summary) inside one
`Route.Practice` destination, with the start sheet as the first state of the page rather than a bottom sheet: a
modal sheet over the dictionary would have to survive the navigation to the settings page and back, and the page is
what the system Back button already understands. iOS closes a round without asking because every answer is saved
first; Android saves the same way but still asks ("Leave the round?") on the system Back, because on a phone the
gesture is easy to trigger by accident mid-card and the dialog costs one tap. The answer writes the entry level and
the activity event in one `withTransaction` through the blocking `ActivityEventStore` of the history repository, so
a crash between the two cannot leave a level without its event; `LevelChangeSink` stays a no-op for the dictionary,
whose level changes are not practice answers. `ListeningChoicesGateway` takes a `ListeningRequest` defined in `data`
instead of the `ListeningInput` of the `network` module, because `data` does not depend on `network`; the app binds
the gateway, and wiring it to `AccountTranslationClient.listeningChoices` is a one-line conversion in `app/di`.
