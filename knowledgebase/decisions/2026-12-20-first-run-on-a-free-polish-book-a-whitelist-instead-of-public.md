---
title: "First run on a free Polish book; a whitelist instead of public library access"
date: 2026-12-20
status: superseded
superseded_by: 2026-12-25-the-first-run-book-is-alicja-w-krainie-czarow.md
---

# First run on a free Polish book; a whitelist instead of public library access

The first version is Polish-only in its first-run path and ships without Exams. Instead of a synthetic
English example, new learners start on Mały Książę from the built-in library and get a guided tour on it.
Anonymous access is limited to an explicit whitelist of book IDs in the operator stack's configuration
(`freeLibraryBooks`), not a flag in `catalog.json`: changing it needs only a stack deployment, not a
catalog republication. The rest of the library and every other operator route stay behind the JWT.
Learning-language choices (en/fr/es/de/it) remain available.
