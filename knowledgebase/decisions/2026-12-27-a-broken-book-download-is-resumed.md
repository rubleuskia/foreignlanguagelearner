---
title: "A broken book download is resumed, on iOS with the resume data of URLSession"
date: 2026-12-27
status: accepted
---

# A broken book download is resumed, on iOS with the resume data of URLSession

`BookDownloadService` of both apps continues a transfer that broke off, at most five times per download, after 1, 2, 4, 8 and
16 seconds. The number bounds the wait of a learner whose connection is gone; the last error is shown as before. A download
without a received byte is not repeated: there is nothing to save, and "no internet" should appear at once. Only a break of the
connection counts, not a full disk or an answer of the server.

The checks of [the one download boundary](2026-11-17-one-client-download-boundary-for-book-archives.md) stay: the address of every
request and redirect, and the size and SHA-256 of the whole file, so parts of two different files cannot pass as a book. 206 is
accepted only as the answer to a resumed request.

- **iOS uses `URLError.downloadTaskResumeData`.** The system keeps the partial file and sends the range and the validator. The
  alternative, own `Range` requests with a data task, would write the file in the app and repeat what the system does.
  When the download is given up, the partial file is deleted by cancelling a task made from the resume data, because the format
  of that data is private.
- **Android sends `Range`** itself, because OkHttp has no resuming; the checksum goes on with the received bytes.

A signed link lives 15 minutes and S3 checks it at the start of a request, so only a resumed request can meet an expired one (403).
The service then asks its caller for a new link once and requires the same size and SHA-256. Android goes on from the received
bytes. iOS starts the file over, since resume data cannot be moved to another address; this needs a break after more than
15 minutes, and own `Range` requests are the way out if it turns out to be common. The backend counts the bytes of a synchronized
or catalog book for every link, so a renewal spends the daily download budget again, as a manual retry does.
