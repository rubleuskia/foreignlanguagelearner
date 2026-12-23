---
title: "The book capacity controller drains stale queue pointers while idle"
date: 2026-12-20
status: accepted
---

# The book capacity controller drains stale queue pointers while idle

Dispatch is at least once, and duplicate pointers are routine: the recovery replay resends a
queued job every minute until the worker claims it. A running worker acknowledges a pointer to
a terminal job, but a copy left when the worker stops (paused, or scaled in before it polled)
had no reader, because the controller decides only from durable job state and terminal jobs
are not demand. Waking Fargate to acknowledge it would spend compute on nothing, so the
controller deletes such pointers itself, but only while no worker task exists or is wanted and
no job is runnable or leased, so it never competes with a worker for live messages. It
deletes only after a strongly consistent read shows the job terminal and releases anything
else immediately. Scale decisions still never use SQS depth; the controller's SQS rights are
consume-only on the book queue.
