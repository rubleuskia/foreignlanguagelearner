---
title: "Parallel text: the mode is remembered per book, the options per device; questions have a daily quota"
date: 2026-12-23
status: accepted
---

# Parallel text: the mode is remembered per book, the options per device; questions have a daily quota

The session-only "Auto translate" toggle is replaced by a parallel-text mode (`off`, `tap`, `under`,
`columns`) stored per book on both platforms (iOS `UserDefaults`, Android DataStore, key
`reader.parallel-text.<item UUID>`), because a reader who chose to see translations in a book wants them on
the next evening too, while another book (an easy one) stays bare. The three options — only sentences with
new words, audio first, translate ahead — are device-wide: they describe how the person reads, not a book.
This supersedes the 2026-12-23 note that iOS keeps auto-translation per session.

The `under` and `columns` modes change the pagination, not only the drawing: the whitespace after each
sentence end is displayed as a line break (same length, so every UTF-16 offset still maps to the document),
and the same `NSLayoutManagerDelegate` that reserves the translation space on a page reserves it while the
pages are measured. TextKit uses a delegate's paragraph spacing *instead of* the style's (verified with a unit
test), so the delegate adds the style's own spacing back. Android measures the same plan with its own
page measurer and draws one text block per sentence. Two columns need 600 pt/dp; narrower readers show
the same translations under the sentences without changing the saved mode.

"Translate ahead" never marks words learnt: a page the reader has not seen teaches nothing, so prefetch
jobs persist the translation and its anchor only, run after the visible page's jobs, never block a page
turn and never show an error. It also only runs on unmetered networks (the option says "Wi‑Fi only").

Questions about a sentence are a new request kind on the operator backend (`POST /v1/sentence-questions`,
kind `question`) rather than a variant of context analysis, because the prompt, the output (one free-text
answer) and the limits differ. They cost about one model request each, so besides the trial and the daily
model cap every person — operators included — gets a per-day quota (`QUESTION_DAILY_LIMIT`, CDK context
`questionDailyLimit`, default 30) counted in the same DynamoDB table (`askday:{day}:{trial key}`), refunded
when the request fails, and reported back in the envelope (`question_quota`) so the sheet can show "N of M
questions left today". Exceeding it is `429 QUESTION_LIMIT_REACHED`, a distinct client message. The clients
keep answers only for the app run (no persistent cache): a saved answer lives in the dictionary entry's note.
