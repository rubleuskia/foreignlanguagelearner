---
title: "iOS: an answer belongs to the phrase it was asked about"
date: 2026-12-30
status: accepted
---

# iOS: an answer belongs to the phrase it was asked about

The owner asked about a word, pressed "Save answer", added the word and could not find the answer: it was in the note of an
entry for the whole sentence. Decided with the owner:

- **One button saves both.** "Add to Dictionary with answer" adds the selected phrase, or finds it in the dictionary, and
  keeps the question with its answer there. The sentence becomes an entry only when it was selected whole.
- **The button may spend one request on the translation** when neither the entry nor the device has it. The phrase and the
  answer are saved first and stay when the translation fails.
- **Questions are a field of the entry (`questions`), not records of their own and not a part of the note.** They live and
  die with the entry, and the dictionary file and the backup carry them without a new format version. The note stays the
  learner's own text.
- **The identity of a phrase ignores punctuation and spaces at its edges** (`DictionaryEntry.identity`), not the letter case.
- **The ⋮ menu of a book holds only what the owner uses:** the tutorial for a catalog book, the files for an own one. An
  existing book cannot get synchronization any more; the cloud synchronization makes a new book.

It replaces, on iOS, the sentence "a saved answer lives in the dictionary entry's note" of
[the parallel text decision](2026-12-23-parallel-text-the-mode-is-remembered-per-book-the-options.md). Android keeps the note and the
full menu until it is ported.
