---
title: "Book pages and subtitle reflow"
date: 2026-10-30
status: accepted
---

# Book pages and subtitle reflow

Both readers paginate text to the available viewport using the same TextKit font, spacing and margins as the selectable page. Pages turn horizontally and wrap words within their width. Pagination runs off the main actor and is rebuilt for document, viewport or font changes; playback ticks do not rebuild pages. Only the visible page and its neighbors instantiate text views.

Timed subtitle CR/LF characters are replaced one-for-one with spaces for presentation, including cue separators. This preserves original UTF-16 offsets for vocabulary, selection context and audio lookup. Subtitle boundaries do not imply literary paragraphs; untimed text retains its source paragraph breaks. Each page translates its selection range back into the full chapter before dictionary/translation actions. Audio following moves to the active cue's page, while manual page turns suspend following. Resizing keeps the current source offset, and explicit Follow audio returns to the current cue.

The 2026-10-31 transition policy supersedes the original toolbar placement of Follow audio.
