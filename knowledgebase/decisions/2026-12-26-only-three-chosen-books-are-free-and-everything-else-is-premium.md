---
title: "Only three chosen books are free; the rest of the catalog and own books need Premium"
date: 2026-12-26
status: superseded
superseded_by: 2027-01-02-three-books-of-ones-choice-from-the-whole-catalog.md
supersedes: 2026-12-23-free-tier-3-catalog-and-3-own-books-for-life-counted.md, 2026-12-25-a-guest-sees-the-whole-catalog-and-pays-nothing-before-the-free-books-are-used.md
---

# Only three chosen books are free; the rest of the catalog and own books need Premium

Decided by the product owner on 2026-12-26, walking through the app. An account could take any three catalog books and add three own books for
free. The page of a catalog book then said "Sign in and read for free", which hid that the catalog is what Premium sells.

- **Free are the three books the server names,** the same for everyone and without an account
  ([which and why](2026-12-25-a-guest-gets-three-free-books-whose-rights-are-clear-everywhere.md)). They can be added at once.
- **Any other catalog book needs Premium.** The server refuses the import and the download with `403 PREMIUM_REQUIRED`. No free places are
  counted any more, for the catalog or for own books, and "Keep this book for free" is gone.
- **Own books need Premium,** imported or synchronized. The Premium page opens at once, in place of the import: choosing files first and being
  refused after is worse. After a purchase the import that was asked for opens by itself.
- **New files for a book already in the library need Premium too.** Otherwise a free book could be filled with the learner's own text and audio.
  This was the implementer's choice, to be confirmed by the owner.
- **A guest still sees the whole catalog,** now with a mark on every cover: "Free" or "Premium". A person with Premium sees no marks.
- **What stays free:** the three books, YouTube, restoring a backup, 100 model requests for life.

Consequences:

- Catalog books added earlier on a free place close for an account without Premium, like
  [those added with Premium](2026-12-25-catalog-books-added-with-premium-close-when-premium-ends.md). The app is not published, so only test
  accounts are affected. Own books added earlier stay open, and so do own books after Premium ends.
- Own books never reach the server, so only the app enforces this rule. Without a connection the last known Premium is enough; an account
  whose Premium was never confirmed on this device must connect once.

Considered and not done: setting the limits to 0 and keeping the counting. The conditional write admits the first book at any limit, and the
code would describe a rule that no longer exists.
