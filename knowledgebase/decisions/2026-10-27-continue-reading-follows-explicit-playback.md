---
title: "Continue Reading follows explicit playback"
date: 2026-10-27
status: accepted
---

# Continue Reading follows explicit playback

Each book stores the time of the last user Play tap. Continue Reading shows the unfinished book with the newest such event, regardless of playback position or import order. Seeking, opening a reader, automatic chapter transitions and passive progress saves do not change this order. Old libraries without play timestamps continue to use the previous saved-progress selection until a book is played. The timestamp is optional in library-state backups so older files remain readable.
