---
title: "Private operator backend before Apple subscriptions"
date: 2026-11-09
status: accepted
---

# Private operator backend before Apple subscriptions

Supersede the Apple-first rollout order with [two stages](../../docs/CLOUD_ROLLOUT.md). Stage one targets
a single manually created Cognito username/password operator, JWT-protected API Gateway routes,
direct translation/explanation calls, authenticated audio alignment and real monitoring. The
operator may use all application features; this does not grant administrator AWS runtime permissions.
Enforce the configured subject so adding another pool user cannot grant operator access.

Remove SQS from the planned stage-one inference path; keep minimal durable idempotency/result
records and no automatic paid resubmission after unknown outcomes. Fit direct execution below the
HTTP API's 30-second limit; the existing 45-second provider timeout must change. Long alignment
continues through Step Functions/Fargate, private S3 and DynamoDB, with image/measurement gates.
Retain global cost/concurrency controls without subscription quotas.

Stage two adds Apple, purchases, webhooks, customer ownership/isolation, entitlement/allowance
accounting and paid-service recovery. Explicitly migrate ownership and keep operator authority
separate. Existing subscription assemblies remain unchanged until stage-one implementation; this
decision does not claim deployment. The operator subsequently selected Bedrock and the stage-one
default is Qwen3 235B A22B Instruct 2507 (`qwen.qwen3-235b-a22b-2507-v1:0`) with regional Converse
in eu-north-1. Polish/Russian language support, structured JSON and regional on-demand availability
motivate this choice; measured task quality/latency remain unverified. Read-only access checks pass,
but the first Converse attempt was rejected while AWS verifies the project. Verify schema, language,
latency and cost after that clears; do not use EU/global routing to bypass this condition.
