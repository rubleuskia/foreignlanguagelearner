---
title: "Own files are aligned only with Premium, and downloads have a daily budget"
date: 2026-12-25
status: accepted
---

# Own files are aligned only with Premium, and downloads have a daily budget

The prices $5.99 a month and $39.99 a year were checked against measured costs on 2026-12-25
([PREMIUM_ECONOMICS_2026-12.md](../../docs/PREMIUM_ECONOMICS_2026-12.md)). Two findings led the product owner to change the limits the same day.

**Aligning own audio and text needs Premium.** It was free within the three own-book places. Three books of 100 MB cost $0.98 to $1.86 of
compute for a person who never pays, 50 to 100 times everything else a free account uses in its life ($0.018). A free account still adds
three own books it has prepared itself, and three catalog books. The backend refuses before any upload (`403 PREMIUM_REQUIRED` at
`POST /v1/book-alignments`) and again at start; the apps stop the learner before files are chosen.

**The 100 MB limit on the upload is gone; the 20 hours a month are strict instead.** What a person may align is bounded by hours of audio, not
by bytes: 20 hours of MP3 are 0.6 to 1.2 GB. The only size bound left is the worker's own, 2,000,000,000 bytes, the same as for catalog media.
Before, hours were counted after the work, and the last book of a month could pass the 20 hours; 100 MB kept that within about 7 hours. Without
it the overshoot would be tens of hours at $0.084 each. So the job now carries the audio seconds left when it was queued
(`audio_seconds_limit`), and the worker fails a longer book with `ALIGNMENT_HOURS_LIMIT` as soon as it has decoded the audio, before the long
stage. The length cannot be known earlier: the server never sees the audio before the worker does. Such a failure uses no hours and costs
about $0.05; `alignmentDailyLimit` bounds how often it can happen.

**Downloads have a daily budget of bytes for each person.** Data transfer out of S3 costs $0.09 per GB and nothing limited it: the whole
catalog is 58.5 GB. `GET /v1/book-alignments/{id}/result`, for own results and catalog books, now counts the size of what it signs and answers
`429 DOWNLOAD_LIMIT_REACHED` once the UTC day has reached `downloadDailyGigabytes` (default 5). Premium is counted too: the bytes cost the
same. A download is admitted while the day is under the budget, so one book of any size always passes. A count of downloads would not do:
catalog books range from 2 MB to 1.6 GB. The budget counts signed addresses, not transferred bytes; an address can be fetched again for its
15 minutes, and the three free books of a guest are not counted. Both are accepted: the budget is there to stop a script from taking the
catalog, not to make every abuse unprofitable.

**Premium gives 5000 model requests a month instead of 1000.** A request costs $0.000075, so the larger quota adds at most $0.30 a month for
a subscriber, less than four hours of alignment. `premiumDailyLimit` rose from 5000 to 25,000 with it, so that the shared ceiling still
serves 150 subscribers who use their quota evenly.

Considered and not done:

- A smaller free allowance of alignment (one book, or one hour). Any free compute keeps the largest cost with the people who do not pay, and
  the catalog already lets a free account try synchronized books.
- Keeping a size limit for Premium. It would refuse ordinary audiobooks (160 catalog books are over 100 MB) while the hours already bound
  the cost.
- Uploading large files in parts with resume. The apps still send one signed PUT; a failed upload of 2 GB starts again. This is
  [deferred](../../docs/FUTURE_IMPROVEMENTS.md).

This changes who may align and how hours are counted in
[the decision that every account can align its own books](2026-12-23-every-account-can-align-its-own-books-adding-a-book-is-audio.md), and the
1000 requests in [the decision about Premium](2026-12-23-premium-is-granted-from-the-app-store-s-current-state-and-only.md). The rest of both
stands, and so do [the three catalog and three own books of a free account](2026-12-23-free-tier-3-catalog-and-3-own-books-for-life-counted.md).
