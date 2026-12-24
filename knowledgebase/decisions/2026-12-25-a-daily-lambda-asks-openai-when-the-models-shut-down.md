---
title: "A daily Lambda asks OpenAI when the configured models shut down"
date: 2026-12-25
status: accepted
---

# A daily Lambda asks OpenAI when the configured models shut down

OpenAI announced the shutdown of `gpt-5-nano` and `gpt-5-mini` on 2026-06-11 and did it on 2026-12-11. The project noticed on 2026-12-24. The
provider alarms count failed requests, so they are silent without traffic and can never warn ahead.

A scheduled Lambda in the operator stack lists the models of each key once a day and compares `shutdown_date` with today. It runs next to the
backend because the model names, the keys and the alarm topic are there; the check always covers what is deployed.

Alternatives:

- **A scheduled GitHub Actions job.** It needs a copy of the OpenAI key outside AWS and checks the repository's defaults, not the deployment.
- **Parsing the deprecations page.** Needs no key, but breaks silently when the page changes. It stays the manual source if the field is missing.
- **A daily real request.** It would also see exhausted credits, but costs money and says nothing about the future. `live-test backend` does
  this after each deployment.

Users' model and the fallback model stay the same `gpt-6-luna`
([decision](2026-12-24-gpt-6-luna-for-users-gpt-6-1-terra-for-operators.md)), so a shutdown still hits both keys; the check makes up for that with
an early warning. How it works: [the operator guide](../../docs/OPERATOR_CLOUD.md#daily-model-check).
