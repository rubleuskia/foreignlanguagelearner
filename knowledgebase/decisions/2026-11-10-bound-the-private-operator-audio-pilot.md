---
title: "Bound the private operator audio pilot"
date: 2026-11-10
status: accepted
---

# Bound the private operator audio pilot

The first stage supports Polish audio only, with an actual FFprobe duration at most 300 seconds.
This is a user-selected narrower release envelope. Enforce it in operator admission and the worker,
not just the dashboard. Its image-matched benchmark requires three full-length Polish runs and
reviewed quality, timing, memory and cost. The subscription/anonymous six-language and 60-minute
contracts retain their existing limits and benchmark requirements. Missing evidence still blocks
publication; a local smoke test does not establish Fargate cost or alignment quality.


Native pilot measurements use a separate temporary, bootstrap-free CloudFormation assembly with
one-off Linux/x86_64 Fargate tasks (2 vCPU, 8 GiB), private encrypted/versioned S3 evidence and scoped
execution/task roles. It creates no API or ECS service. Authorize actual cloud execution separately;
keep raw evidence locally before deleting only this tagged stack. The controller starts three cold
runs, attempts to stop each after 20 minutes, and the engine has a 15-minute alarm. Benchmarking
cannot accept its own listening quality or replace unmeasured cloud billing with local zero cost.
