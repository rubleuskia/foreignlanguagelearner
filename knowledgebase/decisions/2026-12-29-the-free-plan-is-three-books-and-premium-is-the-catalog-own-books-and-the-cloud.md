---
title: "The free plan is three books; Premium is the catalog, own books and the cloud"
date: 2026-12-29
status: accepted
supersedes: 2026-12-23-free-tier-3-catalog-and-3-own-books-for-life-counted.md
---

# The free plan is three books; Premium is the catalog, own books and the cloud

The owner approved the final rules of Premium on 2026-12-29, after a review of the documents, the code and the costs
([economics](../../docs/PREMIUM_ECONOMICS_2026-12.md)). The table of both plans is in [purchases](../../docs/PURCHASES.md#what-premium-changes).

**Free.** Everyone, a guest too, reads the three books chosen on the server (`freeLibraryBooks`). Reading, the dictionary, practice and
translation on the device have no limit; an account has 100 model requests for life and 30 sentence questions a day. The rest of the
catalog is visible with a Premium mark, and adding a catalog book or an own book opens the Premium page.

**Premium.** The whole catalog, own books without a limit on their number, 20 audio hours of synchronizing a UTC month (10 books a
day, one at a time), 5000 requests a UTC month, 5 GB of downloads a day. Catalog books close when Premium ends; own books stay open.
One model for everyone, no trial, no introductory offer, no Family Sharing. Prices: $5.99 a month and $39.99 a year, in Poland zł 29,99
and zł 199,99, elsewhere the stores' conversion; they assume the 15% commission of the Small Business Program.

What this replaces and why:

- **Three free places for any catalog book and three for own books are gone**
  ([the earlier decision](2026-12-23-free-tier-3-catalog-and-3-own-books-for-life-counted.md)). A lifetime count needed a list of book ids
  per person on the server, a request before every own import and texts about places left in both apps, and it let a learner take the
  three books they wanted most and never need Premium. Three fixed books show the reader as well and leave the catalog as the thing that
  is sold. The backend keeps no record of who has which book.
- **The paywall comes at the first book that is not free**, not after three. This changes the second point of
  [the decision on the guest's catalog](2026-12-25-a-guest-sees-the-whole-catalog-and-pays-nothing-before-the-free-books-are-used.md); the
  rest of it stands: a guest sees the whole catalog, and offers to buy are shown only while the server sells Premium.
- **A page of parallel text is one request and costs a unit for every three sentences.** Sent sentence by sentence, a reader with
  parallel text on used the 100 free requests in ten pages and a subscriber the month in a few evenings, while the backend paid for a
  Lambda run per sentence. A page in one call is about half the cost per page; a unit per three sentences keeps the price of a page in
  proportion to its output and leaves a word, a phrase and a question at one unit.
- **Each person has a daily number of requests that is never given back** (600 with Premium, 150 without). Units of a failed request
  are returned, so without it requests that keep failing would call the model without end. The numbers are the implementer's: four to
  five times what a reader who uses the whole month evenly needs in a day.
- **Limits are settings that reach the apps from the server** (`library.limits` in `GET /v1/me`, Cloud Control), so the offer can be
  corrected after the first measurements without a release.
- **An alarm at 80% of the daily limit of all users together**, because at 100% every user of that plan is refused until the next day.

Rejected on the same day: Fargate Spot for the book worker (the Spot quota of the project is 12 vCPU against 32 on demand, and ECS does not
fall back, so books would wait) and CloudFront for downloads (signed URLs need a key group and a second way of signing for a saving that
starts above the free 100 GB a month).

The storage limit that follows from keeping files for good is [its own decision](2026-12-29-own-books-in-the-cloud-are-limited-to-10-gb-a-person.md).
