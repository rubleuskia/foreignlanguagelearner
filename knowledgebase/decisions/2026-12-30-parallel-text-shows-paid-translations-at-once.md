---
title: "Parallel text on iOS shows a translation at once: \"Audio first\" is off by default, answers to questions are kept"
date: 2026-12-30
status: accepted
---

# Parallel text on iOS shows a translation at once: "Audio first" is off by default, answers to questions are kept

"Audio first" hides a translation until the narrator has reached its sentence. While it was on by default, whoever
read with their eyes, with the audio stopped or ahead of it, saw "…" under every sentence. Each page had been
translated and its requests charged, and nothing said why the text was missing. On the free tier a part of the
100 requests went into translations nobody saw. So the option is off by default, and a listener turns it on in "Aa".

Alternatives: hiding only while the audio plays (a pause reveals the whole page, and the rule is harder to explain),
and keeping it on with a hint (a reader still has to act to see what was paid for).

For the same reason the answer to a question about a sentence is kept on the device (`SentenceAnswer`). This replaces
"the clients keep answers only for the app run" of
[2026-12-23](2026-12-23-parallel-text-the-mode-is-remembered-per-book-the-options.md) on iOS; the rest of that decision stands.

Android still has "Audio first" on by default and keeps answers for the app run.
