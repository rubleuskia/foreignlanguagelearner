# Cloud rollout

Updated: 2026-12-21. Status: operator backend deployed; the shared account backend (PR #148) serves app users.

The earlier Apple-first subscription backend (Billing, Translation and paid alignment stacks) was
never deployed and has been removed from the code. The dashboard deploys only the operator assembly.
See the [operator publication guide](OPERATOR_CLOUD.md) for implemented contracts and remaining prerequisites.

## Stage 1 — private operator backend

One manually provisioned application user can use translations, word explanations and audio/text
alignment without Apple registration, products, purchase verification or paid allowances.
All Regional resources stay in eu-north-1. This is application access, not AWS administrator access.

| Component | Infrastructure | Responsibility |
|---|---|---|
| Login | Cognito User Pool and public native app client | Username/password login, access/refresh tokens; self-registration disabled. Operator manually creates the sole user in the AWS console and completes initial password setup. |
| API | API Gateway HTTP API with JWT authorizer | Authenticate service routes, rate-limit traffic; validate access-token scope, audience and issuer. Handlers enforce the configured operator subject; another valid pool user is not automatically an operator. |
| Translations and explanations | Python Lambda calling a configured model provider directly | Validate bounded text input, execute one model call and validate structured JSON output. No SQS, stream dispatcher or inference maintenance queue on this path. |
| Request records | Small DynamoDB table with expiry | Record idempotency key, input fingerprint, submission state and bounded result. Persist the submission boundary before calling the model; return the known result on replay. An unknown outcome does not trigger automatic paid resubmission. No monthly allowance accounting. |
| Alignment API | Python Lambda behind the same JWT authorizer | Create jobs, issue scoped temporary upload/download URLs, start, inspect and cancel jobs. No anonymous creation route. |
| Alignment files/state | Private S3 and DynamoDB | Temporary audio/TXT, subtitles and diagnostics; job state, admission/concurrency counters and expiry. Files transfer directly to S3 through signed URLs. |
| Alignment compute | Step Functions Standard, ECS Fargate CPU worker, ECR image, VPC | Run the long audio job once, finalize outputs, handle timeout/cancellation and reconcile interrupted jobs. No always-running worker or NAT gateway is required by the existing design. |
| Monitoring | CloudWatch Logs/metrics/alarms and SNS | API failures/latency, Lambda errors/throttles, model failures/latency/token counts and alignment failures/timeouts; an explicitly subscribed operator receives alerts. Never log passwords, tokens, model keys or source text/results. |

### Authentication boundary

The password goes to Cognito over TLS at sign-in; subsequent API calls carry an access token.
API Gateway does not store or verify a custom password on every API request. The operator has
access to every stage-one feature and its data, but runtime Lambda/task roles retain only their
necessary AWS permissions. Use a stable configured Cognito subject for operator authorization.
Token refresh, expiry, first-login password challenge and sign-out must be covered in the client.
Manually created users beyond that subject must be denied by handlers.

### Direct model request and time limits

The target path is client → API Gateway → Lambda → model → JSON response. HTTP APIs have a fixed
30-second maximum integration timeout. Use an end-to-end budget below that limit (initial target:
25 seconds total), bounded model output and no automatic retry of a submitted inference.
The existing OpenAI provider's 45-second network timeout cannot be reused unchanged.

An idempotency record protects against repeated paid submission after client disconnect. Return
completed results by request ID/key; an in-progress or outcome-unknown operation must not cause a
second call.
If measured latency cannot fit, explicitly revise the API transport/job contract rather than
silently keeping a 45-second call behind a 30-second gateway. SQS is not part of the initial target.

A single external model call does not require a queue. Long alignment work still uses an
asynchronous job API because it cannot finish within one HTTP request.

### Selected provider and model

The operator switched stage one to OpenAI API on 2026-11-11 after the project showed zero
model-specific Bedrock inference quotas in eu-north-1. Use the same default as the iOS app:
`gpt-6.1-terra` (users: `gpt-6-luna`), Responses API, no reasoning, strict structured JSON and `store: false`.
The external provider receives only the bounded excerpt/context; AWS resources stay in Stockholm.
The server owns its OpenAI project credential and billing, stored in a selected-project/Region
Secrets Manager secret as `{"api_key":"..."}`. Grant only the translation API handler read access.
This is separate from the app's personal Keychain credential. Model choice and prompt overrides
on the personal-key iOS path do not automatically change server policy.

Keep the synchronous one-submission path, 2048-token cap, 18-second HTTP timeout, server output
validation, daily admission limit and uncertain-outcome/idempotency handling. No Bedrock quota,
model access or cross-Region inference profile is required by the new assembly. Audio and Cognito
retain their existing boundaries.

This changes the next deployable release, not the already installed Bedrock release. A new
verified main CI tag and dashboard plan/deployment are required, followed by separately authorized
bounded OpenAI acceptance. Catalogue presence, secret metadata and mocked tests do not prove
live model access or translation quality.

### Implementation order and acceptance

1. Keep a separate stage-one CDK assembly/configuration and dashboard status. Preparation requires
   no Apple IDs, secrets, products or benefit policy. Preserve verified-main-tag preparation/deployment and reviewable plans for the new assembly.
2. Provision Cognito and protected API. Operator creates the user manually. Verify login, refresh,
   invalid/expired token rejection and rejection of a different authenticated subject.
3. Adapt translations/explanations to direct requests and minimal request records. Validate the
   provider, schema, deadline, repeated-key recovery and disconnect/unknown-outcome behavior.
4. Adapt alignment to operator authorization without paid-service dependencies. Build and publish
   the immutable worker image; measure actual runtime/memory/cost and reviewed Polish quality for the first-stage 300-second pilot before
   enabling real jobs. Verify upload/start/result/cancel/expiry and interruption recovery.
5. Connect alarms and operator notifications, configure retention and cost/concurrency bounds,
   run live smoke and explicitly bounded inference/audio acceptance, and connect the native client.

Global rate/concurrency/cost controls remain in stage one despite the absence of per-account
quotas. Stage one is complete only when the operator can sign in, translate/explain and align real
audio, inspect diagnostics and receive an exercised monitoring notification. Deployment alone is
not acceptance. Keep created resources for use; cleanup remains an explicit operator choice.

## Stage 2 — paid service (written, not deployed)

Public accounts go through the shared account backend on the operator stack. Premium is sold there as an App Store or Google Play subscription:
purchase verification, notifications and entitlements are in the operator Lambda and stay off until `appleApiSecretArn` or `googlePlaySecretArn` is set.
See [purchases](PURCHASES.md). Refund support rules are still open.

Keep the privileged operator identity separate from ordinary customers. Paid-service changes must
not expose operator data or require destructive replacement of stage-one files or request history.

## References

- [HTTP API quotas: fixed 30-second timeout](https://docs.aws.amazon.com/apigateway/latest/developerguide/http-api-quotas.html)
- [Bedrock model catalogue](https://docs.aws.amazon.com/bedrock/latest/userguide/models-supported.html)
- [Bedrock model access prerequisites](https://docs.aws.amazon.com/bedrock/latest/userguide/model-access.html)
- [Bedrock structured outputs](https://docs.aws.amazon.com/bedrock/latest/userguide/structured-output.html)
- [Services and single-Region constraints for this AWS experience](https://docs.aws.amazon.com/accounts/latest/reference/supported-services-sign-up-new.html)

- [Qwen multilingual language list](https://qwenlm.github.io/blog/qwen3/)
- [Selected model card](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-qwen-qwen3-235b-a22b-2507.html)
- [Stockholm price list](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonBedrock/current/eu-north-1/index.json)
