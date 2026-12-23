---
title: "Mandatory alignment scale-to-zero for .NET AWS rollout"
date: 2026-12-18
status: accepted
---

# Mandatory alignment scale-to-zero for .NET AWS rollout

The production migration must not retain an idle ECS Fargate worker. No runnable
alignment jobs and no active lease means zero worker containers; runnable work
means at most one worker, processing sequentially (amended 2026-12-23: at most
`bookWorkerLimit` workers, see "Configurable alignment worker limit"). This supersedes the earlier
always-on minimum of one. Use durable job/lease state and serverless wake/recovery,
not SQS depth alone, because the worker acknowledges messages before completion.
Protect active tasks from scale-in, drain safely before deployment and ensure
rollback cannot restore idle compute. Apply a single alignment concurrency limit
across enabled entry points. See the [deployment plan](../../docs/DOTNET_AWS_DEPLOYMENT_PLAN.md).

Implementation choices: one actuator only — a Lambda with reserved concurrency 1
sets the ECS desired count, with no Application Auto Scaling target, so two
controllers can never disagree. Its state (idle debounce, failed launches, pause)
lives in a control item in the jobs table with a revision check. The operator
one-shot Step Functions workflow is closed to new jobs in operator mode rather
than sharing an admission counter; reopening it requires a shared limit first.
Live acceptance in AWS remains a release gate.
