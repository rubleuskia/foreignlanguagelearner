---
title: "Catalog books the local run could not align stay out of the library for now"
date: 2026-12-25
status: accepted
---

# Catalog books the local run could not align stay out of the library for now

Decided by the owner on 2026-12-25, after the bulk local run of the Wolne Lektury catalog finished
(see "Bulk catalog alignment runs locally"). 10 books failed with `INSUFFICIENT_ANCHORS` on the code of
`3329dc6`, after the second pass that fixed repeated tracks, track order and Whisper's repetition loops. They are left out
of the library until their cause is fixed. They are not aligned in the cloud, and nobody is to fix
them one by one.

Nothing has to be switched off for that. Under "Catalog books arrive aligned" the catalog list omits
books without a published result for ordinary accounts, and the import route refuses them
(`409 BOOK_NOT_PREPARED`). A book comes back on its own once a later local run publishes it for the
deployed source version.

| Failure | Book (catalog id) | Audio | Why, as far as known |
| --- | --- | --- | --- |
| `INSUFFICIENT_ANCHORS` | Cicha noc (`wl-cicha-noc-74221721`) | 3:35 | Sung carol: Whisper hears no words in choir singing |
| `INSUFFICIENT_ANCHORS` | Gore gwiazda Jezusowi (`wl-gore-gwiazda-jezusowi-2b347fb0`) | 3:48 | Sung carol |
| `INSUFFICIENT_ANCHORS` | Gdy śliczna Panna... (`wl-gdy-sliczna-panna-f683d6f5`) | 4:01 | Sung carol |
| `INSUFFICIENT_ANCHORS` | same same (`wl-klicka-same-same-0b1ce9b5`) | 3:35 | Collection record: the text is a stub, the audio holds several child poems |
| `INSUFFICIENT_ANCHORS` | Pokrewne (`wl-milobedzka-pokrewne-d5557c37`) | 4:29 | Collection record, as above |
| `INSUFFICIENT_ANCHORS` | O niedźwiedziu królewiczu (`wl-chuda-o-niedzwiedziu-krolewiczu-916f0ce9`) | 7:39 | The recording reads a different edition of the text |
| `INSUFFICIENT_ANCHORS` | Gargantua i Pantagruel (`wl-gargantua-i-pantagruel-da219d1a`) | 6:03:39 | Failed after the track fixes as well. Probably text and audio do not match; not investigated |
| `INSUFFICIENT_ANCHORS` | Inwazja jaszczurów (`wl-capek-inwazja-jaszczurow-c6b00851`) | 8:51:17 | Failed after the track fixes as well. Not investigated |
| `INSUFFICIENT_ANCHORS` | Pamiętniki (`wl-pamietniki-4f0072ba`) | 14:35:33 | Not investigated |
| `INSUFFICIENT_ANCHORS` | Dawid Copperfield, tom drugi (`wl-dickens-dawid-copperfield-t2-d29795ad`) | 15:58:02 | Not investigated. Volume one aligned |

Corrected on 2026-12-25: the first version of this file listed 20 books. It added ten that failed with
`INVALID_TIMINGS`, `TaskCanceledException` or `SOURCE_CHANGED` on 2026-12-23. Those were aligned and published by
reruns on 2026-12-23 and 2026-12-24. The reruns wrote no `done` event to the run's `log.jsonl`, so the list made from that log was wrong. The
archive with its `published.json` is what shows a published book.

Alternatives that were rejected:

- Aligning these books on the cloud worker. It runs the same pipeline and would fail the same way, at Fargate cost.
- Publishing the failed books without an alignment. Catalog books are offered only with a prepared alignment.

How each group can come back is in `docs/FUTURE_IMPROVEMENTS.md`, under "Wolne Lektury catalog — books the local run
could not align".
