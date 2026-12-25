---
title: "The first-run book is Alicja w Krainie Czarów"
date: 2026-12-25
status: accepted
supersedes: 2026-12-20-first-run-on-a-free-polish-book-a-whitelist-instead-of-public.md
---

# The first-run book is Alicja w Krainie Czarów

New learners start on *Alicja w Krainie Czarów* from the built-in library and get the guided tour on it, instead of *Mały Książę*. The free
licence of Wolne Lektury covers the Polish translation and the recording of *Mały Książę*, but not the French original of 1943, which is
still protected in some countries, the USA and France among them. The first book everyone sees must not depend on that.

Of the books already in the library the owner chose Alicja: Lewis Carroll died in 1898, the translation by Jarek Westermark is under
Licencja Wolnej Sztuki 1.3 and the recording under CC BY-SA 4.0 (checked in the text's metadata and in the MP3 tags of all 12 tracks). The alternative
*Człowiek z blizną* is a single short chapter, but its translator is not recorded, so the rights to the translation are unknown. The price of the
choice: the first chapter opens with a poem, and the wordplay is harder than the language of *Mały Książę*.

The rest of the earlier decision stays: the first-run path is Polish-only, the app ships without Exams, and anonymous access is limited to the
whitelist of book IDs in the operator stack's configuration (`freeLibraryBooks`), not a flag in `catalog.json`, so changing it needs a stack
deployment and no catalog republication. The rest of the library and every other operator route stay behind the JWT. Other learning languages
remain available.
