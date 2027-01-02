---
title: "Catalog books added with Premium close when Premium ends, also offline"
date: 2026-12-25
status: superseded
superseded_by: 2027-01-02-catalog-books-added-with-premium-stay-when-it-ends.md
---

# Catalog books added with Premium close when Premium ends, also offline

Decided by the product owner on 2026-12-25. Until then a book stayed open on the device after Premium had ended: the backend checked Premium
only when a catalog book was added or downloaded, and the apps checked nothing when a book was opened. One month of Premium ($5.99), or the
7-day trial of the yearly plan, was enough to take the whole catalog and keep it.

- **What closes.** A catalog book that holds none of the person's free places. The three books that took a free place and the books free for
  everyone stay open for good.
- **Own books stay open,** including those added above the three free places and those synchronized with Premium hours: they are the
  learner's files, and the hours were paid for. Confirmed by the owner the same day, knowing that a subscriber keeps every own book
  and the three free places after cancelling; what leaks this way is bounded by the 20 hours a month.
- **What stays.** The files, the reading position, the words and phrases saved from the book, and practice with them. The book is shown with
  a lock and opens again after a renewal without a download. It can be deleted.
- **Offline.** The apps keep, per profile, what `GET /v1/me` last said: `premium`, `premium_expires_at` and `free_catalog_books`. Without a
  connection a book is open while Premium was active at the last answer and no more than 7 days have passed since its stored end. After that
  the app asks for a connection, because a renewal cannot be seen offline. The owner chose 7 days: a subscriber on a trip must not lose the
  books at the moment of a renewal, and the files are on the device anyway, so the grace costs nothing.
- **A refund or a cancellation seen online closes at once.** The grace applies only while the app cannot ask.
- **The clock.** The apps remember the latest time they have seen and do not accept an earlier one, so setting the clock back does not
  reopen books.
- **Free places left.** A person whose free places are not used up may keep a closed book with one of them ("Keep this book for free"),
  through the same `POST /v1/catalog/books/{id}/import` that adds a book.

Considered and not done:

- Deleting the files when Premium ends. A renewal would need every download again, 58.5 GB at worst, paid by us, and the learner would
  lose nothing more than with a lock.
- Checking on every opening online only. A book would not open on a plane, which is where audiobooks are used.
- Verifying Apple's signed transactions on the device instead of a grace period. It would cover iOS only, and Premium bought in the other
  store or granted by the operator is known only to the backend.
- Closing own books above the three free ones. They are files the learner brought; see above.

Known limits: the lock is enforced by the app. The files are in the app's private storage, not encrypted; a rooted or jailbroken device can
copy them. A learner who never lets the app connect keeps the books for 7 days past the paid period and no longer. Two things stretch
that for someone who stays offline on purpose: a clock set back before the app has seen the later time, and a subscription that was
refunded or put on hold in the middle of a paid period, which the device learns only from the backend (a yearly plan revoked early
stays open offline until its stored end plus 7 days). The phrases saved from a closed book keep their audio clips, so practice with
them still plays those fragments. A library backup holds no texts or audio and cannot move a book to another catalog id.

This replaces "When Premium ends, books on the device stay" in
[the decision about the free tier](2026-12-23-free-tier-3-catalog-and-3-own-books-for-life-counted.md); the rest of it stands.
