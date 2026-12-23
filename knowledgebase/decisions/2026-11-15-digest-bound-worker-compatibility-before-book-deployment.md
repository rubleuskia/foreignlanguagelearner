---
title: "Digest-bound worker compatibility before book deployment"
date: 2026-11-15
status: accepted
---

# Digest-bound worker compatibility before book deployment

Treat ECR existence and old pilot benchmark evidence as insufficient for the book queue service.
Require the pinned image's configuration to declare book-queue-v1, the supported entrypoint,
Linux/amd64 and its source revision. Read only the small config blob, validate its digest/size,
refuse redirects and non-Regional S3 hosts, and resolve an OCI index to its single amd64 image.
Recheck on deploy, including plans prepared before this guard; reject before consuming the plan
or invoking CDK. Check actual exported release features so legacy-only rollback remains possible.

The normal builder stamps those labels and tests entrypoint dispatch/imports offline before
publishing from clean source. This is a compatibility contract for the trusted project builder,
not image signing or acoustic/cost acceptance. Real measurements remain bound to the exact digest.
No image publication, IAM grant or AWS retry follows from a successful read-only check.
