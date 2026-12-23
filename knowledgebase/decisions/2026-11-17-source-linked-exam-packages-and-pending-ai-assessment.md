---
title: "Source-linked exam packages and pending AI assessment"
date: 2026-11-17
status: accepted
---

# Source-linked exam packages and pending AI assessment

Use versioned JSON import packages compiled from reviewed per-exam profiles and immutable
official PDF/audio originals. Keep source URLs, SHA-256, physical PDF pages, full module/task
structure, worked examples, alternative sets and partial-credit rubrics. Reusable extraction
does not imply automatic semantic conversion of arbitrary PDFs. Validate identities, references,
score totals and source hashes before emitting an import. Preserve missing original modules
explicitly instead of fabricating content. Keep existing content revisions for old attempts.

Evaluate objective answers deterministically from official keys. Listening V uses numeric token
membership, deduplication, original slot limits and proportional points per correct token;
it needs no AI. Grammar V/VI's free formulations and partial-credit evaluation are AI stubs
with strict source-bound score/rationale contracts: pending awards and nonfinal totals
are null; separately report known objective points. Do not invent rubric interpretation,
writing subtask weights, correctness explanations or final pass/fail. The local simulation
contains keys for review and is not a production student delivery boundary.

Locate actual audio occurrences before forced alignment because printed transcripts omit
repetitions/instructions. Bind cached ASR, reference text and derived timings to original hashes.
Store occurrences relative to the full original MP3, preserve machine-review flags and distinguish
word-timing validity from acoustic correctness. Original full playback remains available.

Present only listening, reading and grammar in the initial interface; retain writing in JSON.
Use PDF-like tables and inline fields/visible word choices driven by presentation metadata.
Keep original A–H answer identities when displaying reading IV with user-requested codes 1–8.
Choose training or exam before starting. Training permits bounded task playback controls;
exam plays the complete original recording once without manual pause or seek, resuming the
same attempt from its persisted cursor after interruption. The implementation plan requires
local-first answer/result persistence and backend synchronization between devices; those
native/backend features are planned, not implemented by the local prototype.
The native entry point is a separate Exams tab. Reading/grammar exam-mode timers automatically
submit on expiry. Resume after forced audio interruption and cross-device synchronization are
accepted requirements; they are not reopened by the remaining implementation-plan choices.
