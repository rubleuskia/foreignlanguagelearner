# Local AWS production control

The panel deploys the operator assembly of the [rollout plan](CLOUD_ROLLOUT.md): see
[operator publication](OPERATOR_CLOUD.md). It needs no Apple parameters. Older verified tags that do
not contain that assembly are filtered out. Saved settings may still carry `"deployment_mode": "operator"`;
any other mode is rejected: the second-stage assembly was removed.

From the repository root, run:

```sh
dotnet run --project tools/cloud_control/dotnet/ForeignLanguageLearner.CloudControl
```

Open **http://127.0.0.1:8767**. The .NET 11 SDK, AWS CLI, Node/npm, Git and
authenticated GitHub CLI (`gh auth login`) are required. Python is used when
building a historical verified deployment tag containing its original Python
Lambda packager. The dashboard listens on loopback.

## Connect AWS

An AWS login email is **not** the account ID. Copy the 12-digit ID from the AWS console account menu.
In **Настройка**, enter it and a local AWS SDK profile name. Stockholm (`eu-north-1`) is the region
supported by the current stacks. For IAM Identity Center, configure/login outside the panel:

```sh
aws configure sso --profile fll-prod
aws sso login --profile fll-prod
```

Use the organization's existing SSO start URL/role. Existing non-SSO SDK profiles also work. The panel
does not collect passwords, MFA codes, AWS keys, Apple private keys or OpenAI keys.

When the panel has no AWS access (an expired session), **Войти в AWS** (sidebar, under the profile, and
on **Обзор**) signs the configured profile in on this computer: the server runs `aws sso login --profile
<profile>` for an IAM Identity Center profile (`sso_session` or `sso_start_url` set), otherwise `aws login
--profile <profile> --region eu-north-1`. The CLI opens the sign-in page in the default browser and keeps
the credentials in its own cache; the panel shows only the state, the sign-in link the CLI printed and,
on failure, the CLI's last line (`GET`/`POST /api/aws-login`). stdin is closed, so a CLI prompt fails
instead of waiting; a sign-in not confirmed in 5 minutes is stopped. One sign-in runs at a time. After
success the panel drops its cached AWS reads and rechecks access. STS must match the configured account before any inspection or deployment.
Both SDK and CDK use the named profile; ambient static/session credentials cannot override it.
The panel's AWS CLI calls resolve the profile once per process with `aws configure export-credentials`
(one resolution at a time, again 3 minutes before expiry, after a rejected token or a new sign-in) and run with
those credentials in their environment. `aws login` issues 15-minute credentials; when every parallel call
refreshed them itself, the sign-in service answered the burst with 429 ("Нет доступа к AWS: 429").

Read-only status requires STS identity, CloudFormation DescribeStacks/GetTemplate/ListStackResources
for the two named prod stacks (operator and operator alignment) and CloudWatch DescribeAlarms. CDK diff needs normal CDK read access.
Deployment needs separately approved CDK deployment/file-publishing roles and an already bootstrapped
environment. The panel never bootstraps AWS or grants permissions to itself.

Settings are stored in ignored, owner-only `.cloud-control/config.json`. Account/profile alone permit
status inspection. For deployment fill the operator fields shown in
[operator-config.example.json](../tools/cloud_control/operator-config.example.json): complete
same-account secret ARNs, the Google OAuth client and, with audio, the worker repository and digest.
Older first-stage tags contain a Polish-only pilot with a 300-second duration limit. New tags
containing [cloud book alignment](CLOUD_BOOK_ALIGNMENT.md) replace its HTTP routes with queue-only
book jobs, a 2 GB input ZIP limit and no five-minute duration limit. Deploying that workflow
requires a new immutable worker image. Manual benchmark reports are no longer a deployment
gate; automated pipeline measurements are deferred in knowledgebase/DEFERRED_DECISIONS.md.
Deployment does not prove long-book quality. The panel does not approve budgets or automatically turn
admissions on. Unknown/credential fields are rejected.
Configure account-level budget notifications separately before enabling paid work; the Stockholm
regional templates omit the unsupported `AWS::Budgets::Budget` resource. No budget is provisioned by the panel.

## Release tags

