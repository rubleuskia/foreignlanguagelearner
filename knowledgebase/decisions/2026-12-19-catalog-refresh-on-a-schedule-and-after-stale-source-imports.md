---
title: "Catalog refresh on a schedule and after stale-source imports"
date: 2026-12-19
status: accepted
---

# Catalog refresh on a schedule and after stale-source imports

The catalog used to refresh only on an explicit operator request, so it went stale
silently: when Wolne Lektury moved audio to object storage, imports failed with
`SOURCE_UNAVAILABLE` until someone refreshed by hand. Refresh the catalog weekly
(Monday 03:00 UTC) through the existing book dispatcher, which only admits the shared
refresh job; the worker walks the catalog as before. A catalog import that fails with
`SOURCE_UNAVAILABLE` or `SOURCE_CHANGED` also admits the refresh, unless one is running
or finished in the last six hours, so a book the provider really removed cannot make
every retry walk the whole catalog. The import itself still fails; the user retries
after the refresh. The dispatcher gains `dynamodb:PutItem` on the jobs table only.
