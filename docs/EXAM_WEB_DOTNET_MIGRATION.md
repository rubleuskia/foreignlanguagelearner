# Exam website and .NET migration: implementation checkpoint

This document describes work in progress. The .NET AWS host builds and packages
locally. The test website still awaits AWS integration and browser acceptance,
including offline IndexedDB. Production iOS traffic uses the existing backend.

## Decisions

- First website: exams, attempts and results, free after email/password sign-in.
  Apple sign-in is deferred.
- The server modules and tooling now use .NET 11. Python remains in the direct
  Stable-ts and guided alignment inference process and the exam ASR model.
- A separate test stack, Cognito pool, DynamoDB table and versioned S3 bucket
  prevent the test site from changing the current operator environment.
- A browser signs in through Cognito hosted login using authorization code and
  PKCE. API requests use an access token; the browser keeps it in memory.
- The existing authoring preview loads private answer keys and must not be used
  as the hosted student application. The .NET student projection is allowlisted.

## Boundaries still to close

1. Verify the AWS store and authentication host against the test environment.
   The local solution build and exam parity checks run with NuGet Audit enabled.
2. Verify Cognito configuration, API JWT claims, CORS, object checksums, signed
   URLs, optimistic conditional writes and transaction/idempotency behavior in
   an isolated test project before exposing test users to the stack.
3. Populate the isolated catalog with validated external exam packages through
   the existing administrative publication workflow. A newly created stack has
   an empty catalog. Publish only reviewed, authorized material.
4. Finish browser rendering and acceptance for every exam task layout, source
   illustration, listening playback, interruptions, URL refresh, offline drafts,
   deadlines, accessibility and conflict recovery. A local queue alone is not
   proof that IndexedDB or multi-tab behavior is correct.
5. Connect AI assessment and the remaining backend domains. Translation,
   library/catalog, alignment control, billing and account operations have not
   been ported in this checkpoint.
6. Design account linking before moving iOS. The existing operator identity and
   the new student pool issue different `sub` values. Historical attempts cannot
   be silently reassigned based on an email address.

## Admin website (2026-12-19)

The first scope of the website changed: a private admin site at `/admin/` comes before
the student mode (see [the plan](EXAM_ADMIN_WEB_PLAN.md)). The stack now also serves
`web/admin` and `web/shared`, adds the 20 `/v1/admin/*` routes, the `exam-admins` group
checked by the Lambda (`EXAMS_ADMIN_GROUP`) and a `noindex` response header, and turns
self sign-up off. iOS opens exams on the website instead of running them natively, so
the account-linking question in boundary 6 only blocks the future student mode.
None of this has been deployed or verified in AWS.

## Test infrastructure

The C# CDK entry point is `infra/dotnet/cdk.json`. The stack constrains
regional resources to `eu-north-1`, creates a separate student pool and storage,
uses CloudFront OAC for the website, and requires a JWT on each API route.
Its generated `config.json` contains public endpoint/client identifiers only.
Self-registration is off; the only account is the administrator, created manually
(see [EXAM_ADMIN_API.md](EXAM_ADMIN_API.md#развёртывание)). The stack must remain a
test environment until the acceptance work above is complete.

Build the Linux x64 Lambda package from the repository root, then synthesize
locally with the CDK CLI and an explicit student domain prefix:

```sh
dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- package-exam-web
npm ci --prefix infra/alignment
cd infra/dotnet
../alignment/node_modules/.bin/cdk synth --no-lookups -c examWebLambdaZip=../../build/exam-web/exam-web-lambda.zip -c examWebDomainPrefix=fll-exam-test-example
```

The release command writes `build/exam-web/exam-web-lambda.zip`. A globally unique Cognito
domain prefix and the zip path are required by the CDK entry point. Do not deploy
until the unverified boundaries above have been addressed. In particular, a
successful CDK synthesis does not verify the package or the live application.

Local checks:

```sh
dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- test-cloud
node --test web/*/*.test.mjs
```
