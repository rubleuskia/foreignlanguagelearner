---
title: "Manual phrase audio boundaries stay within ten seconds of the automatic clip"
date: 2026-12-26
status: accepted
---

# Manual phrase audio boundaries stay within ten seconds of the automatic clip

The product owner asked on 2026-12-26 for a limit on stretching the clip; the size of the limit and where it is applied were chosen
while implementing it. The audio of a saved phrase still plays when its catalog book is closed after Premium
(the words a learner saved stay theirs), and the boundary editor let the clip be stretched over the whole track: a saved word was
enough to keep listening to a closed chapter.

- **The rule.** A manual boundary may be at most 10 seconds outside the automatic clip of the same phrase, on either side, and inside
  the track. The automatic clip is what plays without a correction: the aligned words or the saved cue, with its half second of padding.
- **Where it holds.** In the resolver of both apps (`PhraseAudioSourceResolver`, `PhraseAudioTiming.manualWindow`), so it also covers
  boundaries that arrive in a dictionary file or a library backup. A stored range that reaches further plays only its part inside the
  window; a range wholly outside it plays nothing, as an invalid range always has. The stored numbers are not rewritten.
- **The editor** shows exactly that window: the slider spans it and a numeric shift beyond it is refused. "Show whole track" and
  "Zoom to phrase" are gone, since there is nothing further to show.
- **Every source, not only catalog books.** The editor corrects an alignment that is a fraction of a second to a few seconds off, which
  ten seconds covers, and one rule needs no knowledge of where the book came from. Subtitles that are further off than that are not
  repaired phrase by phrase.

Considered and not done:

- **No audio for the phrases of a closed book.** The saved vocabulary is the learner's own work and stays usable; a clip of a phrase
  and twenty seconds around it is not the book.
- **A cap on the length of the clip only.** A short clip could still be moved anywhere on the track.
- **The limit in the editor only.** A dictionary file with wider boundaries would bypass it.

Code: `App/Services/PhraseAudioSourceResolver.swift`, `App/Views/PhraseAudioEditing.swift`, Android
`core/audio/PhraseAudioSourceResolver.kt`, `core/audio/PhraseAudioTiming.kt`, `data/dictionary/PhraseAudioBoundaryRules.kt`.
Related: [catalog books close when Premium ends](2026-12-25-catalog-books-added-with-premium-close-when-premium-ends.md).
