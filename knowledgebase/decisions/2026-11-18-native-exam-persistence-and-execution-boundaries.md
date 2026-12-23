---
title: "Native exam persistence and execution boundaries"
date: 2026-11-18
status: accepted
---

# Native exam persistence and execution boundaries

Use a dedicated Exams tab and keep exam packages/audio separate from book imports.
Persist local answers and their outbox atomically as account/provider-scoped files.
Synchronize immutable revision-pinned attempts with optimistic versions, idempotent change
IDs and explicit device takeover. Preserve local drafts on conflicts; never silently replace
an answer or advance a recording by choosing the largest cursor from multiple devices.

The first runnable backend uses explicitly configured durable SQLite plus immutable files.
Package staging is invisible until atomic publication. Active student projections whitelist
presentation fields and exclude keys/rubrics; objective grading loads server-owned content.
No implicit ephemeral Lambda storage is introduced. Production storage/file delivery and
deployment remain separate from this local implementation.

Exam deadlines are wall-clock deadlines that survive background/restart. Server expiry
retains already synchronized answers; late offline edits remain visible local conflicts,
rather than trusting unverifiable device timestamps or losing them silently.

Reuse translation provider settings, personal key store/HTTP transport and subscription
admission/recovery for assessment. Compile source-bound official task contracts on the server
after submission. Personal-key results have explicit client provenance; server execution
has separate provenance. Persist personal submission intent before external POST, retain
unknown outcomes, and recover subscription results without a duplicate inference.
The structured result is only integer score_units and rationale, with task bounds/25-unit
steps. Do not infer per-item scores from rationale. The authoring web preview remains a stub.
