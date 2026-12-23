---
title: ".NET solution and local exam speech inference"
date: 2026-12-17
status: accepted
---

# .NET solution and local exam speech inference

Use the root solution and .NET 11 SDK for backend, infrastructure, tools and tests.
Keep Stable-ts/PyTorch for local forced alignment and the rough exam transcription
that produces word timestamps for anchor search. The C# exam transcriber owns
process invocation, batch coordination, validation, provenance, retries and
artifact publication. Both recognition modes use the same local inference module.
Keep the existing source-bound artifact and cache formats.

The exam web stack retains its construct paths, logical IDs and regional configuration.
Verify the C# synthesis against the corresponding TypeScript template before
switching the stack entry point.
