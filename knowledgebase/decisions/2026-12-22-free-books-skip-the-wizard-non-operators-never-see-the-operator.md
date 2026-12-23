---
title: "Free books skip the wizard; non-operators never see the operator catalog; covers are generated"
date: 2026-12-22
status: accepted
---

# Free books skip the wizard; non-operators never see the operator catalog; covers are generated

The import wizard (cover, title, language, files, word counts) exists for the learner's own files. A free book from
the built-in library is already prepared, so it goes into the library in one tap through `CatalogImporter.commit`,
as Catalog does, and opens the reader; the wizard is not shown. Catalog calls the operator catalog only while an
`operator` group member is signed in (`AccountModel.hasOperatorAccess`); guests and ordinary accounts get the free
shelf and a way to add their own book, with no operator wording. Bundled covers are original illustrations drawn by
a script, not photographs: the app ships no third-party images and needs no image licences; the historical
filenames (`cover-yellow`, …) stay as stored identifiers. Alignment review flags are not shown to the learner as
a book status; the sync report button is the learner's path.

Practice is one action. The Dictionary's main button is "Repeat N phrases"; the standalone listening exercise is
hidden from the interface until it has a place in the learning loop (its view stays in the code). A card first
asks the learner to recall the original from the translation and check, then to judge the answer: the text sizes
follow the length of the phrase rather than a fixed large title, because saved selections are often sentences.
