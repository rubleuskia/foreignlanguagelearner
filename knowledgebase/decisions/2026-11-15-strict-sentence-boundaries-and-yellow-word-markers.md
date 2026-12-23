---
title: "Strict sentence boundaries and yellow-word markers"
date: 2026-11-15
status: accepted
---

# Strict sentence boundaries and yellow-word markers

Supersede linguistic sentence grouping for automatic book translation with explicit
sentence-ending punctuation. Keep punctuation clusters/closing quotes together,
preserve source UTF-16 ranges across cue/page breaks, and use only the one sentence
as both selected text and request context. A stored anchor is reusable only when
its range exactly matches a current strict sentence; do not erase the cache or
studied vocabulary to retire coarse legacy anchors.

Supersede whole-sentence dotted decoration with the intersection of successful
sentence ranges and currently highlighted new-word ranges. Draw dots using exact
glyph ranges, without extending through whitespace or to a line's edge. Markers
disappear together with yellow highlighting after a page visit; the persisted
translation and whole-sentence tap action remain available in both layouts.
