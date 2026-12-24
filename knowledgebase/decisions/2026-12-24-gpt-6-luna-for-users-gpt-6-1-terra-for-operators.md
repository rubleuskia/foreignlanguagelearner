---
title: "GPT-6 Luna serves users, GPT-6.1 Terra serves operators"
date: 2026-12-24
status: accepted
---

# GPT-6 Luna serves users, GPT-6.1 Terra serves operators

OpenAI shut `gpt-5-nano` and `gpt-5-mini` down on 2026-12-11 ([deprecations](https://developers.openai.com/api/docs/deprecations)); every model
request has answered 404 since then. The product owner chose the replacements OpenAI names:

- `gpt-6-luna` for users, free and Premium (`trialModel`), and for the fallback key: $0.10 / $0.50 per million input / output tokens;
- `gpt-6.1-terra` for operators: $1 / $5. Luna for everyone would be ten times cheaper; the better model stays for the few operators.

Both run with reasoning effort `none`, the cheapest, as `minimal` was before. The retired models are removed from the supported list, so a
configuration that names them fails before deployment instead of at the first request.

This changes only the models named in
[the decision about the backend and the fallback key](2026-12-21-model-requests-only-through-the-backend-fallback-key.md); the rest of it stands.
A model shutdown hits both keys at once, so the fallback key does not protect from it.
