---
title: "Local AWS release control"
date: 2026-11-01
status: accepted
---

# Local AWS release control

The initial decision used a Python loopback operator panel with named AWS profiles. The 2026-12-18 decision replaces its server with ASP.NET Core while retaining the local-only access model. Verify STS account, explicit Stockholm prod
environment and exact verified-main CI tags. A separate workflow_run tagger runs only after successful
main push CI, keeping its write permission outside the reusable read-only CI/publishing workflow.

Prepare an immutable local cloud assembly from tagged source plus copied reviewed operator files;
review its diff, then manually confirm its account/tag before deploying that same assembly. Plans are
single-use, expire after one hour and bind configuration, files and current CloudFormation baseline.
Record release/commit/operation in stack tags. Serialize local operations, block observed remote
updates and surviving interrupted child processes; this is not a distributed deployment lock.

Rollback means another reviewed deployment of an older verified code tag with current environment
configuration. It never restores tables, reverses transactions or guarantees old/new schema compatibility.
Do not automate rollback on smoke failure: multi-stack updates can be partial and data recovery is a
separate coordinated runbook action. Do not bootstrap or delete AWS stacks from this panel.

Separate infrastructure/alarms from actual API coverage. Smoke probes never submit valid inference;
missing authenticated fixtures mean incomplete coverage. Explicitly confirmed inference tests persist
keys before POST, recover lost replies by key and replay only known success. No automatic paid probes,
production CI probes, user creation or purchase lifecycle tests are introduced.
