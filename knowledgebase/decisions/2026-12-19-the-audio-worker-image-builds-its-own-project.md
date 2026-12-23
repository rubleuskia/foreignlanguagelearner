---
title: "The audio worker image builds its own project"
date: 2026-12-19
status: accepted
---

# The audio worker image builds its own project

The worker image publishes `ForeignLanguageLearner.BookWorker`, a console
entry point over the `ForeignLanguageLearner.Books` library (catalog, book jobs,
media, Wolne Lektury import, worker loop). The operator Lambda
(`ForeignLanguageLearner.PrivateCloud`: operator API, exams, book API, dispatch
and scaling handlers) references Books but is no longer part of the image, so
exam or operator dependencies cannot break or bloat the worker. A Release test
requires the Dockerfile to copy exactly the BookWorker reference closure. The
image entry point is `/opt/book-worker/ForeignLanguageLearner.BookWorker`;
Cloud Control still accepts the old `ForeignLanguageLearner.PrivateCloud`
entry point and old `PrivateCloud/Books/BookWorker.cs` source path, because
rollbacks to earlier verified tags use their immutable images.
