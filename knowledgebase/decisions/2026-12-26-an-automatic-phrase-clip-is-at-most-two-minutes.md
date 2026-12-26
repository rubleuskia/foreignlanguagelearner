---
title: "An automatic phrase clip is at most two minutes"
date: 2026-12-26
status: accepted
---

# An automatic phrase clip is at most two minutes

Chosen while fixing PREM-FEAT-04 of [the Premium QA](../../docs/qa-2026-12-26-premium/ios-features.md). It completes
[manual boundaries stay within ten seconds of the automatic clip](2026-12-26-manual-phrase-audio-boundaries-stay-within-ten-seconds-of-the-automatic-clip.md):
the automatic clip itself comes from numbers stored with the phrase, and a dictionary file edited by hand could say that a word is the
whole chapter of a closed book.

- **The rule.** What plays without a correction is cut to 120 seconds from its start, before the half second of padding. It is far longer
  than a sentence, and a manual correction still reaches ten seconds further on each side.
- **Where it holds.** In the resolver of both apps, for every source, like the rule it completes. The stored numbers are not rewritten.
- **What it costs.** A passage of more than two minutes saved as one phrase plays its first two minutes.

Considered and not done: checking the stored numbers against the text of the book on import. A phrase may arrive before its book, and a
book without subtitles has nothing to check against. Someone who writes many entries by hand can still hear a chapter in pieces; the
files of a closed book are not encrypted either, so the lock is not meant to stop that.

Code: `App/Services/PhraseAudioSourceResolver.swift`, Android `core/audio/PhraseAudioSourceResolver.kt`, `core/audio/PhraseAudioTiming.kt`.
