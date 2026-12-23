---
title: "Bulk catalog alignment runs locally"
date: 2026-12-23
status: accepted
---

# Bulk catalog alignment runs locally

Aligning the whole Wolne Lektury catalog (about 1800 hours of audio) is a one-off bulk job. It runs on a
development Mac through `BookWorker catalog-align`, not through the Fargate queue: the same pipeline and archive
format, CPU inference about nine times faster per process than the 2-vCPU task, and no Fargate spend (about
$100 estimated for the catalog). The cloud worker's role is set by "Catalog books arrive aligned" below. Running the queue
worker locally against AWS was rejected because the capacity controller starts Fargate for any live lease.
Local results are published by writing the archive to the library bucket and the import job directly in its
terminal success status, never `queued`, so no cloud compute is triggered and the app's existing import and
download path is unchanged.
