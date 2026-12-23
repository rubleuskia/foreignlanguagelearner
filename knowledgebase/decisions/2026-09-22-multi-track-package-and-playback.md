---
title: "Multi-track package and playback"
date: 2026-09-22
status: accepted
---

# Multi-track package and playback

Book package v1 is a strict root `manifest.json` plus one UTF-8 TXT and 1–100 referenced audio tracks, with optional manifest-linked per-track SRT/VTT. Unknown fields and unreferenced strict-package files are rejected. Raw ZIP imports use natural path ordering only as an editable preview suggestion; SRT/VTT files in raw archives are never linked by filename similarity.

Sequential book playback owns one single-file player. Cross-track seeks, automatic transitions, and end notifications are guarded by a book generation plus track identity. The selected rate and explicit play intent survive file replacement, while pause during a pending seek prevents late completion from restarting audio. Track decode errors stop on the named track and remain retryable.
