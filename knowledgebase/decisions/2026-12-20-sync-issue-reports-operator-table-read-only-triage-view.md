---
title: "Sync issue reports: operator table, read-only triage view"
date: 2026-12-20
status: accepted
---

# Sync issue reports: operator table, read-only triage view

Users report "out of sync here" from the book player instead of editing timings in the app. A report is a
snapshot taken when the button is pressed (position, nearby cues and word timings, versions), so it stays
meaningful while playback continues. It goes to the operator API, which already authenticates the app, into
its own retained DynamoDB table (`SyncReports`, 180-day TTL) rather than the request table, whose records expire
after a day and share keys with admission counters. Cloud Control only reads the table; triage status and notes
are local panel state (`.cloud-control/sync-reports.json`), so reviewing reports never needs AWS write access.
No in-app timing editor and no automatic re-alignment from reports.
