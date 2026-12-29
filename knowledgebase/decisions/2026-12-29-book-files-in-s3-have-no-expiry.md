---
title: "Book files in S3 have no expiry"
date: 2026-12-29
status: accepted
---

# Book files in S3 have no expiry

The artifacts bucket of book alignment (`BookStorage` in `infra/dotnet/.../BookAlignmentParts.cs`) no longer deletes anything by
age. It holds the uploads and results of accounts (`books/{owner}/…`) and the staged sources of catalog books (`sources/…`).
Its lifecycle rule had expired every object after 30 days and every old version 30 days later; `GET /v1/book-alignments/{id}/result`
refused an own result older than 30 days with `RESULT_EXPIRED` even while the file was there. Both are gone. What stays:

- the parts of a multipart upload that was never completed are dropped after a day, which removes no finished file;
- deleting an account erases every version of its files and its job records, as before (`AccountDeletion`);
- `RESULT_EXPIRED` is still the answer when the file of a result does not exist.

The owner's decision of 2026-12-29: files must not disappear from S3, the files of users above all. A learner who synchronized a
book must be able to download it again on another device or after reinstalling, however long ago it was made, and the staged
sources of 389 catalog books would have started to expire on 2027-01-17. The 15 source files that had already expired (two books
staged on 2026-11-17) were restored from their old versions on 2026-12-29, and the rule was removed from the live bucket the same
day, ahead of the deployment, because the restored files were older than 30 days and would have been expired again that night.

The alternative was the rule as it was, or a shorter one for old versions, to keep the cost of storage bounded. It was rejected
because the loss is silent and cannot be undone after 60 days. The cost is now unbounded per subscriber ($0.023 per GB a month in
eu-north-1), so a storage limit per person follows as a separate change
([decision](2026-12-29-own-books-in-the-cloud-are-limited-to-10-gb-a-person.md)).

The library bucket (`fll-book-library-…`, the prepared catalog) and the exam package bucket never had an expiry. The temporary
bucket of the retired alignment pilot keeps its three days.
