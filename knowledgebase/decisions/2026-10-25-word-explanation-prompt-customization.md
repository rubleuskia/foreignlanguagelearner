---
title: "Word explanation prompt customization"
date: 2026-10-25
status: accepted
---

# Word explanation prompt customization

The detailed Meaning in context request has its own Settings editor, with explicit Save and Reset to Default, trimmed nonempty input and the existing 8,000 UTF-16-unit prompt limit. Store overrides locally and read the effective prompt at the beginning of each request; the same snapshot goes into the request and cache key. Prompt version v2 invalidates the previous default results. Existing displayed explanations remain until a new request is made.

The default requests 1–2 complete, natural sentences (aiming for 8–20 words each) and full translations. Each demonstrates the same word sense in an independent everyday situation, without quoting, paraphrasing, continuing or retelling the source or reusing its characters, events or distinctive details. Each example also differs from the other. Editable teaching instructions are followed by mandatory input-as-data and structured-response rules; the strict JSON schema remains fixed.
