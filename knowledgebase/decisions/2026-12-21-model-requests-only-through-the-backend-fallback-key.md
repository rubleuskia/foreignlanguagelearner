---
title: "Model requests only through the backend; fallback key and provider alarms"
date: 2026-12-21
status: accepted
---

# Model requests only through the backend; fallback key and provider alarms

The app is to ship no OpenAI key path and no prompts: personal-key (BYOK) mode, the client model/reasoning
choice and prompt overrides go (app change in a follow-up). The backend chooses the model (`gpt-5-mini`, minimal reasoning) and owns every
prompt, including listening answer choices. Prompts can change without an app release and are not readable from
the app binary. Translation bodies that name a model are rejected rather than ignored, so a stale client fails
visibly. Exam assessments are out of scope and keep their contract's settings.

The provider secret may hold a second key, `fallback_api_key`, ideally from another OpenAI project, and
`fallback_model` (default `gpt-5-nano`, the cheapest supported model). A request is repeated once on it only
when the primary was refused before doing work: 401/403, 429 (quota or rate limit) or an unavailable model.
5xx and timeouts stay unknown outcomes and are never repeated, and invalid output is not retried, so the
fallback never duplicates paid work. Every failed attempt and fallback answer is a CloudWatch embedded metric
in `FLL/Inference` (no metric filters or extra IAM), with alarms on the existing topics: any key, quota, model
or secret failure, sustained rate limiting, any fallback failure and any fallback answer (degraded quality).
