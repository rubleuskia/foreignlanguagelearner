---
title: "Without Premium an account chooses three books from the whole catalog, for good"
date: 2027-01-02
status: accepted
supersedes: 2026-12-26-only-three-chosen-books-are-free-and-everything-else-is-premium.md, 2026-12-25-a-guest-gets-three-free-books-whose-rights-are-clear-everywhere.md
---

# Without Premium an account chooses three books from the whole catalog, for good

Decided by the product owner on 2027-01-02. Until then three books named by the server were free for everyone, a guest included, and any other
catalog book needed Premium. Now nobody chooses for the learner: the whole catalog is open to look at, and an account takes any three of it.

- **Three places for life, per person.** A choice is final: deleting the book or the account does not return the place. A lower limit later takes
  no book away.
- **Works shorter than 10 minutes take no place.** They are 1113 of the 1548 prepared entries, and a fairy tale of four minutes is not worth a
  choice for life. Every volume counts by itself. A work whose length is unknown takes a place, so a gap in the metadata gives nothing away.
- **A guest sees everything and takes nothing.** A place belongs to an account, and without one it could not be counted. The anonymous routes
  that served the three books are removed.
- **Popular books.** Twenty books are offered first, from simple to difficult, because a catalog of 1548 is no help to someone who has one
  language and three choices. They are chosen by how well known they are: there are no reading statistics. The list is a setting of the
  server and not a field of the catalog, whose records are replaced every week. The owner approved it with *Rok 1984* in place of *Proces*.
- **The server records every addition** with its date and grounds (place, short work, Premium), in the same conditional write that takes the
  place, so the history and the count cannot differ and simultaneous requests cannot pass the limit.
- **The counting of offers is done by the server** (places taken, first and last, refusals, subscriptions started), without the person or the
  book. The apps have no analytics, and the privacy forms of the stores say so.

What stays from [the decision of 2026-12-26](2026-12-26-only-three-chosen-books-are-free-and-everything-else-is-premium.md), which this one replaces:
own books and new files for a book need Premium, and only the apps can enforce it.

What it changes in others:

- [Three free books with clear rights](2026-12-25-a-guest-gets-three-free-books-whose-rights-are-clear-everywhere.md) is replaced. Its rights table still
  holds for the three books.
- [The limits of both plans](2026-12-29-the-free-plan-is-three-books-and-premium-is-the-catalog-own-books-and-the-cloud.md): "three books chosen on the server" and
  "the whole catalog" with Premium no longer hold; the numbers of requests, hours and storage and the prices do.
- [The first-run book is Alicja](2026-12-25-the-first-run-book-is-alicja-w-krainie-czarow.md): *Alicja* takes a place like any other book, and the tour is to begin
  in whichever book is opened first.
- [The first launch offers sign-in and the guest](2026-12-25-the-first-launch-offers-sign-in-and-the-guest.md): the guest stays, but reading a catalog book now starts
  with the sign-in.

A choice of three was the rule before 2026-12-26 too. It was dropped because "Sign in and read for free" hid that the catalog is what Premium
sells; so the texts must name the number of books and say that more belongs to Premium.

Known risk: *Rok 1984* is protected in the USA until the end of 2044 (the original of 1949; the Polish translation is under Licencja Wolnej
Sztuki 1.3). The owner included it knowingly for the list; what to do in such countries is open in the
[production checklist](../../docs/PRODUCTION_CHECKLIST.md).

Considered and not done: a free chapter of every book (the page of a book already has an excerpt and the chapters), a remote flag and an A/B
test (the app is not published), a list per language and level (every prepared book is Polish and has no level).
