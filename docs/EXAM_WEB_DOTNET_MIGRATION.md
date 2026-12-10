# Exam website and .NET migration: implementation checkpoint

This document describes work in progress. The test website is **not deployed**;
the .NET AWS host and store have not yet been compiled or verified against AWS.
The web renderer and IndexedDB require browser acceptance. Do not publish this
checkpoint or route iOS traffic to it.

## Decisions

- First website: exams, attempts and results, free after email/password sign-in.
  Apple sign-in is deferred.
- The new API uses .NET 10; Python may remain where a component depends on
  Python libraries, such as audio/ML processing. The other existing server
  modules still need to be migrated and verified.
- A separate test stack, Cognito pool, DynamoDB table and versioned S3 bucket
  prevent the test site from changing the current operator environment.
- A browser signs in through Cognito hosted login using authorization code and
  PKCE. API requests use an access token; the browser keeps it in memory.
- The existing authoring preview loads private answer keys and must not be used
  as the hosted student application. The .NET student projection is allowlisted.

## Boundaries still to close

1. Restore the NuGet dependencies for `ForeignLanguageLearner.Exams.Aws`, build
   and test the DynamoDB/S3 adapter and authentication host. The assistant's
   restricted environment currently cannot reach `api.nuget.org`.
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

## Test infrastructure

The CDK entry point is `infra/alignment/bin/exam-web.ts`. The stack constrains
regional resources to `eu-north-1`, creates a separate student pool and storage,
uses CloudFront OAC for the website, and requires a JWT on each API route.
Its generated `config.json` contains public endpoint/client identifiers only.
The stack permits self-registration and must remain a test environment until
the acceptance work above is complete.

Restore dependencies and build the Lambda package when NuGet access is available:

```sh
cd /Users/arublevsky/dev/foreignlanguagelearner/.worktrees/dotnet-exam-website/backend/dotnet
dotnet restore ForeignLanguageLearner.Exams.Aws/ForeignLanguageLearner.Exams.Aws.csproj
cd ../..
./scripts/build-exam-web-dotnet.sh
```

The script writes `build/exam-web/exam-web-lambda.zip`. A globally unique Cognito
domain prefix and the zip path are required by the CDK entry point. Do not deploy
until the unverified boundaries above have been addressed. In particular, a
successful CDK synthesis does not verify the package or the live application.

Local checks:

```sh
python3 backend/dotnet/test_projection_parity.py
python3 backend/dotnet/test_http_smoke.py
node --test web/exams/*.test.mjs
cd infra/alignment && npm test
```
