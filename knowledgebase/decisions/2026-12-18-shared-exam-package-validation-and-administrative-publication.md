---
title: "Shared exam package validation and administrative publication"
date: 2026-12-18
status: accepted
---

# Shared exam package validation and administrative publication

Use Exams.Packages from the digitizer and the Exams.Admin CLI. Local pilot
imports retain SQLite WAL, staged source-linked files and immutable revisions
with atomic attempt/change records. Cloud publication validates the package
without AWS on dry-run, then uploads conditional SHA-256 checked S3 objects
and pins their versions before atomically recording the receipt and catalog
pointer. New exam IDs start inactive. Preserve the visibility of an existing
exam when publishing a new revision. Store publication receipts outside Git.
