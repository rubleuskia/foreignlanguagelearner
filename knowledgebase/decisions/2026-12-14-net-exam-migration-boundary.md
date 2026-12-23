---
title: ".NET exam migration boundary"
date: 2026-12-14
status: accepted
---

# .NET exam migration boundary

Build the student exam website around the same revision-pinned attempts and server-owned grading/deadlines as iOS. Use a separate authenticated student projection that excludes keys and rubrics; keep the local authoring preview private. The first website scope is catalog, sitting exams and results, free after email/password login; Apple login is deferred. Port server business logic to .NET, while Python-dependent processing can remain in Python. The AWS site stack is isolated until integration and acceptance are complete.
