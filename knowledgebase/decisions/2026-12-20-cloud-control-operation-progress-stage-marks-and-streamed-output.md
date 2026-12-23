---
title: "Cloud Control operation progress: stage marks and streamed output"
date: 2026-12-20
status: accepted
---

# Cloud Control operation progress: stage marks and streamed output

Operation records carry a `phases` list of `{id, at}` marks written by the server as each release step starts
(prepare: verify, baseline, source, worker, package, synth, review; deploy: verify, baseline, worker, pause,
deploy, checks, resume; tests: probes; refresh: refresh). The panel owns the stage names and weights and
derives durations, the progress bar and the remaining-time estimate (median of the last five successful runs
of the same action) from these marks; per-stack deployment progress is read from the CDK output in the log.
External command output is streamed into the record's log in batches about once a second rather than
appended after exit; the journal still keeps only the tail and redacts each chunk. The panel stays a static,
dependency-free page under the same CSP (no inline scripts or styles); no new endpoints were added.
