---
title: "Android phase 3: the reader keeps the iOS pagination invariants, not its page breaks"
date: 2026-12-23
status: accepted
---

# Android phase 3: the reader keeps the iOS pagination invariants, not its page breaks

iOS paginates with TextKit 2 and the reader's own `NSTextLayoutManager`; Android paginates with Compose's
`TextMeasurer` on `Dispatchers.Default` through the same algorithm (`BookTextPagination`, a port of
`BookPagedTranscriptView`): a cue never straddles two pages, a cue taller than the page gets its own scrollable page,
untimed text is cut at `BreakIterator` sentence boundaries, measurement goes in 8192-unit chunks, no cut falls inside
a grapheme cluster, and the page containing the reading offset is restored after a font change. What is not promised
is byte-identical page breaks: the fonts differ (Android uses the system serif, `FontFamily.Serif`, instead of New
York), the line breakers differ and so do the line heights, so page N of a book is not the same text on both
platforms. Reading positions are therefore synchronised as UTF-16 offsets, never as page numbers. Other choices:

- The vertical layout is one `BasicText` per chapter with `drawBehind` decorations limited to the visible window
  plus half a viewport on each side; a chunked `LazyColumn` is the fallback if very long chapters turn out slow.
- Paragraph spacing comes from the blank separator lines of the text, not from a paragraph style: Compose has no
  per-paragraph spacing in a single `Text`, and the blank lines already carry the 14 pt gap on iOS.
- Gestures live on a `Box` above the pager, not on each page: a sibling with its own pointer input would block the
  pager's hit-testing. Pages publish their `TextLayoutResult` and `LayoutCoordinates` to a registry and the gesture
  layer converts points with `localPositionOf`.
- The module owns its strings (`reader_*`, copied from the iOS `Localizable.strings`) because an Android library
  cannot reach the app's generated resources.
- The Compose UI test lives in `src/sharedTest` and is compiled into both the Robolectric and the instrumented
  source sets, so one file proves the selection on the JVM in CI and on a real device locally.
- detekt thresholds for the module (`reader/detekt.yml`): cyclomatic complexity 21 and ignored for composables (a
  transcript composable holds the effects of one UIKit coordinator), `LongParameterList` 9 for the follow math.
