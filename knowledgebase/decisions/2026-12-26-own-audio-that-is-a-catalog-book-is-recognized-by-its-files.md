---
title: "Own audio that is a catalog book is recognized by its files"
date: 2026-12-26
status: accepted
---

# Own audio that is a catalog book is recognized by its files

Decided by the product owner on 2026-12-26. The catalog is Wolne Lektury's books, and their recordings and texts can be downloaded from
the provider's site. A subscriber could bring such a book as an own book, synchronize it with Premium hours and keep it for good, while
the same book taken from the catalog closes when Premium ends (decided on 2026-12-25).

- **What is compared.** The SHA-256 of each audio file as the learner chose it, against the SHA-256 of the provider's files of every
  prepared catalog book. The worker has always written those into `provenance.json` of a prepared book, so nothing is downloaded again.
- **The rule.** Own audio is a catalog book when more than half of its files belong to one prepared book. One added, missing or replaced
  track does not hide the book; a single shared recording does not turn a different collection into it. Among several books that qualify
  (a collection and one of its parts share files) it is the one with the most files in common, then the one closest in number of tracks.
- **Where.** The app asks `POST /v1/catalog/recognize` once the audio is chosen, before it packs and uploads anything, so the learner is
  told at once. The worker repeats the comparison on the files that arrived, before decoding; the app's request is a courtesy, not
  the control.
- **What happens.** Nothing is aligned and no hours are spent. The app says that the book is in the catalog and opens it there. Added from
  the catalog, it is a catalog book with everything that follows.
- **Only cloud synchronization is checked.** A book the learner prepared and imports without our synchronization is their own files and
  is not compared.

The measured cost of the check: SHA-256 of 2 GB takes about a second on a development Mac (CryptoKit, 1 MB chunks, file in the system
cache) and an estimated 2 to 20 seconds on phones, next to an upload of 13 to 53 minutes. It is one pass over files the app reads anyway.

Considered and not done:

- **A fingerprint of the text** (hashed word n-grams against every catalog text), which would also catch re-encoded audio. The threshold
  has to be measured on the catalog first, where editions and translations of one work must not match each other. Deferred.
- **The provider's marks in ID3 and EPUB metadata.** Trivially removed, and a re-download of a newer edition is caught by the next
  catalog refresh anyway.
- **Forbidding the upload.** The works are free to use; the learner loses nothing, since the catalog copy is the same book, already
  synchronized.

Known limits: a file that was re-encoded, cut or retagged has another hash and is not recognized; what gets through is bounded by the
20 hours a month. Only MP3 is compared, the format the catalog is prepared from; the provider's OGG files are not.
