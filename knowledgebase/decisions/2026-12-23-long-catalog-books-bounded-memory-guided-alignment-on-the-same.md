---
title: "Long catalog books: bounded-memory guided alignment on the same worker, tracks joined into ≤100 chapters"
date: 2026-12-23
status: accepted
---

# Long catalog books: bounded-memory guided alignment on the same worker, tracks joined into ≤100 chapters

The operator wants a ready alignment for every Wolne Lektury book, and 160 of 1,565 (up to 50.7 h,
1.47 GB of 64 kbit/s MP3) exceeded the 100 MB input and 100-chapter limits. Choices:

- **Bounded memory instead of a bigger task.** Guided alignment used to decode the whole book into memory
  (and Whisper's transcription of the whole book on top of it), so memory grew with duration and 50 h could
  not fit 8 GiB. Raising memory (16–30 GiB Fargate profiles, or a second task definition for long books)
  would cost more for every hour of every job and still have a ceiling. Instead the aligner decodes once to a
  raw PCM file on the task's disk and reads windows (20 min for transcription, ≤3 min passages for
  alignment); disk, not memory, now grows with the book (≈21 GB of 40 GiB for 50 h). One task profile stays.
- **Alignment stays whole-book, not per chapter.** Aligning each source track separately would need the
  text split per track in advance, which the catalog does not provide; the guided transcription already
  locates the passages, so windowing it keeps the existing matching and quality behaviour.
- **Patience-anchored matching above 20,000 words.** The single `difflib` match over a 50 h book is
  quadratic (unfinished after 17 minutes on a laptop for 460,000 words, and Fargate is slower). Splitting at words unique in both
  sequences and matching exactly in between is linear in practice and finds ≥98 % of the exact matches in
  tests; short books keep the exact matcher, so their results do not change.
- **Separate catalog input bound.** Catalog media are fetched by the worker from provider-pinned URLs, so the
  100 MB limit, which protects client uploads and the signed upload, does not apply to them; 2 GB covers the
  longest book with room and keeps the job inside the task's disk. Uploads keep 100 MB.
- **Join tracks rather than raise the importer limit.** The 100-chapter limit lives in the iOS and Android
  importers; raising it needs app releases and UI checks for very long chapter lists. Joining neighbouring
  tracks into equal runs (never splitting or dropping one) affects only four books and needs no app change.
  This replaces the 2026-11-16 rule to return `TRACK_LIMIT_EXCEEDED` above 100 chapters for catalog imports;
  the worker still rejects more than 500 tracks.
