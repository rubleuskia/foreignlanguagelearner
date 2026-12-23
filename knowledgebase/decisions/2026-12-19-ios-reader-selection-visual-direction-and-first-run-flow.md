---
title: "iOS reader selection, visual direction and first-run flow"
date: 2026-12-19
status: accepted
---

# iOS reader selection, visual direction and first-run flow

Reader selection separates selecting from acting: a tap selects a word without
opening anything, taps on adjacent words and the handles extend or shrink the
selection into a phrase (with a one-tap suggestion for fixed expressions), and
only an explicit dock button acts. "Add to dictionary" saves at once with an
undo toast and must succeed even when contextual translation is unavailable.
The player and the selection actions share one bottom dock. The app adopts the
editorial visual direction: the book being read is the centre of the home
screen, without daily goals, streaks or phrase counters. The proposed training
card (swipe right = remembered, buttons pinned to the bottom) and the first-run
flow (language, level, first book) are accepted. See
[MOBILE_UX_REDESIGN.md](../../docs/MOBILE_UX_REDESIGN.md).

Implementation choices for the selection dock: the dock overlays the paused
player instead of resizing the text, so selecting never repaginates; the player
returns when the selection is cleared. A tap selects a word in both paged and
vertical modes, which replaces "tap a translated sentence to open it": the
sentence translation is a dock button instead. Page turns stay on swipes and the
footer arrows, so taps never turn pages. The dock's quick translation uses only
free sources (an existing dictionary entry, then Apple Translation when the
language pair is already installed) and never calls the paid API on a selection
change. Saving is decoupled from translating: the entry is stored at once, a
contextual result fills it later, and on failure the on-device queue fills it
only if the pair is installed. The fixed-expression suggestion is not built yet.