The separate `Tag verified main` workflow runs after full `CI` success for a **push to this repository's
main**: backend contracts always, all iOS unit tests and device Release compilation when the push changes iOS. UI tests run
only on PRs into main that change iOS inputs (app/resources/project/dependencies/UI scenarios),
not documentation/backend-only PRs, and are not repeated for the post-merge tag. PR/fork/failed/cancelled/reusable publishing runs cannot tag.
The annotated immutable name is `v<backend/VERSION>-backend.<CI run number>`, initially
`v0.0.1-backend.123`. `backend/VERSION` contains the reviewed three-part SemVer core, independent
of the iOS app version. The numeric suffix is the original CI workflow run number, not a shared
counter; concurrent commits cannot take the same release number. Bump the core through a normal PR.
The annotation is schema-versioned JSON containing the core version, full tested commit SHA, CI run
number and GitHub run URL. The producer reads VERSION from that tested commit, so uncommitted local
edits cannot rename it. Re-running accepts only the identical commit and metadata and never moves
a tag. Main push CI is grouped per event/commit and survives newer merges; only superseded PR checks
are automatically cancelled. No deployment follows tagging. New version tags appear after this change merges and main CI passes.

**Получить теги** fetches main/release tags without forcing existing tag changes. Prepare and deploy
each recheck annotation, version against the tagged commit's backend/VERSION, ancestry in current
origin/main and the exact successful main push-CI head/run number/URL via GitHub. Legacy
`backend-<run>-<12-char SHA>` tags remain visible and retain their SHA-prefix and successful-CI checks
for rollback; they are neither rewritten nor deleted. A local branch, PR success or unverified tag cannot select production code.
Older revisions without these verified tags are not selectable.
The iOS checks use a shared test build, an exhaustive unit shard and twelve UI shards only on iOS-changing PRs into main; see [IOS_CI.md](IOS_CI.md).
Tag latency depends on complete CI and runner availability, not a fixed ten-minute timer.

## Prepare, deploy, roll back

The **Релизы** page shows the cycle tags → version → plan → deploy → checks and the next action; the
**Обзор** page repeats it with the overall verdict. While an operation runs, a bar under the header shows its
stage, elapsed time and an estimate from recent runs; **Подробнее** opens the stage timeline, per-stack
CloudFormation progress and the live log (command output is streamed about once a second). The bell button
enables a browser notification when an operation ends.

