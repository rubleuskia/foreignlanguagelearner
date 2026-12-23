---
title: "UI tests do not drive the system file picker"
date: 2026-12-20
status: accepted
---

# UI tests do not drive the system file picker

`.fileImporter` shows a remote view served by a separate DocumentManager process. On a cold CI
simulator its sheet can stay blank for more than 30 s, and its Browse/Cancel buttons can be
missing from snapshots taken through the app, so a test that waits for or taps them is flaky
regardless of timeouts. UI tests check only that the app presented the importer
(`assertFileImporterPresented` in `Tests/UI/AppNavigationSupport.swift`) and arrange their
other checks so the picker does not have to be dismissed. Tests that switch tabs right after
launch first wait for the startup task (`waitForLibraryStartup`) and use `selectTab`, which
verifies the selection and repeats the tap only while the tab is still not selected.
