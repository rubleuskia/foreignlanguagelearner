---
title: "Operator publication implementation"
date: 2026-11-09
status: accepted
---

# Operator publication implementation

Implement the first stage as separate Operator/OperatorAlignment stacks selected explicitly in the
local control panel; never infer it from incomplete Apple configuration or reinterpret an older tag.
Preparation archives only a verified main CI release, builds an Apple-free hash-locked asset, freezes
actual Stockholm AZ metadata, verifies templates/JWT boundaries and preserves the existing reviewed,
expiring, single-use deployment plan. Stage/membership changes cannot omit already installed stacks.

Use a console-created named Cognito operator with password/SRP auth and no signup/OAuth redirect or
implicit flow. Require gateway JWT issuer/client/access token/scope and a live matching GetUser;
permanently pin the subject on first valid login so recreating the username cannot adopt old data.
Native password UI is outside this backend release; a local helper completes the initial challenge
and saves only an expiring access token in an exclusive mode-600 file for real API tests.

Use one regional Qwen3 Converse submission with an 18-second read timeout, 2048-token output cap,
no SDK retries and a 28-second Lambda. DynamoDB atomically admits the daily request and records its
idempotency boundary first. A known result is replayed; a late running/uncertain request remains
unknown and is never automatically re-submitted. Enforce 24-hour result/key lifetime and omit source
text and backups. Provider JSON is server-validated: Bedrock's potentially 90-second first-schema
compilation is incompatible with this synchronous HTTP API and is not enabled in this path. Do not
repair malformed output with another paid call. Monthly subscription accounting stays in stage two.

Reuse the alignment service through a per-invocation operator adapter, not by mutating a shared
Lambda global or exposing an anonymous creation route. Keep the image-matched actual measurement
gate and all admission/cancellation/expiry controls. Real readiness inspects identity, bootstrap,
model-access metadata, ECR image and measurement report; it never provisions roles, publishes an
image, or claims that metadata authorization proves successful inference. Worker publishing is an
explicit helper action; temporary Docker credentials and a narrow context exclude local secrets.
