---
title: "Cloud exams and independently published source data"
date: 2026-11-19
status: accepted
---

# Cloud exams and independently published source data

Keep real examination profiles, full JSON, originals, keys, audio and review evidence outside
Git in ExamSources. Commit code/schema and synthetic test material. Previously tracked pilot
profiles leave the current tree; do not rewrite shared history.

Use private versioned S3 for immutable full packages and DynamoDB for small catalog pointers,
revision descriptors, owner-keyed attempts and idempotency records. Pin objects by VersionId,
size and checksum. Publish new revision/catalog/receipt in one conditional transaction only
after complete local and S3 verification. Administrative AWS SDK import is distinct from code
deployment and unavailable to student HTTP callers. Never fall back to Lambda disk SQLite.

Expose authenticated student projections without keys or private rubrics and sign only PDF/audio
sources. Preserve signed URLs and never forward API bearer credentials to object storage.
Render source-page illustration blocks from the already verified local PDF rather than
substituting generated imagery or fetching arbitrary image URLs.
Manual-review fields remain pending independently of AI fields in the same task. Never send
them through paid inference merely because a section has an unknown total; use explicit result
statuses and source task IDs to select AI work.
Use the existing translation identity/provider routes for source-bound AI task assessments;
derive contracts from actual bounded free-text items, including declared grouped rules,
rather than fixed grammar task numbers. Preserve declared numeric or letter token alphabets.
Writing remains stored and inactive. Machine alignment/review flags are not human acceptance.

Retain the local JSON-driven authoring web UI in source control as the foundation for a future
web client, with a separate backend transport. Its full-key local mode must not become the
public student entry point. Cloud deployment and authenticated acceptance are later operations.
