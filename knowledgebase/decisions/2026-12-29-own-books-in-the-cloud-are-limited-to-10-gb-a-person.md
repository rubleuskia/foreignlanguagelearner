---
title: "Own books in the cloud are limited to 10 GB a person, and the person chooses what to delete"
date: 2026-12-29
status: accepted
---

# Own books in the cloud are limited to 10 GB a person, and the person chooses what to delete

Book files no longer expire ([decision](2026-12-29-book-files-in-s3-have-no-expiry.md)), so a subscriber who uses the 20 audio hours
every month would add 1.2 to 2.3 GB of uploads and results a month for as long as the subscription lasts. The owner asked for a limit of
5 or 10 GB in the plan and for the app to offer deleting an old book when a new one does not fit.

- **10 GB a person** (`premiumStorageGigabytes`, a setting). The upload and the result of a book are both kept, so 10 GB are about 5 GB of
  books: 85 to 170 hours of audio, four to eight months of the full quota. 5 GB would be reached by a heavy reader in two to four months.
  The worst case costs $0.23 a month a subscriber.
- **Counted from the job records**, not by listing the bucket: the declared size of the upload from the moment the job is created, plus
  the size of the result. A declaration reserves its room, so several uploads cannot pass the limit together; a job that failed or
  was never uploaded holds its room until it is deleted, because its file may be in the bucket.
- **Refused before the upload** (`403 STORAGE_LIMIT_REACHED` at `POST /v1/book-alignments`), when the storage used plus the declared size
  is over the limit. The result is not refused: the hours are spent by then, so the storage may pass the limit by one result.
- **The person deletes, nothing is deleted for them** (`DELETE /v1/book-alignments/{id}`, also without Premium). Deleting the oldest book
  automatically was rejected: it is the silent loss the no-expiry decision forbids. The book stays on the devices that have it.
- **Deleting frees storage only.** The audio hours of the month and the place among the books of the day were derived from the job
  records, so deleting a job, or the account, would have given them back. They are now carried into the account table under the person
  key until their period ends.

Considered and left out: deleting the uploaded archive once the result exists, which would double what 10 GB hold. The result contains
the audio, but the upload is the only copy of the files as the learner sent them, and "files are not deleted" was the owner's rule of the
same day. It can be offered later as the person's own choice.
