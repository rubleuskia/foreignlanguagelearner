# .NET backend deployment plan for AWS

Status: **historical record.** This is the plan of 2026-12-18 and it was carried out: the .NET backend, the C# CDK and
scale-to-zero for the book worker are merged and deployed. It no longer describes the deployment. The rule of section 2
that one worker at most runs was replaced by the `bookWorkerLimit` setting
([decision of 2026-12-24](../knowledgebase/decisions/2026-12-24-alignment-workers-run-on-8-vcpu-four-at-release.md)),
and the baseline, branches, release tags and blockers below are those of 2026-12-18. Current references: the worker and its
controller in [cloud book alignment](CLOUD_BOOK_ALIGNMENT.md), the backend in [operator cloud](OPERATOR_CLOUD.md),
deployment in [Cloud Control](CLOUD_CONTROL.md).

Date: 2026-12-18. Status at that date: **scale-to-zero implemented on `codex/dotnet-aws-deployment` (section 2); not yet merged, tagged, deployed or accepted in AWS**.

Live baseline checked 2026-12-18 (read-only): both operator stacks run `v0.0.1-backend.289`
(Python, `UPDATE_COMPLETE`); the book worker service is at desired 0 only through manual drift
(template still says DesiredCount 1, scaling target min/max 1, live target min/max 0 with scaling
suspended). `v0.0.1-backend.298` is the .NET migration from main and still has the always-on
minimum: **never deploy it**. The project is on the free plan.
Target: existing AWS project, `eu-north-1`, profile `default` (verify the project and selected Region in AWS Settings before any write).

## 1. Goal and release constraints

Replace the existing Python Lambda handlers and worker orchestration with .NET 11,
TypeScript CDK with C# CDK, and the Python Cloud Control server with ASP.NET Core.
Retain Python only for direct Stable-ts/PyTorch inference. Keep existing API URLs,
Cognito identity, DynamoDB data, S3 artifacts and the existing infrastructure
where possible. Do not recreate the environment or enable unused paid features.
All regional resources stay in Stockholm. Do not create a permanently running
compute instance or worker for this release.

The app is pre-release: fix root causes, not temporary compatibility layers.
Existing real user data and identity must still be preserved. Only deploy an
immutable backend tag from successful main push CI through the reviewed Cloud
Control workflow. Do not deploy from a feature branch.

### Baseline and known blockers

The planning checkout is `codex/dotnet-exam-website` at `b1caf2e`; locally cached
`origin/main` is `ae9b402`, and the newest locally cached tag is
`v0.0.1-backend.293`. A fresh fetch could not be completed because `.git` is
read-only in the execution environment; GitHub network access was also unavailable.
The live AWS baseline could not be verified (AWS authentication/connectivity
failure). The installed SDK was 11.0.100, but `global.json` requests 11.0.101.
Recheck all baseline details on a connected machine before implementation/deployment.
The migration changelog records 26 projects built, 214 .NET tests passed and
500 logical IDs/resource types preserved across eight old stack templates;
these are historical local results, not proof of live deployment.

## 2. Mandatory P0: alignment scale-to-zero

**No jobs = zero ECS Fargate tasks (containers). One or more runnable jobs = one
worker container. Never process more than one alignment job concurrently.**
This is a release blocker, not a future optimization. An incident reported by the
operator identified roughly USD 100 in costs from a continuously running worker;
the amount has not been independently reconciled against AWS billing in this chat.

### Root cause in the migration branch

`infra/dotnet/ForeignLanguageLearner.Infrastructure/BookAlignment.cs` configures
`Workers` with `DesiredCount = 1`, `MinCapacity = 1`, `MaxCapacity = 1`.
The only scaling policy increases capacity on visible messages; it has no
scale-in action. Even an empty queue therefore keeps a Fargate task running.
`backend/dotnet/ForeignLanguageLearner.Books/BookWorker.cs` polls
continuously and acknowledges SQS **after acquiring a durable DynamoDB lease,
before processing finishes**. Therefore neither the visible nor the in-flight
SQS message count proves that the worker is idle.

### Required target behaviour

- Preserve the existing ECS cluster/service and task definition where possible;
  use Fargate with desired capacity 0 at deployment and idle, minimum 0,
  maximum 1, no always-on/standby task and no EC2 worker nodes.
