---
title: "Catalog books added with Premium stay when it ends, and Premium adds at most 15 a month"
date: 2027-01-02
status: accepted
supersedes: 2026-12-25-catalog-books-added-with-premium-close-when-premium-ends.md
---

# Catalog books added with Premium stay when it ends, and Premium adds at most 15 a month

Decided by the product owner on 2027-01-02. Since 2026-12-25 catalog books added with Premium closed when it ended, because one month was enough to take the
whole catalog and keep it. The monthly limit removes that reason: a month of Premium gives 15 new books of 10 minutes or longer, and all 435 would
take 29 months.

- **Every added book stays** and can be downloaded again, whatever it was added on. The lock, the 7 days of grace without a connection and
  the guard against a clock set back are no longer needed and are to be removed from the apps.
- **The month is a UTC calendar month.** What is not used is not carried over. Short works, books added before and books taken on a free place
  do not count. The 16th answers `403 CATALOG_MONTH_LIMIT` with the start of the next month in `GET /v1/me`.
- **Books of Premium count against the three free places.** Otherwise a subscriber would leave with them and three more. Who added one has
  two places left, who added three or more has none.
- **A download needs the book to have been added, with Premium too.** The plan let Premium download any prepared book. The ids of the shared jobs follow
  from the public catalog, so a script could then have gone around the monthly limit. This is the implementer's choice; the apps always
  import before they download.

The daily limit of 5 GB stays and now bounds only the traffic. Own books stay open after Premium, as before.
