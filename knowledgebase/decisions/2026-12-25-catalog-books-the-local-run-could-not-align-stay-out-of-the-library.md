---
title: "Catalog books the local run could not align stay out of the library for now"
date: 2026-12-25
status: accepted
---

# Catalog books the local run could not align stay out of the library for now

Decided by the owner on 2026-12-25, after the bulk local run of the Wolne Lektury catalog finished
(see "Bulk catalog alignment runs locally"). 20 books failed on the code of `3329dc6`, after the
second pass that fixed repeated tracks, track order and Whisper's repetition loops. They are left out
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
| `INVALID_TIMINGS` | Z nastrojów wiosennych (`wl-slowka-zbior-z-nastrojow-wiosennych-4d968899`) | 1:25 | The worker's cue check (`AlignmentWorker.ValidateCues`) rejected the aligner's cues: none at all, a cue that starts before the previous one ends, or one without length. Not investigated |
| `INVALID_TIMINGS` | Długi język (`wl-dlugi-jezyk-3b335f2a`) | 8:02 | As above |
| `INVALID_TIMINGS` | Złoty żuk (`wl-poe-zloty-zuk-zloty-zuk-18f4bd8a`) | 1:50:25 | As above |
| `INVALID_TIMINGS` | Dziady, część III (`wl-dziady-dziady-poema-dziady-czesc-iii-43bb0dec`) | 3:30:44 | As above |
| `INVALID_TIMINGS` | Dzieje Tristana i Izoldy (`wl-dzieje-tristana-i-izoldy-d95672bb`) | 5:42:03 | As above |
| `INVALID_TIMINGS` | Nad Niemnem, tom pierwszy (`wl-nad-niemnem-tom-pierwszy-d3d1629d`) | 6:35:15 | As above |
| `TaskCanceledException` | Sny i kamienie (`wl-tulli-sny-i-kamienie-539c31c9`) | 3:08:55 | Fails 15–30 seconds after the start on every attempt, before alignment. Probably a download timeout; not investigated |
| `TaskCanceledException` | Maria. Powieść ukraińska (`wl-maria-powiesc-ukrainska-9afb58b2`) | 3:09:34 | As above |
| `SOURCE_CHANGED` | Kobziarz (`wl-szewczenko-kobziarz-d5392665`) | 1:37 | The generated EPUB got a new source version on every request. Fixed on 2026-12-25; needs a refreshed catalog and a new run |
| `SOURCE_CHANGED` | Wybór poezji, Safona (`wl-safona-wybor-poezji-38b03bd2`) | 16:27 | As above |

Alternatives that were rejected:

- Aligning these books on the cloud worker. It runs the same pipeline and would fail the same way, at Fargate cost.
- Publishing the failed books without an alignment. Catalog books are offered only with a prepared alignment.

How each group can come back is in `docs/FUTURE_IMPROVEMENTS.md`, under "Wolne Lektury catalog — books the local run
could not align".
