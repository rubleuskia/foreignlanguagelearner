---
title: "Every account can align its own books; adding a book is audio plus text"
date: 2026-12-23
status: accepted
---

# Every account can align its own books; adding a book is audio plus text

Decided by the owner: ordinary accounts align their own files, 3 for free and more with the subscription. The owner proposed 10
books a month but asked to keep a number the plan already had, and it had one: 20 audio hours a month. Hours also follow the
compute cost, while one book can last 20 minutes or 50 hours.

- The 3 free alignments are the 3 lifetime own-book places, not a second counter: an aligned book is an own book.
- A failed alignment gives the place back. A book the learner deletes does not.
- Added by the implementer as cost guards: one alignment at a time and 10 new requests a day per person.
- The hours limit is checked before the start and the length is known after it, so the last book may pass the limit.
  Measuring audio on the device was rejected as a limit, because the client could report anything.
- Decided by the owner: the interface is about choosing audio and text. Uploading archives for new books is dropped, and
  several audio files are selected directly. ZIP stays as the internal format of uploads and prepared books, and for adding
  synchronization or word timings to a book already in the library.
