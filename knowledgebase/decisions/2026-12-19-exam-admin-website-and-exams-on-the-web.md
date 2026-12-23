---
title: "Exam admin website and exams on the web"
date: 2026-12-19
status: accepted
---

# Exam admin website and exams on the web

The exam UI moves to the website; iOS keeps catalog cards that open
`/admin/exams/{id}` in `SFSafariViewController` until a student mode exists. The first
web scope is a private admin site for one owner (Cognito group `exam-admins`, user
created by hand, self sign-up off). Revisions stay immutable: edits go to a draft
(JSON Patch over stable `@id` paths, optimistic version) and publication builds a new
revision through dry-run and explicit commit; old attempts keep their revision. Notes
(`question`/`info`/`issue`), pins and drafts live only in the site database (SQLite
locally, the exam DynamoDB table in AWS, drafts gzip-compressed in the item) and never
in ExamSources. The canonical variant is the newest package unless pinned; an admin
publication outranks every source package it was based on. Data-quality fields become
system markers through one flag dictionary. Exam materials are copyrighted, so the site
is private, `noindex` and uses signed file links. Full plan: `docs/EXAM_ADMIN_WEB_PLAN.md`.
