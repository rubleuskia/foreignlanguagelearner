---
title: "Vocabulary accumulated from reading"
date: 2026-10-18
status: accepted
---

# Vocabulary accumulated from reading

Performance revision (2026-10-19): [persistent vocabulary index and library badges](../../docs/READING_VOCABULARY_INDEX_ARCHITECTURE.md). Unique book-word memberships and an inverted SQLite index update cached counts from newly studied forms. SwiftData remains authoritative. Startup/restore snapshot reconciliation repairs missed projection writes; ordinary updates deliver idempotent deltas. This replaces the proposed outbox with snapshot recovery. New knowledge is stored in bounded append-only batches in the same main-context transaction as completion flags, avoiding thousands of managed inserts without introducing a competing playback writer. Backup v3 remains a union of canonical forms and earliest dates; legacy individual records remain readable. This supersedes the per-word completion storage and full vocabulary reload described below.

Library badges count the full completion corpus (TXT plus subtitles): unread books show new unique forms, explicitly completed books show total unique forms. Reader decoration is limited to the viewport using compact cached positions; text itself remains in a single UITextView. The implementation deliberately retains the existing atomic writer rather than moving all library and dictionary writes to a new actor. Startup knowledge loading uses a background read-only context; large backup work and full-document text layout still require physical-device profiling.

[Reading vocabulary architecture](../../docs/READING_VOCABULARY_ARCHITECTURE.md) records the complete behavior and implementation sequence (2026-10-18). Distinct surface forms from confirmed read texts are stored by canonical source language. Completion requires confirmation, cannot be undone, and never creates or changes dictionary cards. Whole-book completion is explicit because tracks cannot establish coverage of the full untimed TXT; it includes full text and all available track subtitle text. Tracks without subtitles may be marked read without contributing words.

A versioned Unicode tokenizer supplies all completion, import statistics and reader ranges. Knowledge is durable SwiftData data independent of library lifetime. Older completion flags migrate idempotently; failures leave migration retryable. The application's main ModelContext is the sole writer for both playback and completion, with unrelated changes flushed before a short synchronous atomic save. This avoids stale cross-context arrays overwriting completed track/part flags. Failed completion explicitly restores observed flags in addition to rolling back inserted words.

Reader new-word foreground color and optional accessibility underline are independent of the active cue background; color-only changes preserve native selection and following. Tokenization is asynchronous, cached for the active text, and not repeated on playback ticks. Language is locked after the first completion to preserve the namespace used for accumulated knowledge.

Portable JSON v3 carries reading vocabulary together with dictionary details, without library files or completion flags. Restore and merge form a union and retain the earliest first-studied date; translations-only and v1/v2 files leave reading vocabulary untouched. Both domains share one save/rollback, and vocabulary changes invalidate stale import confirmations. V3 is limited to 64 MiB / 500,000 reading forms with 32 MiB of language/form bytes; v1/v2 retain their 20 MiB limit. No partial export or silent truncation is allowed.
