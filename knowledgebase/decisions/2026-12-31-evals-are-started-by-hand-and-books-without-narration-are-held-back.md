---
title: "Evals are started by hand from Cloud Control; books without narration are held back from publication"
date: 2026-12-31
status: accepted
---

# Evals are started by hand from Cloud Control; books without narration are held back from publication

Decided with the owner: translations and book timings get a repeatable quality check ([EVALS.md](../../docs/EVALS.md)).

- **By hand, not in CI, for now.** Answers of a model vary, a run costs money and needs the OpenAI key, which stays in AWS and is not copied to
  GitHub. A check that turns red by chance would be ignored.
- **Straight to OpenAI with the production code, not through production.** The prompts can be measured before they are deployed, and the limits of
  the test user are not in the way. `live-test backend` keeps checking the deployed route.
- **Our own runner, not an eval framework.** The request and the validation must be those of the backend, which is .NET; the rest is a few hundred lines.
- **A stronger model judges, code decides what it can.** Word-for-word comparison with a reference would reject good translations. The judge is of the
  same family as the evaluated models and has not been compared with a person's ratings, so small differences prove nothing yet.
- **A chapter fails with 100 unnarrated words in a row, or 40 % of its words.** Taken from the local catalog, where 99 % of chapters stay under 67.
  `requires_review` is set on almost every book and separates nothing.
- **Only `catalog-publish` holds books back.** The cloud worker does not: there a person waits for the own book, and a book with an unread
  introduction is still useful. Whether to warn that person is open, see [DEFERRED_DECISIONS.md](../DEFERRED_DECISIONS.md).
- **Books already published stay published** until the owner decides on each group of [the triage](../../docs/BOOK_TIMINGS_2026-12-31.md).
