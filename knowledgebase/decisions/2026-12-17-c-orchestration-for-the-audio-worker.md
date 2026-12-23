---
title: "C# orchestration for the audio worker"
date: 2026-12-17
status: accepted
---

# C# orchestration for the audio worker

Use the self-contained Linux x86_64 .NET executable as the image entrypoint.
It dispatches book queue jobs, individual alignment attempts and benchmark
measurements. Prepare and validate audio, call Stable-ts through the local
aligner, and manage job state, output versions and catalog publication in C#.
Use the image's pinned base checkpoint. Keep the two worker contract labels
bound to the actual executable and startup command during release preparation.
Benchmark tasks run the image's bundled measurement code and fetch the hashed
audio and transcript from the dedicated evidence bucket.
