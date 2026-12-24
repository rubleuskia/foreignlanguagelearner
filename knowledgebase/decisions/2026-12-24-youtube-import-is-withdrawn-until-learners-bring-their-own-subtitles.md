---
title: "YouTube import is withdrawn until learners bring their own subtitles"
date: 2026-12-24
status: accepted
supersedes: 2026-11-11-youtube-caption-import-and-online-playback.md, 2026-11-16-youtube-source-actions-artwork-and-resume.md, 2026-12-23-android-phase-10-youtube-through-webview-bridges-share-intents.md
---

# YouTube import is withdrawn until learners bring their own subtitles

The import captured captions through an undocumented YouTube address and stored them, against YouTube's developer policies and with a risk of
rejection under App Review guidelines 5.2.2 and 5.2.3. The owner decided to remove it for now. The Share Extension went with it, so
the release needs one provisioning profile and no App Group.

- The capture code is deleted, not hidden: the capture script would still be in the app bundle, and a return would not reuse it.
- The reader and the player of saved videos stay, so existing libraries lose nothing and the new version has a base.
- Rejected: the official captions API, which only serves people who may edit the video's captions; keeping the import and hoping that review
  does not notice, because a complaint can also remove a published app.

It replaces the import described in [2026-11-11](2026-11-11-youtube-caption-import-and-online-playback.md),
[2026-11-16](2026-11-16-youtube-source-actions-artwork-and-resume.md) and
[2026-12-23](2026-12-23-android-phase-10-youtube-through-webview-bridges-share-intents.md). Conditions for a return:
[YouTube videos](../../docs/YOUTUBE_IMPORT.md).
