---
title: "Shared golden fixtures and a Swift-compatible JSON layer are the Android compatibility contract"
date: 2026-12-22
status: accepted
---

# Shared golden fixtures and a Swift-compatible JSON layer are the Android compatibility contract

Every portable format (dictionary JSON v3, library backup v1, book `manifest.json`, word timings, SRT/WebVTT) is
written by `android/core` through `SwiftJson`, which reproduces Swift's `JSONEncoder` output: sorted keys, two-space
pretty printing, unescaped slashes, uppercase UUIDs, ISO-8601 dates with fractional seconds where iOS uses that
strategy and seconds since 2001-01-01 as a Double where iOS uses the default, and `[UUID: Int]` dictionaries as flat
alternating arrays. The proof is `Tests/Fixtures/`: `FixtureExportTests.swift` writes the files from the real iOS code
(only when `FIXTURE_EXPORT_DIR` is set, so ordinary test runs skip it) and the Android golden tests read them and
write them back without a byte of difference. A change to a portable format therefore lands on both platforms in one
PR, with regenerated fixtures. `core` stays a pure JVM module with no Android dependency so that these tests run on
any machine. Grapheme boundaries come from the module's own UAX #29 implementation (`GraphemeBoundaries`) because
JDK 17's `BreakIterator` does not join ZWJ sequences while Android's ICU one does; one implementation on both sides
keeps the selection limits identical.
