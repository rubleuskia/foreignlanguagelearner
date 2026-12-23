---
title: "Phrase level cooldown"
date: 2026-10-19
status: accepted
---

# Phrase level cooldown

Store an optional `levelChangedAt` on each dictionary entry. Legacy entries have no reliable transition history: translation timestamps describe a different event, so missing dates are backfilled once with the current time. Freshly added phrases are immediately available for first practice. Level changes from answers, preview and manual editing reset the clock, with transactional rollback and Undo restoring the old date.

New rounds filter by the current level's user-editable cooldown (24/72/96 hours for levels 1/2/3). An unchecked-by-default “Ignore words cooldown” option bypasses selection filtering for that session. Retries and resumed rounds retain their selected membership. Settings are local UserDefaults preferences; transition dates travel in dictionary backups as an optional, backward-compatible field. Level 4 remains excluded.

Cooldown interval editing lives in app Settings, with draft values committed only by Save cooldowns. Existing UserDefaults keys and defaults remain unchanged. Exercise setup exposes only the session override; unsaved global edits never affect practice selection.