- Jobs include uploaded/manual book alignment, on-demand catalog book import and
  any catalog refresh that uses this same worker. Upload/draft creation alone
  must not start compute. Terminal and unready/retry-delayed jobs do not keep
  compute alive; DLQ is not runnable work.
- Wake from 0 when a durable runnable job is committed and dispatched. Use a
  serverless C# controller, called by the existing dispatcher/recovery events,
  plus the existing once-per-minute recovery schedule as a fallback. No polling
  Fargate task may be required to wake the system.
- One worker drains runnable jobs sequentially. Queued work arriving while it
  is busy stays queued. Do not increase desired capacity above 1. For other
  alignment entry points (public/paid/legacy Step Functions one-shot workers),
  preserve zero idle compute and enforce a single shared admission limit if
  they are enabled concurrently with the book worker; do not activate them in
  this rollout. Inventory any existing one-shot task before starting a service
  worker. No parallel legacy route may silently bypass this limit.
- Keep capacity at 1 while a job is claimed, processing, publishing, cancelling
  or releasing its live lease. Never use queue depth or CPU alone for scale-in.
- Once no runnable job or active lease remains, finish cleanup, clear task-scale-in
  protection, and set desired count to 0. Target decision within two consecutive
  one-minute idle reconciliations (proposed debounce); observe actual running and
  pending count both reach 0 within five minutes after the last job finishes in
  normal operation. A new job during the debounce cancels scale-in; a job during
  shutdown is durably queued and re-wakes the service automatically.
- No minimum warm duration, provisioned worker or scheduled compute start with
  an empty queue. When the controller is unhealthy, alert and recover rather
  than leaving a task running indefinitely or terminating a valid lease.
- Keep `MinHealthyPercent = 0`, `MaxHealthyPercent = 100` for the one-task service;
  stop/drain the old task before deploying a new task definition. Confirm that
  running + pending tasks never exceed one in the normal and migration paths.

### Implementation design

1. **C# CDK:** set desired count to 0 for initial/idle deployment; declare a
   capacity boundary of 0..1. Remove the existing queue-only step scaling policy.
   Prefer an explicit, serialized serverless reconciliation controller which
   sets ECS desired count to exactly 0 or 1. If retaining Application Auto
   Scaling as actuator instead, use min 0/max 1 and a durable demand metric
   emitted even at zero tasks; do not run two independent scaling controllers.
2. **Durable demand:** DynamoDB job state is authoritative. Record enqueue,
   claim and terminal transitions, include all active leases (not just expired
   recovery items). Existing sparse `Recovery` GSI with `ready_at <= now`
   selects recoverable jobs but excludes live leases; account for this explicitly.
   Use strongly consistent durable control state/conditional transactions as
   needed, not a stale GSI query as the sole shutdown check. Reconcile against
   SQS visible, in-flight and delayed messages as supporting evidence only.
   Serialize scale decisions, recheck before mutation, persist pending intent,
   retry transient AWS failures and reconcile after race windows or lost events.
   Scope IAM to the relevant service/cluster and job resources.
3. **Worker draining:** set ECS task scale-in protection before consuming work
   or acquiring a lease, renew only while a valid job is executing, and clear
   on completion/failure/empty poll (including exception paths). Use bounded
   protection expiration renewed with the existing heartbeat and scoped ECS
   permissions; do not make idle protection indefinite. Stop accepting new work
   on shutdown; terminate model child processes and let lease fencing/recovery
   handle interruption. Never sacrifice correctness merely to stop the bill.
4. **Recovery:** preserve conditional claims, lease token fencing, idempotent
   results and bounded retries. Handle lost wake-up, duplicate SQS deliveries,
   interrupted task, expired lease, new jobs during drain, failure to scale down,
   poison messages and operator cancellation. Terminal duplicate messages must
   be drained without re-running inference. Introduce a bounded startup retry
   and alert policy so a broken image cannot create perpetual Fargate churn.
5. **Maintenance mode:** durable pause of new claims/launches (queued jobs
   remain durable) for deploy/rollback. Wait for active work to complete; verify
   actual running/pending count is 0, update task definition and release, then
   resume admission. Do not let a scheduled reconciler undo the pause.
