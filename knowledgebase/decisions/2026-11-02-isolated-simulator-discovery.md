---
title: "Isolated simulator discovery"
date: 2026-11-02
status: accepted
---

# Isolated simulator discovery

Observed on GitHub: Xcode's enumeration command exited zero after testmanagerd lost the UI runner,
returning unit methods and a UI target placeholder. Reject partial discovery regardless of exit code.
Boot a fresh owned simulator to readiness for each separately enumerated target and execution shard.
Allow up to 600 seconds for first-boot system migration, separately from XCTest discovery. A readiness
timeout fails directly, since a new device repeats migration. Retry only an XCTest discovery
infrastructure bootstrap loss/timeout after readiness once on a fresh device; this phase runs
no test methods. Do not retry actual tests or ignore unknown errors/disabled cases. Preserve per-attempt
diagnostics and invalidate stale plans so failed discovery cannot reuse old coverage. Keep explicitly
selected user simulators intact and retain the full CI gate for verified tags.

For progress-persistence UI scenarios, use the exact +10-second transport action before asserting
a saved timestamp. XCTest normalized slider drags are approximate (hosted evidence: 11.182 seconds
after a 0.5 drag); that approximation must not be mistaken for a persistence failure.

Legacy media/transcript import uses one form-level fileImporter with explicit selected file kind,
matching the main book importer, rather than competing presentation modifiers on child buttons.
The UI regression opens and cancels both choices in one form. Observe asynchronous UI state after
deleting dictionary entries before asserting disappearance, empty-section text and updated totals.
