---
title: "Alignment workers run on 8 vCPU, four of them at release"
date: 2026-12-24
status: accepted
supersedes: 2026-12-23-configurable-alignment-worker-limit-queue-place-and-time.md
---

# Alignment workers run on 8 vCPU, four of them at release

The book worker task grows from 2 vCPU / 8 GiB to 8 vCPU / 16 GiB, and the worker limit at the App Store release is 4
instead of 5. Everything else of the superseded decision stands: `bookWorkerLimit` stays a deployment setting (CDK context,
1..10, default 1 until the release), scale-to-zero with one actuator, durable leases, the queue place, the "servers busy"
flag and the time estimate in `BookEstimate`.

Why: one book was measured on the same worker image with 2, 4, 8 and 16 vCPU (`docs/CLOUD_BOOK_ALIGNMENT.md`). 8 vCPU align
2.4 times faster than 2 vCPU (0.19 instead of 0.44 × the audio length); 16 vCPU are no faster, because one engine process
works through its windows and passages one after another. 4 vCPU would be cheapest per book (about $0.17 against $0.26 on
8 vCPU), but the wait for a long book matters more to a learner than nine cents, and 8 vCPU cut a three-hour book from about
80 to about 35 minutes. The project's Fargate On-Demand vCPU quota is 32 (raised from 12 on 2026-12-24) and counts every
running task, so 4 workers × 8 vCPU fill it exactly; the service deploys with at most 100 % of its tasks, so a deployment
does not exceed it either. Alternatives: 5 workers on 4 vCPU (20 vCPU, cheaper, slower per book), or a higher quota for
5 × 8 vCPU (40) — possible later if queues form.

`BookEstimate.SecondsPerAudioSecond` is 0.19 from that one book; the 7-second fixed part and the 5/90/5 split are kept from
the 2 vCPU fit of 390 books and are rechecked against the first production books (`docs/PRODUCTION_CHECKLIST.md`).
