---
title: "Book queue pointers are sent under a dispatch reservation"
date: 2026-12-20
status: accepted
---

# Book queue pointers are sent under a dispatch reservation

The duplicates above had one root cause: the recovery replay re-sent a pointer for every queued
job every minute, although a pointer waiting in the queue is not lost (14-day retention), and
on a cold start the stream outbox and recovery both sent one. Sending is now guarded by a
conditional write on the job record: the sender moves `ready_at` (the Recovery index sort key)
from "due" to now + 30 minutes, conditioned on the job being dispatched, unleased, with attempts
left and `ready_at <= now`; only the winner sends. `ready_at` therefore means "when this job is
next owed a pointer": the lease expiry while a worker holds it, otherwise the end of the last
send's reservation. The reservation does not bump the revision, so it never fences a worker's
claim. Known losses give the reservation back at once (a failed send, a pointer a paused worker
drops); an unknown loss (the dispatcher dying between reservation and send, a pointer that ends
in the DLQ) waits out the 30-minute window, far above the 2-minute visibility timeout × 5
receives before redrive. At-least-once is kept: recovery still re-sends after the window, so the
idle sweep of terminal pointers stays. Scaling still reads only lease and attempt state, never
`ready_at` or SQS. Rejected: dedup by SQS FIFO (5-minute window, no help against a pointer
waiting 80 minutes) and a separate `enqueued_at` attribute (the index would still return every
queued job each minute).
