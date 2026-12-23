---
title: "Android phase 11: tour anchors are a registry keyed by test tags; \"differentiate without colour\" is a reader switch"
date: 2026-12-23
status: accepted
---

# Android phase 11: tour anchors are a registry keyed by test tags; "differentiate without colour" is a reader switch

On iOS every tour step is a SwiftUI popover attached to the control itself (`.tourStep(.play)`), so the tour
needs no knowledge of where controls are. Compose popups attach to the composable they are called from, which
would have meant threading tour state into the reader module, the player bar and the dock. Instead the app keeps
an `AnchorRegistry`: a control registers its window bounds under its identifier with `Modifier.anchor(id)` while
it is laid out, and `TourStep.anchorKey` names the control by the same `area.element` string as its `testTag`
and the iOS `accessibilityIdentifier`. The registry doubles as `GuidedTour.register`: a step whose key is absent
(no chapter button with one track, no "Listen" without phrase audio) is skipped, as on iOS. The `reader` module
stays ignorant of the tour: it exposes `LocalReaderAnchors`, a function from identifier to modifier that the app
binds to the registry, so the "Aa" button and the dock buttons become anchors without a dependency on `app`. The
overlay (scrim with a cut-out, card below or above the control) is drawn as the last child of the reader's root
box, so anchors and overlay share one window and no coordinate conversion between popup windows is needed.

iOS takes "differentiate without colour" from the system (`accessibilityDifferentiateWithoutColor`); Android has
no per-app equivalent (the colour-correction and daltonizer settings are not readable by apps and mean something
else). The reader setting `reader.differentiate-without-color`, already stored per profile, is therefore exposed
as a switch in the Android-only "Accessibility" section of Settings and does not follow any system setting.

The wide library needs the book page beside the shelf, so `BookDetailViewModel` takes its item id through an
assisted factory instead of the route; the pushed page passes the id of its route. Two-column layouts start at
800 dp of window width (`WIDE_LAYOUT_MIN_WIDTH`), the same threshold the Activity dashboard already used.
