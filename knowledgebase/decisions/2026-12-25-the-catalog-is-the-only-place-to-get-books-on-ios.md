---
title: "The catalog is the only place to get books on iOS"
date: 2026-12-25
status: accepted
---

# The catalog is the only place to get books on iOS

The Built-in library screen is removed from the iOS app. It listed the same prepared books as the free shelf of the Catalog tab,
so a learner met two lists of downloadable books with different names and buttons. The button of the empty library opens
the Catalog tab, where the book of the guided tour comes first with the mark "Start here" until it is in the library.
`BuiltinLibraryService` stays: the catalog reads and downloads the prepared books through it.

- Own books are added in the library only; the catalog has no button for them.
- After a download the page of the book offers "Open book" instead of opening the reader by itself, as for every catalog book:
  a download can end while the learner is somewhere else.

This changes two points of [Free books skip the wizard](2026-12-22-free-books-skip-the-wizard-non-operators-never-see-the-operator.md) for iOS:
the free shelf no longer has a way to add an own book, and a downloaded free book does not open the reader. The rest of it stands.
