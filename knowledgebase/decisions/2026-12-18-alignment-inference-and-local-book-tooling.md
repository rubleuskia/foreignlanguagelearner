---
title: "Alignment inference and local book tooling"
date: 2026-12-18
status: accepted
---

# Alignment inference and local book tooling

A single warm Stable-ts process accepts source text and audio paths and returns
raw alignment over a private subprocess channel. .NET owns word/cue validation,
subtitle exports, review status, fingerprints, batches, EPUB extraction, word
sidecars and archive writes. New batch fingerprints use core version 3 to
prevent unsafe reuse of reports from the previous orchestration pipeline.
Use C# for CI test-shard planning, simulator lifecycle and signing-profile
validation. Retain the frontend source and its release configuration outside
the server solution.
