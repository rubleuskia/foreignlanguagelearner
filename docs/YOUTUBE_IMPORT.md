# YouTube videos

Adding YouTube videos was withdrawn from both apps on 2026-12-24, before the first release. The library has no "YouTube video" entry, iOS
has no Share Extension and no App Group, and Android does not register for shared or opened links.

## Why

The import read captions through YouTube's undocumented `/api/timedtext`, kept them and the thumbnail without a time limit, and ran in a
browser that named itself Safari. YouTube's [developer policies](https://developers.google.com/youtube/terms/developer-policies) forbid
scraping and undocumented APIs and limit how long data is stored. App Review guidelines 5.2.2 and 5.2.3 ask for the permission of a
third-party service. The official [captions download](https://developers.google.com/youtube/v3/docs/captions/download) needs the right to edit
the video's captions, so it cannot replace the import.

## What is left

A video saved by an earlier development build stays in the library and opens: the embedded IFrame player above the native transcript with
cue highlighting, translation and dictionary. The reader saves the position every five seconds and on leaving, and asks for a tap when YouTube
blocks autoplay. Its subtitles cannot be replaced. Neither app can create such an item, so a new user never sees any of this. The code is
`YouTubeReaderView`, `YouTubePlayback` and `YouTubeLink` on iOS and `ui/youtube`, `data/youtube` on Android.

On iOS the player page makes `MediaSource.isTypeSupported` and `canPlayType` refuse AV1, VP9, VP8 and Opus, because on the Simulator WebKit
claims to decode them and the player then spins forever (QA 2026-12-23, IOS2-05).

## Before it returns

- The learner pastes a link and adds the subtitles: an SRT or VTT file, or text with times. The app reads nothing from YouTube's pages.
- The official player only, not modified: remove the codec script and check playback on a real iPhone. Set the `Referer` that
  [YouTube requires](https://developers.google.com/youtube/terms/required-minimum-functionality) and keep the player visible while it plays.
- Show the thumbnail from its address instead of saving it.
- Read the current YouTube and App Review texts again.

The removed import is in the Git history before this change.
