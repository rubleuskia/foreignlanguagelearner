---
title: "Accept measured private pilot with a listening-check waiver"
date: 2026-11-10
status: accepted
---

# Accept measured private pilot with a listening-check waiver

Following the authorized native Fargate benchmark, the user accepted the Polish ≤300-second pilot
result and explicitly skipped manual checks for now. The first strict run failed; three runs of
the existing `allow_untimed_words=true` mode completed with byte-identical SRTs, preserving 626 words
and flagging 15. The release report records `qualityAccepted=true` as this scoped user acceptance,
with a waiver method and no claim that manual listening was performed. Raw measurements remain
unaltered and output review flags stay accurate. Stage-two/broader-language requirements are not
waived. The temporary benchmark stack was deleted after retaining evidence; image/report readiness
checks pass. CDKToolkit and the application API remain undeployed.
