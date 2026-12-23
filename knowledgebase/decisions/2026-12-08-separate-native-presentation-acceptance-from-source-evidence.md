---
title: "Separate native presentation acceptance from source evidence and publication"
date: 2026-12-08
status: accepted
---

# Separate native presentation acceptance from source evidence and publication

Original PDFs remain immutable evidence, not the default presentation of active tasks.
Native revisions must preserve complete task-specific content, solved examples, answer
alphabets/capacities, official keys and scores. Crop genuine illustrations from their source
pages and bind them to the corresponding responses; never replace adjacent-task page text
with a single uncurated paragraph and call it complete.

The optional digitizer `--require-native` gate checks structural presentation debt and
compatibility with existing client controls. Passing it does not establish semantic review,
audio quality, import eligibility or cloud publication. Automatic numbered-gap conversion
requires a bijection between printed labels and response IDs and reversible text substitution;
its output stays a candidate until source review. Keep per-exam review and resumable progress
outside Git, and create new packages rather than changing prior revisions or attempts.

Use optional `underlined_texts` for multiple source fragments while retaining the existing
single-string `underlined_text`. A mixed inline passage renders a choice control only for
`single_choice` items and a text input for typed response items. Printed labels, original
response IDs and score behavior remain authoritative across these presentation changes.
