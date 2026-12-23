---
title: "Archive preparation does not publish inferred examinations"
date: 2026-11-18
status: accepted
---

# Archive preparation does not publish inferred examinations

Separate source inventory, PDF extraction, rough ASR, semantic curation, occurrence alignment
and validated package publication. Keep the batch inventory immutable and bind every stage
to original URLs/hashes. Publish completed stage directories atomically, verify caches before
reuse, and retain corrupt/failed evidence instead of overwriting it as a success. Run PDF
rendering in separate processes and reuse one local recognition model sequentially.

Rough recognition may omit passages even after producing valid output. Recover anchors only
from actual original-audio crops with original bounds, offsets, hashes and portable raw
evidence. Do not fabricate reference text or timing. Typo/split-word matching retains the
full-anchor threshold and exact occurrence/order/bounds checks. Machine alignment does not
constitute human listening acceptance. Preserve acoustic and source-rubric review flags.

An existing task number is not evidence that another exam shares June's ambiguity or scoring.
Build assessment notes from the actual annotated rubric and retain per-exam counts/slots.
Keep review-relative image paths so pages from different PDFs cannot overwrite each other.
Writing images/alternatives and unavailable oral material remain source-linked future data.