6. **Observability and cost:** publish desired/running/pending count, durable
   runnable/active-lease count, last job completion, wake/stop latency, controller
   errors, retries and queue age. Alert if idle compute persists over five minutes,
   if queued work fails to wake the service, or concurrency exceeds one. Provide
   a separate budget alert/spend limit through AWS Settings/Billing; confirm
   CloudWatch/S3/DynamoDB/ECR and other residual charges are not mistaken for
   Fargate compute. Zero idle compute does not guarantee a zero AWS bill.

### Scale-to-zero acceptance (all mandatory before production cutover)

| Scenario | Expected result |
| --- | --- |
| Fresh deployment, empty queue | Desired/running/pending = 0; no recurring worker starts |
| Draft/upload without start | No Fargate task |
| First runnable job | Automatic wake from zero; exactly one worker |
| Several simultaneous jobs | One worker, sequential processing, no parallel active claims |
| Queue becomes empty while ML/publish runs | Worker stays alive until lease and cleanup complete |
| Last job succeeds/fails/cancels | Returns to zero, target within five minutes |
| New job during scale-in | No loss/duplicate processing; automatic wake/recovery |
| Lost dispatch or controller interruption | Scheduled recovery wakes service |
| Worker crash, expired lease, duplicate message | Bounded safe retry; no stale publication or permanently running worker |
| Persistent invalid image / DLQ | Bounded retries and alarm, no endless task restarts |
| Deploy/rollback during active job | Drain; no overlapping tasks or forced normal termination |
| Overnight idle soak (at least 12 hours) | No Fargate task starts/running time after idle window; review usage after billing data arrives |

Add CDK assertions for initial desired count 0, bounds, no old scale-out policy,
scoped permissions and alarms. Add controller and worker unit/integration tests
for the above state transitions and concurrency races. Run a real short alignment
and a representative long book alignment in AWS; verify actual ECS task lifecycle
and results. Inspect billing/usage in the subsequent cost-data window. A passing
CDK diff or a momentary desired count of zero alone is not acceptance.

## 3. Prepare verified release

1. Fetch fresh `origin/main`, create `codex/dotnet-aws-deployment` from it and
   confirm .NET migration is merged. If not, merge/review its PR first. Preserve
   other agents' work; use a separate worktree when needed.
2. Resolve SDK 11.0.101, Docker Linux amd64, Node/npm CDK, Java/DynamoDB Local,
   FFmpeg/Poppler and AWS/GitHub authentication prerequisites.
3. Implement section 2 and the deployment guards in section 5 before selecting
   the first production tag. Update knowledgebase and validate:

   ```sh
   dotnet build ForeignLanguageLearner.sln
   dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- test-cloud
   python3 -m unittest discover -s tools/subtitle-aligner -p 'test_*.py' -v
   node --test web/exams/*.test.mjs
   ```

4. Merge reviewed PR and wait for successful push-to-main CI/annotated immutable
   `v<version>-backend.<CI run>` tag. No manual tag bypass.

## 4. Inventory and artifacts

- Confirm correct AWS project identity, Region `eu-north-1`, project plan/spend
  limit, existing CDK bootstrap, permissions and actual CloudFormation status.
  Record deployed tag/SHA per stack, current task/image digest, active execution
  and ECS tasks, API endpoint/pool, budgets and service quotas. Investigate
  unwanted compute separately; do not provision new infrastructure to fix it.
- Verify DynamoDB PITR/backups, S3 versioning/retention, identity keys, current
  SQS/DLQ contents and lease state. Record physical IDs and live templates.
  Preserve data, IAM boundary and existing API/Cognito integrations.
- Use existing .NET Release CLI package commands: `package-operator`,
  `package-alignment`, `package-exam-web` as applicable. Package Lambda self-contained Linux x64,
  `provided.al2023`, executable `bootstrap`, ICU, expected handler selectors;
  inspect archive sizes, checksums and runtime startup.
- From the exact verified clean tag, build with `alignment-image`; pin Python
  base image, FFmpeg and Whisper model hashes and verify offline worker contract.
  Publish immutable ECR digest in the existing repository. Verify Linux/amd64,
  entrypoint, both .NET contract labels, source SHA and security findings. Preserve
  previous digest for rollback; do not delete live or rollback images.

## 5. Cloud Control preparation and deployment gates

Start the existing .NET panel:

