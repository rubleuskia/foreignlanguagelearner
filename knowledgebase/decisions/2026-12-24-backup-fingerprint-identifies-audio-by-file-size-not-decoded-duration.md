---
title: "The backup fingerprint identifies a book's audio by file size, not by decoded duration"
date: 2026-12-24
status: accepted
---

# The backup fingerprint identifies a book's audio by file size, not by decoded duration

A library backup names each book by a fingerprint, so that a restore on another device (or after a reimport, when
the local UUID and title differ) finds the same book: SHA-256 of the normalised text, the audio layout and the track
ids. Until 2026-12-24 the audio layout was the list of track durations rounded to a millisecond, on both platforms.

## Decision

The audio layout is the size in bytes of each audio file, in track order (`audioBytes`); decoded durations take no
part in the fingerprint. A book whose audio file is missing cannot be fingerprinted, and the export says which book.

## Why

The duration of the same file is not the same number on the two platforms. iOS reads it with `AVURLAsset` and Android
with `MediaMetadataRetriever`; for an MP3 without a Xing header (the catalog's "Lalka" tracks, 64 kbit/s CBR,
`001.mp3`) AVFoundation counts the frames and reports 262.2955 s, while the Android extractor estimates from the file
size and bitrate and reports a duration one frame longer (26 ms). Rounding, flooring or any millisecond rule cannot
make two different decoders agree, so a backup made on one platform never matched the catalog book on the other
(QA 2026-12-23, PAR-02). A byte count is the same wherever the file is, costs one `stat`, and distinguishes replaced
audio as well as a duration did.

## Alternatives considered

- Truncate both platforms to whole milliseconds (the first reading of PAR-02): still diverges whenever the decoders
  disagree by a frame, which they do for every MP3 without a Xing header.
- Hash the audio files, as the audio-only identity already does: exact, but reads every audio file of the library on
  each export and restore preview, hundreds of megabytes for a few catalog books.
- Carry durations in the catalog manifest so both platforms store the same number: needs a backend change and leaves
  user-imported books with decoded durations.