1. Select a tag in **Релизы** (the newest one is preselected) and choose **Подготовить план**. The panel checks AWS identity
   and stack state, exports that exact tagged source, builds the hash-locked Linux asset, installs
   locked npm dependencies without install scripts, and synthesizes a prod assembly with explicit
   account/region and lookups disabled. An optional benchmark file is copied into it.
   Preparation does not mutate AWS. The live stacks/templates/tags form its baseline.
   For book-queue releases, the pinned ECR image must advertise the checked `book-queue-v1`
   contract; old pilot images are rejected before asset building. Existing plans recheck image
   compatibility before deployment. See [worker image and recovery](CLOUD_BOOK_ALIGNMENT.md#release-and-validation).
2. Open the plan (**Просмотреть изменения**), including the CDK diff and IAM/deletion/replacement effects. Unexpected stacks,
   environment or unauthenticated application routes block the plan; the only routes allowed without the JWT authorizer
   are the anonymous free-book routes `GET /v1/library/free-books` and `GET /v1/library/free-books/{id}/download`
   (exact keys, see [BOOK_LIBRARY.md](BOOK_LIBRARY.md#free-books-without-sign-in)) and the store server notifications
   `POST /v1/purchases/apple/notifications` and `POST /v1/purchases/google/notifications`, which the handler accepts only
   with Apple's or Google's signature (see [PURCHASES.md](PURCHASES.md)). Oversized diffs that cannot be
   reviewed in the panel also block it. Already-deployed components cannot be silently omitted by
   changing operatorAlignment; removing a stack requires a separate manual migration.
3. Choose **Развернуть**, confirming `<account ID>/<tag>`. A plan is single-use and expires after one
   hour. Configuration/file changes, changed live AWS baseline, moved/unapproved tag or busy/failed
   stack require fresh preparation. CDK deploys the **prepared assembly**, not the working checkout,
   with normal CloudFormation failure rollback and ControlReleaseTag/ControlRevision/ControlOperation
   stack tags. After deployment only non-inference smoke tests run. Failed/incomplete checks produce
   a warning, not a healthy verdict or automatic rollback.

For rollback, prepare an **older verified tag** and follow the same flow. It deploys old code using
current reviewed environment configuration; it does not restore databases, reset quota or guarantee
schema compatibility. CloudFormation failure rollback is a separate mechanism.
Follow the runbook for coordinated cross-table recovery. Never use a code rollback as a data restore.

Multi-stack deployment is not atomic: later stack failure can leave mixed revisions, displayed per
stack in the overview. The panel never destroys stacks, restores data or automatically retries failed
deployments. One operation/server per state directory is enforced; after a hard stop unfinished work
is marked interrupted, not retried. A surviving child process blocks another operation until it exits.
Normal shutdown waits for the operation. Inspect actual AWS state after interruption. This is not a
distributed lock: coordinate other computers/pipelines. CloudFormation/baseline checks detect observed
conflicts but cannot prevent every external change between preflight and execution.

## Real production API suites

The target comes from the operator stack's CloudFormation output; arbitrary URLs are not accepted. Probes
use normal TLS verification on the regional HTTPS API Gateway hostname, refuse redirects and bound
timeouts/response sizes. CI does not run these against production.

| Suite | Checks | Spend / coverage |
|---|---|---|
| Smoke without token | Account/request/translation routes and, with audio, the book-alignment route reject unauthenticated calls; unknown route is 404 | No model calls. Authenticated coverage explicitly skipped; overall warning |
| Smoke with token | Adds operator profile binding, the protected health route, nonexistent key isolation and malformed admission rejection | No valid inference; does not prove provider or real cross-account isolation |
| Explicit inference | Passing preflight; one context + one word request; durable result, schema and same-key replay | Two new operations plus idempotent repetitions. Confirmation `2`; spends test quota/provider budget |

Use a fresh Cognito access token of the operator. Save only that token in a local file
(`chmod 600 /absolute/path/to/access-token.txt`) and set access_token_file. The file may instead hold an operator session from
`operator-login --session-output` (client ID, hosted login URL and refresh token); Cloud Control then mints a short-lived
access token at test time and caches it in memory until a minute before expiry (see
docs/OPERATOR_CLOUD.md). The file is read at test time, never returned to the UI or included in reports. No refresh
token, AWS key, password or token value is accepted as a form field. Expired/foreign/revoked tokens
fail tests. The panel never creates a user.

Inference UUIDs are persisted **before POST**. Lost POST responses recover through GET by key, without
a second submission. Only a known success is replayed to check idempotency. First inference failure
stops the suite before the second feature; pending/unknown keys remain in the report. Restart never
resubmits work. Each newly confirmed inference run is a separate paid intent. Deletion, real media uploads and alignment quality remain separate acceptance procedures.

## Quality checks

The page **Эвалы** measures translations (paid, confirmed by typing `eval`) and checks the word timings of the books aligned on this computer (free).
Both are started by hand, change nothing in AWS and never block a deployment. A translation run uses the prompts of the checkout the panel runs
from and needs `secretsmanager:GetSecretValue` on the configured OpenAI secret; the key stays in memory. See [EVALS.md](EVALS.md).

## Validation and operator data

The dashboard includes local Swagger/manual API tests, S3 file sizes, AWS costs/credits,
alignment usage, sync reports from the book player, 5xx/logs and prepared deployment changes. See
[diagnostics, permissions and coverage](CLOUD_CONTROL_OBSERVABILITY.md). Diagnostics are read-only;
Swagger Execute can submit real API work and is never run automatically.

```sh
dotnet test tools/cloud_control/dotnet/ForeignLanguageLearner.CloudControl.Tests
node --check tools/cloud_control/web/app.js
node --check tools/cloud_control/web/monitor.js
node --check tools/cloud_control/web/evals.js
node --check tools/cloud_control/web/sync.js
node --check tools/cloud_control/web/swagger.js
dotnet test tools/deployment/dotnet/ForeignLanguageLearner.Release.Tests
```

Tests use fake AWS/HTTPS/GitHub, a disposable local Git origin and temporary HTTP server; no AWS
deployment/paid calls. Backend CI includes them. Browser QA uses the real local UI. Live deployment/API
acceptance remains unexecuted until an authorized AWS account and test credentials are configured.

Plans include source/dependencies/assets and consume disk. Keep `.cloud-control/` private; history
contains infrastructure identifiers and test request keys. Output is bounded and JWT/AWS access-key
patterns are redacted; raw AWS exceptions and secret values are not exposed. Remove old plan folders
only with no active operation, preserving needed audit records. Never edit an approved plan; prepare anew.

The HTTP server enforces exact loopback Host/Origin, per-start CSRF, same-origin resources, no CORS,
no-store responses and CSP. Other processes with the local user's filesystem access are outside this
boundary. No remote dashboard service or new public AWS management endpoint is created.

References: [CDK assembly deployment](https://docs.aws.amazon.com/cdk/v2/guide/cli.html),
[CDK deploy/rollback](https://docs.aws.amazon.com/cdk/v2/guide/ref-cli-cmd-deploy.html),
[GitHub workflow events](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows),
[AWS CLI SSO setup](https://docs.aws.amazon.com/cli/latest/userguide/cli-configure-sso.html).
