---
title: "Android phase 10: YouTube through WebView bridges, share intents and one copy of the capture script"
date: 2026-12-23
status: superseded
superseded_by: 2026-12-24-youtube-import-is-withdrawn-until-learners-bring-their-own-subtitles.md
---

# Android phase 10: YouTube through WebView bridges, share intents and one copy of the capture script

- The capture browser and the player are `WebView`s with `addJavascriptInterface` (`FllYouTubeCapture.post`,
  `FllYouTube.post`), the counterpart of `webkit.messageHandlers`: `evaluateJavascript` cannot return the result of
  an async call, so `captureYouTube()` posts its JSON to the bridge and the player page posts its 200 ms samples.
  The bridge objects expose one `@JavascriptInterface` method taking a string; the view models parse it with typed
  `@Serializable` classes and ignore anything malformed. The player page lives in `assets/youtube_player.html`
  with three placeholders (`__VIDEO_ID__`, `__START_INT__`, `__START__`) that only a validated id and a clamped
  number fill, so the Node test exercises the very file the app loads instead of a regex over Kotlin.
- A share intent replaces the Safari share extension (plan 4.2): Android cannot run the capture script inside
  another browser, so `ACTION_SEND text/plain` and `ACTION_VIEW` on `youtu.be`/`youtube.com` hand the link to the
  in-app capture browser. On Android 12+ unverified web links open in the app only after the user enables it in the
  app's "Open by default" settings (the app cannot verify `youtube.com`); sharing works everywhere.
- `Shared/YouTubeCapture.js` is not duplicated: a Gradle `Copy` task (`copyYouTubeCapture`) puts it into the
  generated assets before every build, the same way the bundled covers and the string keys are copied. The script
  is injected on `onPageStarted` (so the `PerformanceObserver` sees the `/api/timedtext` requests of the player)
  and evaluated again with the capture call, as the iOS session does.
- The Node test for the Android player page joins the existing `node --test` line of the cloud-backend CI job
  rather than the `android` job: Node is set up there, the test is a few milliseconds, and the iOS player test
  already runs there on every change.
- Choosing another subtitle language works as on iOS: the user switches the track in the YouTube player and
  captures again. Listing the tracks would need a second script beside the shared one; not worth a divergence.
