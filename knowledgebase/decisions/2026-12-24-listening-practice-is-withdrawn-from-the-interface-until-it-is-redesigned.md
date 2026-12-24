---
title: "Listening practice is withdrawn from the interface until it is redesigned"
date: 2026-12-24
status: accepted
---

# Listening practice is withdrawn from the interface until it is redesigned

The listening exercise ([2026-10-30](2026-10-30-listening-is-an-independent-ephemeral-exercise.md)) needs rework, and the
two apps had drifted: iOS lost its entry point on 2026-12-22, Android still offered "Listen to phrases". Neither app shows
an entry point now. The code, the stores, the strings and the tests stay in both apps, so the redesign starts from a working
exercise and `learning.listening-misses.v1` keeps its data.

Rejected: restoring the iOS entry point, which would ship an exercise already known to need rework; deleting the code, which
the redesign will reuse.
