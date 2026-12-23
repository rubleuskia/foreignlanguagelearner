---
title: "Automatic sentence translation storage and lifecycle"
date: 2026-11-14
status: accepted
---

# Automatic sentence translation storage and lifecycle

Implement the agreed book-page specification below in both local readers. Keep
the per-book opt-in only in process memory, independent of the existing saved
layout/highlighting preferences. Move those controls into a 44-point minimum top
strip, keeping resource/synchronization actions in the overflow menu. YouTube
retains its existing reader controls and does not start automatic translation.

Use language-aware sentence tokenization over original text and snapshot new forms
before enqueuing any sentence on page entry. Run one serial reader worker through
the existing provider route with an empty word-explanation list. Sentence
detection reflows timed cue breaks without changing original UTF-16
offsets or submitted text, so one sentence can span cues and pages. Phrase-only
requests accept the existing 1400-unit context bound and 2800-unit translations;
ordinary contextual analysis keeps 256/512-unit bounds. Never truncate a sentence.
The shared backend contract must be released before its extended bounds work
through the cloud; admission/time/output-token policies remain server-controlled.

Use separate SwiftData cache and anchor models. Cache keys hash the canonical
language pair and case-folded submitted string without changing punctuation or
whitespace. Anchors include local book identity, text scope, whole-document digest
and UTF-16 range, so replacement text cannot inherit stale offsets. Save cache,
anchor and studied vocabulary in one main-context transaction, then publish the
knowledge revision. Keep a visit-specific set of highlighted forms until leaving.
The cache/anchors are local persistent data and are not added to portable backups.

Reject blocked manual swipes before the pager moves, and apply the same check to
buttons/cross-page selection. Do not block audio following: queued jobs retain
their own document identity. Turning off cancels the queue and changes its
generation; late results cannot write. Retain committed translations independently
of the dictionary and toggle. Shared TextKit drawing/hit testing also supports
saved dotted underlines in vertical layout, where new automatic work is disabled.
Long press remains selection; a normal tap opens a ready preview and an explicit
save inserts the whole sentence without another request. No live deployment or
provider request is required to verify the local lifecycle.
