---
title: "Resumable training rounds"
date: 2026-10-18
status: accepted
---

# Resumable training rounds

Only level 1 preview cards reveal their answer immediately; levels 2–3 require Check before the preview actions. The translation remains the recall prompt, matching practice mode.

A versioned local UserDefaults checkpoint stores the fixed round IDs, retry order, completed/skipped IDs, counts and presentation token after a successfully saved Right/Wrong answer. Preview-only sessions are not resumed. Completion clears the checkpoint; starting a new round replaces it without reverting earned levels. Restored missing/ineligible entries follow the existing skip path. Word-level changes remain immediate SwiftData saves, independent of closing or completing the round. Training cannot be dismissed by swipe, and Close requires confirmation for an unfinished round with answers. Dictionary and training setup offer continuation across reopening the app.

Progress rows select a level filter, including level 4, in the word list below. Reset restores the separate in-progress and learnt sections.
