# First-stage private backend: prepare and publish

This is the implemented operator assembly. It does not require Apple IDs, App Store products,
certificates or benefit policy. It requires a server OpenAI API key in Secrets Manager.
Regional AWS resources are fixed to eu-north-1; selected text is sent to the external OpenAI API.
The earlier subscription assembly was removed unreleased; a paid service is to be designed anew.

## What is included

- `ForeignLanguageLearnerOperator-prod`: Google-federated Cognito pool with the `operator` group, protected HTTP API, direct
  OpenAI Responses API requests using GPT-5 mini, a DynamoDB request/idempotency table, a retained
  `SyncReports` table for "out of sync here" reports from the book player (`POST /v1/sync-reports`,
  180-day TTL, read by Cloud Control), a retained `Feedback` table without a TTL for messages from Settings
  and their answers ([below](#feedback)), logs and alarms/SNS.
- `ForeignLanguageLearnerOperatorAlignment-prod`: the same protected API's alignment routes,
  private versioned S3 storage, job/admission table, immutable worker image, Fargate/Step Functions,
  finalizer/reconciliation and monitoring. This is included by default, with immutable worker-image
  prerequisites. Explicitly deferring audio creates only the first stack; it is not full-stage acceptance.

Google is the pool's only sign-in: the app client allows the authorization code grant with PKCE
through the hosted login (`identity_provider=Google`), no public password, SRP or implicit flow, and refresh
only through the token endpoint. The admin password flow, which needs AWS credentials of the project, serves only the synthetic user of
[live tests](LIVE_TESTING.md). Password self-registration is off; any Google account that signs in becomes a
pool user with the `user` role. Issuer, client, scope and token type are checked, with `GetUser`
confirming the live session and subject. Roles are Cognito groups, read from the access token's
`cognito:groups`:

| Role | Who | Routes |
| --- | --- | --- |
| `user` | any signed-in Google account | `GET /v1/me`, `/v1/health`, translation, word explanation, listening and sentence question requests (`POST /v1/sentence-questions`) and their status, within the free trial or the Premium month; feedback (`/v1/feedback`); the catalog; its imports and alignment of own files need Premium (below) |
| `operator` | members of the group `operator` | everything: also the whole library, exams, sync reports, catalog refresh and alignment without limits, with model requests against `dailyModelLimit` instead of the trial |

Without a sign-in only the metadata of the prepared catalog books ([CATALOG.md](CATALOG.md))
and the store notifications answer. Any other route answers `403 OPERATOR_REQUIRED` for a `user`. The free trial is `trialRequests`
(default 100) model requests per person for life, run on `trialModel` (default `gpt-6-luna`); a request
counts when admitted and is given back if it fails or its outcome is unknown. The counter is keyed by a
SHA-256 of the linked Google identity (`trial:{hash}` in the request table, no TTL), so deleting the account
and signing in again does not reset it. A used-up trial answers `403 TRIAL_EXHAUSTED`; `GET /v1/me` returns
`role` and, for a user, `library.model_requests: {limit, used, remaining, resets_at}`. All trial users together are capped at
`trialDailyLimit` (default 3000) requests per UTC day, a cost ceiling that answers `429 ADMISSION_UNAVAILABLE`.

With Premium the limit is `premiumRequests` (default 5000) per UTC calendar month on the same model, counted in
`premiummonth:{yyyy-MM}:{hash}` apart from the trial; `resets_at` is the start of the next month and is absent for the trial. A used-up
month answers `429 MONTHLY_LIMIT_REACHED`. When Premium ends, what is left of the trial applies again. All Premium users together
have their own ceiling, `premiumDailyLimit` (default 25,000, enough for 150 people who use their month evenly) per UTC day, so free users cannot use it up. The Cognito subject owns the operator's requests
and data. Removing a user from the group takes effect on their next token (at most 15 minutes). Runtime roles have resource-scoped access and do not receive AWS admin access.

**Catalog books and Premium.** Every account chooses `freeCatalogBooks` (CDK context, default 3, 1..100) books from the whole catalog, for good.
An active Premium entitlement (`entitlement:{trial key}`) adds up to `premiumCatalogBooks` (default 15, 1..1000) new ones a UTC month and
opens [aligning own files](CLOUD_BOOK_ALIGNMENT.md#limits). A work shorter than `shortWorkMinutes` (default 10, 1..120) counts in neither
limit; one without a readable length counts. Lambda env: `FREE_CATALOG_BOOKS`, `PREMIUM_CATALOG_BOOKS`, `SHORT_WORK_MINUTES`.

- **When a place is taken.** `POST /v1/catalog/books/{id}/import` takes it in one conditional write, so simultaneous requests cannot pass a
  limit. Adding a book again takes nothing, and a book whose result is not ready answers `409 BOOK_NOT_PREPARED` before anything is written.
- **Refusals.** `403 CATALOG_BOOK_LIMIT` without a free place, `403 CATALOG_MONTH_LIMIT` when the Premium month is used up.
  `403 PREMIUM_REQUIRED` is left for own files.
- **Download.** `…/result` of a catalog book needs the book to have been added, with Premium too: the ids of the shared jobs follow from the
  public catalog, so otherwise a download would go around the monthly limit. The refusal is `403 CATALOG_BOOK_LIMIT`.
- **What is stored.** `books:catalog:{trial key}` in the operator table, no TTL: `book_ids` (every book that took a place, on either plan),
  `m#{yyyy-MM}` (those of a Premium month) and `b#{book id}` = `{added_at, by}` for every book, `by` being `place`, `short` or `premium`. It is
  the history of additions: the server does not see a book deleted on a device. After Premium its books count against the free places, so who
  added one has two left and who added three or more has none ([why](../knowledgebase/decisions/2027-01-02-catalog-books-added-with-premium-stay-when-it-ends.md)).

`GET /v1/me` returns `library: {premium, premium_expires_at, catalog_books, added_catalog_books, catalog_month, model_requests, limits, purchases,
google_purchases}`, absent for operators. `catalog_books: {limit, used, remaining}` are the free places (`used` may pass `limit` after Premium),
`added_catalog_books` the ids of every book the person has added, `catalog_month: {limit, used, remaining, resets_at}` the Premium month or
`null` without Premium, `limits` the numbers of both plans ([limits](PURCHASES.md#limits)); `purchases` is absent until the App Store is configured, `google_purchases` until
Google Play is. Purchases write the entitlement through `POST /v1/purchases/apple` and `/google`, and the public `/apple/notifications` and
`/google/notifications` under the same path: see [purchases](PURCHASES.md). A `user` cannot refresh the catalog, start cloud alignment of
catalog books, see unprepared ones or other people's jobs. Own books imported on the device never reach the server, so that they need
Premium is checked by the apps; the catalog and the limits on aligning own files are enforced by the server (CDK context
`premiumAlignmentHours`, default 20, `alignmentDailyLimit`, default 10, and `premiumStorageGigabytes`, default 10; Lambda env
`PREMIUM_ALIGNMENT_HOURS`, `ALIGNMENT_DAILY_LIMIT`, `PREMIUM_STORAGE_GIGABYTES`). Every account, with Premium too, may be given
`downloadDailyGigabytes` (CDK context, default 5, 1..1000; Lambda env `DOWNLOAD_DAILY_GIGABYTES`) of book archives per UTC day; then the
answer is `429 DOWNLOAD_LIMIT_REACHED`. The numbers behind these defaults are in [the economics of Premium](PREMIUM_ECONOMICS_2026-12.md).

**What the log counts.** The apps have no analytics; these events name neither the person nor the book. The book Lambda logs
`catalog_book_added` (`by`), `catalog_place_taken` (`used`, `limit`, `popular`, `last`), `catalog_limit_reached` and `catalog_month_limit_reached`
(`limit`); metric filters turn them into `CatalogPlaceTaken`, `CatalogFirstPlaceTaken`, `CatalogLastPlaceTaken` and `CatalogLimitReached` in
`FLL/Catalog`. The last one counts attempts, not people. The operator Lambda logs `premium_started` (`store`, `places_used`) when a subscription is
first recorded and active, not for a renewal or a changed plan: `PremiumStarted` and `PremiumStartedAtLimit` in `FLL/Operator`. None has an alarm.

**Units and attempts.** A model request costs one unit of the trial, of the Premium month and of the daily limit of all users together; a
[page translation](PARALLEL_TEXT.md#6-backend-route-post-v1page-translations) costs one unit for every three sentences begun and is admitted
only when all of them fit. A precise translation (`POST /v1/precise-translations`) costs 30 units in the same way. Units of a request that fails or has an unknown outcome are given back, so each person also has a number of
requests a UTC day that is never given back: `trialDailyAttempts` (default 150) without Premium and `premiumDailyAttempts` (default 600)
with it (Lambda env `TRIAL_DAILY_ATTEMPTS`, `PREMIUM_DAILY_ATTEMPTS`; counter `attemptday:{UTC day}:{trial key}`, 48 h TTL). The answer
is `429 DAILY_ATTEMPTS_REACHED`; a used-up trial or month answers first, and a repeated request with the same idempotency key is not
a new attempt. Operators have no such cap. Every admitted request logs `{"event": "model_admitted", "plan": "trial|premium|operator",
"units": n}`; the sums per plan over a day feed the alarms `TrialUnitsAlarm` and `PremiumUnitsAlarm`, which fire at 80% of
`trialDailyLimit` and `premiumDailyLimit`, before everyone gets `429 ADMISSION_UNAVAILABLE`. The alarm counts the last 24 hours, the limit a
UTC day, so the alarm can come a little early.

<a id="feedback"></a>
**Feedback.** `POST /v1/feedback` takes `{schema_version: 1, feedback_id: "<client UUID>", text, client: {app_version, os, device, locale}}`
with a text of 1..2000 characters and stores it as `pending`; a retry with the same id and text returns the stored message, the same id with
another text answers `409 IDEMPOTENCY_CONFLICT`. While three messages wait for an answer the reply is `409 FEEDBACK_LIMIT`. `GET /v1/feedback` returns
`{schema_version, pending_limit, items: [{id, text, status, created_at, answer?, answered_at?}]}`, newest first. The answer is written by
[Cloud Control](CLOUD_CONTROL_OBSERVABILITY.md), which sets `answered` and frees the place in one transaction.

**Account deletion.** `DELETE /v1/me` deletes the caller's account and answers `{"deleted": true}`; an operator gets
`409 OPERATOR_ACCOUNT`. It is served by the `BookApi` Lambda of `OperatorAlignment`, so it exists only where alignment is deployed. What is
deleted and what is kept: [accounts](ACCOUNTS.md#deleting-an-account).

**Alignment workers.** At most `bookWorkerLimit` Fargate workers align books at once (CDK context, default 1, 1..10;
Lambda env `BOOK_WORKER_LIMIT`; Cloud Control may set it in the context). It is 1 until the App Store release and 4 after
it (4 × 8 vCPU fill the Fargate quota of 32); see [queue and estimate](CLOUD_BOOK_ALIGNMENT.md#queue-and-estimate) for what the apps show while books wait.

**Question quota.** Sentence questions (`POST /v1/sentence-questions`, kind `question`, see
[PARALLEL_TEXT.md](PARALLEL_TEXT.md#4-backend-route-post-v1sentence-questions)) are model requests like the
others, counted against the daily caps and the trial or the Premium month, and on top each person (operators included) may ask
`questionDailyLimit` of them per UTC day (CDK context, default 30, 1..1000; Lambda env `QUESTION_DAILY_LIMIT`;
Cloud Control may set it in the context). The counter is `askday:{UTC day}:{trial key}` in the request table
(`used`, 48 h TTL), so a new account of the same person shares it. An exhausted quota answers
`429 QUESTION_LIMIT_REACHED` and charges nothing (with the trial or the month used up too, that answer comes first, because it still holds
tomorrow); a question that fails or has an unknown outcome gives its unit
back in the same transaction as the trial refund. The envelope of a question request (POST and both
`GET /v1/requests/...` routes) carries `question_quota: {limit, used, remaining}`; other kinds omit the field.

The model path has no SQS: it makes one OpenAI Responses API POST per key using `gpt-6.1-terra` for operators and `trialModel` for users,
`reasoning.effort: none`, `store: false`, strict JSON Schema and a 2048-token output cap. The server
chooses the model and owns the prompts (`TranslationPrompts`): translation, precise translation, word explanation, listening,
sentence question and page translation bodies (`POST /v1/context-analyses`, `/v1/precise-translations`, `/v1/word-explanations`, `/v1/listening-choices`,
`/v1/sentence-questions`, `/v1/page-translations`) carry no `model` or `reasoning_effort`, and a body that sends them is rejected. Exam assessments keep their contract's settings.
A precise translation has the body, prompt and answer of a context analysis and runs for everyone on `gpt-6.1-sol` with effort `low`
([why](TRANSLATION_MODEL_BENCHMARK.md)), on the fallback key too, so the project of that key needs access to the model.
The server also validates the returned JSON against the existing contract. A configurable 18-second HTTP
timeout fits within the 28-second Lambda/30-second integration. A timeout or 5xx is an unknown outcome and is never retried; a known provider
rejection or invalid output fails the operation.

**Fallback key.** When the primary key is refused (401/403), its project is out of credits or budget
(429 `insufficient_quota`), rate limited (other 429) or the model is unavailable (404/`model_not_found`),
the request is repeated once on `fallback_api_key` with `fallback_model` (default `gpt-6-luna`, the cheapest
model, at its cheapest reasoning effort). These failures are refusals, so the provider did no work and the
retry cannot duplicate it. Put the fallback key in another OpenAI project so its budget and limits are
independent. Without `fallback_api_key` the request simply fails as before.

<a id="capacity"></a>
**Capacity.** One API stage and one Lambda serve all users. A request over a limit is refused before the handler, without an error code,
and charges nothing.

| Limit | Value | Over it | Alarm at 80% |
|---|---|---|---|
| requests per second, all routes (`OperatorHttpApi.Rate`) | 20, burst 40 | `429` | `RequestRateAlarm`: 960 requests in a minute |
| requests handled at once (`OperatorHandler.Concurrency`) | 20 | `503` | `ConcurrencyAlarm`: 16 at once |

The values are sized for 100 daily users, an estimate and not a measurement. In the peak hour about 30 of them read at once. Each asks the model about
twice a minute, which is 1 request per second; opening the app costs a few more, and loading the whole catalog about 16. That gives 1 to 2 requests per
second on average and about 5 in the busiest second. A model request takes 1 second, at worst 3 (measured on 2026-12-25), so that second needs 5 to 15 requests
handled at once. Before 2026-12-25 the limits were 2 per second and 2 at once, and five parallel translations were mostly refused.

All free users count against one daily counter, so requests of the same instant collide there and DynamoDB cancels one of the writes. `OperatorRepository`
tries it again up to 8 times within 2.4 seconds; only after that the answer is `429 ADMISSION_UNAVAILABLE`, the same as for a full day.

This function and the catalog API (`BooksApi`) have 1024 MB although the code needs about 110 to 160: the processor share grows with the memory, and at 256 MB a new instance took 4 to 4.5 seconds for its
first request (now about 1 second, both without the model's time; measured on production on 2026-12-25). For the same reason the package is compiled ahead of time (ReadyToRun, set in `ForeignLanguageLearner.PrivateCloud.csproj`), which cut the processor time of
the first request by about 30% in a local measurement. SnapStart does not support the OS-only runtime this function uses. A request averages 1.1 seconds, so
1000 requests a day cost about 35,000 GB-seconds a month, about $0.60 without the free tier.

The rate alarm sees the average of a minute; a shorter spike shows as `429` in the access log. The concurrency alarm sees every peak.
The project may run 400 Lambda requests at once in total, so both values can grow about tenfold without a request to AWS. Next in line is the
rate limit of the OpenAI project (`ProviderRateLimitAlarm`).

**Provider alarms.** Every failed attempt and every fallback answer is logged as a CloudWatch embedded
metric in namespace `FLL/Inference` (`ProviderFailure` by `Service`+`Reason` and `Service`+`Slot`,
`FallbackServed` by `Service`; `Service` is `operator` or `translation`). Alarms on the stack's topic fire on
any `unauthorized`, `quota_exhausted`, `model_unavailable` or `credential_unavailable` failure, on 5
`rate_limited` failures in 5 minutes, on any failure of the fallback key and on any request served by it.
A refused key also drops the cached credential, so a rotated secret is read on the next request.

<a id="daily-model-check"></a>
**Daily model check.** These alarms need a request to fail first. The Lambda `ModelCheck` runs every day at 06:00 UTC without one: it lists
the models of each key (`GET /v1/models`, no tokens spent) and looks up the operators' model, `trialModel` and `gpt-6.1-sol` on the primary key and
`fallback_model` on the fallback key. A refused key, an unreadable secret or a missing model raises the provider alarm of the same reason,
each day until it is fixed. OpenAI announces the shutdown of a generally available model at least six months ahead in the field `shutdown_date`:

| Alarm | Fires when |
|---|---|
| `ModelRetiringAlarm` | a configured model shuts down within 90 days |
| `ModelRetiringSoonAlarm` | the same within 30 days |
| `ModelCheckSilentAlarm` | the check has not passed for two days: it does not run, or a key or a model fails |

The model and the date are in the log group `ModelCheckLogs` (kept a month), event `model_checked`. Its `dated_models` counts all models of
the key with a shutdown date: 0 means OpenAI reports no dates to this key, and then only the
[deprecations page](https://developers.openai.com/api/docs/deprecations) warns ahead. The check does not generate text, so it does not see exhausted
credits or a bad prompt; `live-test backend` does. To run the check at once, invoke the function; it answers `{"passed": true}`:

```sh
aws lambda invoke --region eu-north-1 --function-name MODEL_CHECK_FUNCTION_NAME /dev/stdout
```

The server keys are loaded lazily from a JSON secret
(`{"api_key":"PRIMARY_KEY","fallback_api_key":"SPARE_KEY","fallback_model":"gpt-6-luna"}`; only `api_key` is required),
cached only in the warm handler process and never fetched by health, login or audio routes.
Only the translation API handler receives read permission for that exact secret. With a
customer-managed KMS key, grant that handler decrypt permission separately before deployment;
the default setup uses the Secrets Manager AWS-managed key. Paid work has a configurable daily
admission cap (default 50, max 1000) and Lambda concurrency 2. API throttling applies to all routes.

Requests require a canonical UUID `Idempotency-Key`. A DynamoDB transaction records the key and
daily admission before model submission. POST returns 200 for known success or 202 with state for
unfinished/failed/unknown work. GET `/v1/requests/{id}` and `/v1/requests/by-key/{key}` recover it.
Repeated identical requests reuse that record; different payloads conflict. A running request older
than 30 seconds is reported as `outcome_unknown`, never re-executed. Result/idempotency lifetime is
24 hours, enforced by the API as well as asynchronous TTL; do not reuse keys after that horizon.
No source excerpt is stored. Results are temporary and excluded from table backups. Request IDs,
latency, token counts and error categories are logged, not text/results/passwords/tokens.

The source language contract remains en/fr/es/de/it/pl → Russian; choosing a model that supports
Russian → Polish does not itself add that direction to the application contract. This is a backend
release. The app's account sign-in (Settings → Account → Sign in with Google) is this pool's sign-in; an account in
the `operator` group gets the whole built-in library. It does not connect the translation/audio UI to the
operator backend.

## Before preparation

1. Merge the implementation PR and wait for successful main CI and its automatic annotated
   `v<backend/VERSION>-backend.<CI run number>` tag (for example `v0.0.1-backend.123`). Older tags such as `backend-199-df7dc61bfc31` do not contain this assembly;
   the dashboard explains/filter them in operator mode. Do not manually create a release tag:
   the dashboard also asks GitHub for the successful main CI run behind the tag, so a hand-made tag does not open it.
2. Confirm the project Region in AWS Settings → View all projects → Overview → Additional Info.
   The configured SDK Region is Stockholm. Check spend status in AWS Settings → Billing.
3. Prepare CDK infrastructure once if the readiness check reports no `CDKToolkit`. This creates
   deployment roles and asset stores, so inspect its template/IAM permissions before running it:

   ```sh
   cd infra/alignment
   npm ci --ignore-scripts
   CDK_BOOTSTRAP_BINARY="$PWD/node_modules/.bin/cdk"
   CDK_BOOTSTRAP_WORKDIR="$(mktemp -d)"
   (
     cd "$CDK_BOOTSTRAP_WORKDIR"
     AWS_PROFILE=fll-control "$CDK_BOOTSTRAP_BINARY" bootstrap aws://YOUR_PROJECT_ID/eu-north-1 \
       --cloudformation-execution-policies arn:aws:iam::aws:policy/AdministratorAccess \
       --no-bootstrap-customer-key --termination-protection
   )
   rmdir "$CDK_BOOTSTRAP_WORKDIR"
   ```

   Use a neutral working directory: running bootstrap from this app directory may synthesize the
   default alignment application and fail on missing worker-image context before bootstrap begins.
   The default bootstrap includes a CloudFormation execution role with AdministratorAccess, plus
   deployment/publishing/lookup roles and private asset stores. Review `cdk bootstrap --show-template`
   and obtain explicit authorization for this persistent privileged IAM change before running it.
   Trust only the current project, use the selected Region, and retain the toolkit for deployment.
   The panel does not bootstrap or grant itself permissions. No bootstrap/deployment is performed
   by opening it or checking readiness. Prepare/deploy still use the explicit named SDK profile.
4. For audio, obtain an immutable ECR worker digest. Build from
   the chosen verified source revision using the existing Dockerfile and helper:

   ```sh
   dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- alignment-image \
     --base-image python@sha256:REVIEWED_BASE_DIGEST \
     --ffmpeg-version REVIEWED_DEBIAN_VERSION \
     --model-sha256 REVIEWED_WHISPER_BASE_SHA256 \
     --model-url https://openaipublic.azureedge.net/main/whisper/models/REVIEWED_WHISPER_BASE_SHA256/base.pt \
     --output /absolute/path/to/new-image-provenance.json
   ```

   Supply real immutable values. The command builds Linux/amd64 locally; it does not publish by
   default. `--publish --create-repository` explicitly creates a private immutable-tag ECR repository
   if absent and uploads the image, using temporary Docker authentication. This incurs AWS image
   storage usage. The helper does not create runtime/service roles or deploy the API. Docker context
   excludes local state/credentials; never add them to the build context.

   The provenance file proves build identity, not acoustic quality. A manual benchmark
   report is no longer required by Cloud Control or CDK. Runtime/memory/cost measurement
   and quality acceptance in CI are deferred in knowledgebase/DEFERRED_DECISIONS.md.
   Keep the new image's book-queue-v1 and catalog-chapters-v1 compatibility checks.
   Representative long-book quality acceptance remains separate from deployment.

5. In AWS Secrets Manager in **eu-north-1**, store a secret of type **Other type of secret**
   with the key/value `api_key` and your OpenAI project API key, and preferably `fallback_api_key` with a key
   of a second OpenAI project (optional `fallback_model`, default `gpt-6-luna`). Use the Secrets Manager
   AWS-managed encryption key (`aws/secretsmanager`) for this setup, and copy only the complete
   secret ARN into the dashboard's **ARN секрета OpenAI** field (`openaiSecretArn`). Never paste
   the key itself into dashboard settings, source files, deployment context or chat. Disable
   automatic rotation unless you have an actual OpenAI key rotation integration; replace/revoke
   keys manually and recycle warm handlers when rotating the cached credential.
   A metadata-only readiness check proves that the secret has an active version, not that its
   JSON/key, OpenAI billing, model access or rate limit work. Run
   `live-test backend` ([live testing](LIVE_TESTING.md)) after publication and after every change of the key. Existing deployed Bedrock releases keep their original
   behavior until a new verified release is deployed; old unknown requests are never resubmitted.

## Publish from the dashboard

1. Start `dotnet run --project tools/cloud_control/dotnet/ForeignLanguageLearner.CloudControl` and open http://127.0.0.1:8767.
2. In **Настройка**, enter the project ID/profile, the Google OAuth web client
   ID and its secret ARN (see below), daily model limit and OpenAI secret ARN. Keep audio enabled and provide the
   ECR repository and sha256 digest.
3. Save, then **Версии и деплой → Проверить готовность**. It reads AWS identity, CDKToolkit, Secrets Manager
   secret/version metadata, image existence and worker compatibility; it does not invoke models, publish images
   or provision infrastructure. Missing artifacts are explicit failures, not dummy defaults.
4. **Получить теги**, select a compatible verified release and **Подготовить план**. The panel archives
   that exact source, builds hash-locked Linux dependencies, synthesizes both
   stacks, verifies the expected account/region and JWT routes, and runs a non-mutating diff.
5. Review IAM/resource changes and **Развернуть** with the existing project/tag confirmation. Plans
   expire after one hour and cannot be reused/edited. Configuration, source artifacts or AWS baseline
   changes require a fresh plan. This does not create your user or subscribe an email to SNS.

Existing installed stacks cannot be silently excluded by changing the audio option.

## Google OAuth client for the operator pool

Cognito signs in to Google as a server, so it needs a Google OAuth client of type **Web application**
(the app itself has no Google client of its own). In Google Cloud Console → APIs & Services
→ Credentials create it with the authorized redirect URI
`https://fll-operator-ACCOUNT_ID.auth.eu-north-1.amazoncognito.com/oauth2/idpresponse` (the domain
prefix defaults to `fll-operator-<account>`; context `operatorLoginDomainPrefix` overrides it). While
the consent screen is in Testing, add the operator's Google account as a test user. Store the client
secret in Secrets Manager as JSON `{"client_secret": "..."}`, for example with `aws secretsmanager
create-secret --name fll/operator/google-oauth --secret-string file://...`, and enter only the ARN in
the panel. Only Cognito uses Google's tokens, at sign-in; sessions then run on Cognito's own 365-day
refresh token, so Google's 7-day refresh-token limit for Testing apps does not apply.

## Sign in with Apple for the operator pool

Needs the paid Apple Developer team. In Certificates, Identifiers & Profiles:

1. **App ID** `com.rubleuskia.foreignlanguagelearner`: enable the capability Sign in with Apple as a primary App ID.
2. **Services ID**, for example `com.rubleuskia.foreignlanguagelearner.login`: enable Sign in with Apple, choose that App ID, and set
   the domain `fll-operator-ACCOUNT_ID.auth.eu-north-1.amazoncognito.com` and the return URL
   `https://fll-operator-ACCOUNT_ID.auth.eu-north-1.amazoncognito.com/oauth2/idpresponse`.
3. **Key** with Sign in with Apple for that App ID. Apple lets you download the `.p8` file once.

Store the key in Secrets Manager in the project's Region as JSON `{"private_key": "<content of the .p8 file, line breaks as \n>"}`, never
in Git. Then add four settings to `context` in the Cloud Control configuration file and deploy the operator stack:

| Setting | Value |
|---|---|
| `appleSignInSecretArn` | complete ARN of the secret; turns the provider on |
| `appleSignInServicesId` | the Services ID, not the bundle ID |
| `appleSignInTeamId` | Team ID, 10 characters |
| `appleSignInKeyId` | Key ID, 10 characters |

Cognito makes Apple's client secret from the key by itself. A new key value under the same ARN reaches Cognito only when the provider
changes in a deployment, which a new `appleSignInKeyId` causes. Removing the settings removes the provider at the next deployment.

## Create and exercise the operator

After deployment, the overview displays API URL, Cognito pool/client IDs, the hosted login URL, the
operator group, model and SNS topic. Sign in once with the operator's Google account (Settings → Account in the app, or the helper below); the
new pool user has no role yet, so the app treats it as an ordinary account. Then grant the role:

```sh
aws cognito-idp admin-add-user-to-group --region eu-north-1 --user-pool-id POOL_ID_FROM_OUTPUT \
  --username google_GOOGLE_SUBJECT --group-name operator
```

The username is listed in Cognito → the displayed User Pool → Users. Sign in again (the app reads the group from the
next token, at the latest within 15 minutes). To revoke the role,
remove the user from the group (`admin-remove-user-from-group`).

The local helper opens Google's sign-in in the browser, receives the code on
`http://localhost:53180/callback` and writes a new mode-600 file. Nothing is typed into the terminal
and no ID token is stored. Prefer an operator session, so Cloud Control signs in once a year:

```sh
dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- operator-login \
  --client-id CLIENT_ID_FROM_OUTPUT --login-url LOGIN_URL_FROM_OUTPUT \
  --session-output /absolute/private/path/operator-session.json
```

The session file holds only the client ID, the hosted login URL and the refresh token (valid 365 days,
`RefreshTokenValidity` in `OperatorStack`). Cloud Control exchanges it for a 15-minute access token when tests run and keeps
that token in memory only. `--output /absolute/private/path/new-access-token.txt` instead saves one
15-minute access token, as before.

Set the file in dashboard **Настройка → Файл access token для проверки API**. When the session
expires or is revoked (token revocation, user removed), tests fail with the OAuth error: re-run
the helper with a new filename. Treat the session file as a credential for the operator account,
including paid model calls. Basic checks cover protected routes/profile, invalid input
and unknown-key access without model spend. The explicit inference suite performs at most two new
paid model calls, validates the existing JSON contracts and same-key replay, and persists keys before
POST. An interrupted run never automatically resubmits. Audio acceptance separately exercises real
upload/start/result/cancel/expiry; merely checking JWT rejection is not audio quality validation.

Subscribe the operator's chosen destination to the output SNS topic (`AlarmTopicArn`) and confirm the subscription from the message
that arrives; without a confirmed subscription every alarm fires unseen, as they did until 2026-12-25. Exercise an alarm and verify delivery:

```sh
aws sns subscribe --region eu-north-1 --topic-arn ALARM_TOPIC_ARN --protocol email --notification-endpoint YOUR_EMAIL
```

**After every deployment** invoke the [daily model check](#daily-model-check) and run `live-test backend` ([live testing](LIVE_TESTING.md)).
The deployment is finished only when both pass. After the first deployment of the check `ModelCheckSilentAlarm` fires until it has run once.
 Logs retain one week. Retained Cognito/table/bucket resources
and image storage persist until explicitly cleaned up; keep them while using the service and decide
on cleanup when retiring it. Deployment is not an automatic cleanup or restoration procedure.

## Local verification

```sh
dotnet test tools/cloud_control/dotnet/ForeignLanguageLearner.CloudControl.Tests
dotnet test infra/dotnet/ForeignLanguageLearner.Infrastructure.Tests
```

Tests use fake/local AWS, including actual local DynamoDB for transaction concurrency; no cloud
resources or paid inference are created. The infrastructure assertions include all operator and
audio routes, no Apple/SQS dependency, scoped OpenAI secret permission and benchmark rejection.
