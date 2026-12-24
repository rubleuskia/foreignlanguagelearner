---
title: "Configurable alignment worker limit, queue place and time estimate"
date: 2026-12-23
status: superseded
superseded_by: 2026-12-24-alignment-workers-run-on-8-vcpu-four-at-release.md
---

# Configurable alignment worker limit, queue place and time estimate

The number of alignment workers is a deployment setting, not a code constant: CDK context `bookWorkerLimit` (1..10,
default 1), passed to every book Lambda as `BOOK_WORKER_LIMIT`, and allowed in Cloud Control's context. It stays 1 until
the App Store release and becomes 5 at release (5 × 2 vCPU fits the project's Fargate quota of 12 vCPU). Scale-to-zero,
the single actuator and the durable leases are unchanged; one more worker is woken per runnable job up to the limit, a
foreign task takes a slot, and the target never exceeds the limit (leased tasks keep scale-in protection, so ECS stops
only idle ones). Starvation now counts only when no worker claims a job (`claimed_at`) for 15 minutes, so a running long
book does not count as a failed launch for the others. Lease claims stay conditional writes: of several workers only one
wins a job (tested with five concurrent claims).

Waiting jobs show their place in the queue and a "servers busy" flag; every job owed compute shows an estimate of the time
left. The time model lives in one server class, `BookEstimate`: 7 s + 0.44 × audio length on 2 vCPU (390 books, r = 0.99),
split 5/90/5 % into preparing, aligning and packaging; queue wait is simulated over the slots. Aligning progress follows the
engine's `Transcribed window`/`Aligned passage` lines instead of jumping from 35 to 85 %. Why: with several people sharing
the service a waiting book must say why it waits and for how long; the coefficients will change with the 4/8 vCPU
measurements, so they are in one place.