```sh
dotnet run --project tools/cloud_control/dotnet/ForeignLanguageLearner.CloudControl
```

Open `http://127.0.0.1:8767`, configure existing operator mode, AWS project/profile,
reviewed secret ARNs and new worker digest; prepare a plan from verified CI tag.
Cloud Control archives exact tagged source, builds ZIPs, synthesizes C# CDK and
shows resource diff. Its current preparation uses `cdk diff --no-change-set`.
Before production, add/perform a separate reviewed CloudFormation change-set
replacement check (do not execute the change set during review). Hard-block
unapproved deletion/replacement of DynamoDB, S3, Cognito, key resources, existing
API endpoint and unexpected IAM/unauthenticated route changes. Preserve logical
IDs and inspect actual property-level changes. Confirm scale-to-zero resources
and alarms are in the synthesized template. Bind image source SHA exactly to the
same selected release; check again at deployment. Reject stale or changed plans.
Do not use CDK hotswap, blindly deploy `--all` outside the reviewed assembly, or
re-bootstrap without explicit need and approval.

## 6. Rollout order

| Phase | Scope | Exit criteria |
| --- | --- | --- |
| A | Isolated test deployment in selected Region; no existing data mutation | Lambda startup/auth/storage, SQS/lease/Fargate lifecycle and scale-to-zero acceptance passed |
| B | Operator: `ForeignLanguageLearnerOperator-prod` and `ForeignLanguageLearnerOperatorAlignment-prod` | Existing endpoints, identity and data unchanged; drain and verify old tasks stopped; reviewed Cloud Control deploy; actual task counts return to zero |
| C | Exam website `ForeignLanguageLearnerExamWebTest` (separate Cognito/table/bucket) | Student sign-in, exam sync/attempts, reviewed packages, browser/offline acceptance; no silent reassignment of iOS identity |
| D | Paid service | Not in the code: the unreleased subscription backend was removed; to be designed anew on the shared account backend |

Only update the already deployed operator components in phase B; discover actual
stack membership before deployment. Review the separate exam pilot before exposing
it publicly. Keep unused/new test resources disabled or clean them up with explicit
operator approval once evidence is captured.

## 7. Post-deployment acceptance

Verify stack tags and actual status per stack; multi-stack deployment is not atomic.
Run authenticated and anonymous negative API smoke, iOS login/refresh and existing
exam/catalog/library access, translation and idempotent replay, book upload/start/
progress/result/cancellation, recovery and scale-to-zero scenarios above. Paid
inference tests must be separately authorized and bounded. Verify CloudWatch logs
(no secrets/source text), Lambda cold start/memory/timeouts, S3 checksums and
DynamoDB conditional writes. Record the new deployed tag, image digest, acceptance
results, actual idle task count, billing baseline and follow-up checks. Do not
claim production readiness solely on `UPDATE_COMPLETE`.

## 8. Rollback and incident response

Pause alignment admission and drain or recover active work safely. Prepare a fresh
reviewed deployment of the last known-good verified tag and corresponding immutable
worker image, with the current live baseline. Check schema compatibility and stack
statuses independently; CloudFormation rollback of one stack does not roll back
others. Do not restore/delete live data as a code rollback. **Older tags may contain
minimum capacity 1: a rollback must not reintroduce the always-on worker.** Use a
reviewed rollback revision with the scale-to-zero controller, or keep alignment
paused/disabled and the old service at zero until a corrected release is ready.
Stopping one ECS task alone is not a lasting fix if desired/min capacity remains 1.
Verify actual ECS running/pending counts and no automatic restart during rollback.
If idle compute reappears, alert, pause launches, reconcile safely to zero and
investigate drift/controller health. Keep relevant data and receipts for recovery.

## References

- [Existing .NET migration checkpoint](EXAM_WEB_DOTNET_MIGRATION.md)
- [Cloud Control release workflow](CLOUD_CONTROL.md)
- [Existing book worker contract](CLOUD_BOOK_ALIGNMENT.md)
- [ECS service auto scaling](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-auto-scaling.html)
- [ECS task scale-in protection](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task-scale-in-protection.html)
- [SQS CloudWatch metric semantics](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-available-cloudwatch-metrics.html)
- [CDK resource identity best practices](https://docs.aws.amazon.com/cdk/v2/guide/best-practices.html)
